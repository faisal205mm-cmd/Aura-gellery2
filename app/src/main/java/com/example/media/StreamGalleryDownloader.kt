package com.example.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MimeTypes
import com.example.domain.model.VideoItem
import com.example.domain.repository.VideoRepository
import com.example.player.AuraHttpClientProvider
import com.example.player.AuraStreamHeaderRegistry
import com.example.player.NetworkStreamResolver
import com.example.player.ResolvedNetworkStream
import com.example.player.YouTubeUrlParser
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

enum class StreamDownloadStatus {
  IDLE,
  DOWNLOADING,
  COMPLETED,
  FAILED,
}

data class StreamDownloadState(
  val videoId: String? = null,
  val status: StreamDownloadStatus = StreamDownloadStatus.IDLE,
  val progressPercent: Int? = null,
  val statusMessage: String? = null,
  val savedUri: String? = null,
)

sealed interface StreamDownloadResult {
  data class Success(
    val savedUri: Uri,
    val displayName: String,
    val mimeType: String,
    val byteSize: Long,
  ) : StreamDownloadResult

  data class Failure(val message: String) : StreamDownloadResult
}

@Singleton
class StreamGalleryDownloader
private constructor(
  private val context: Context,
  private val videoRepository: VideoRepository,
  private val httpClient: OkHttpClient,
  private val gallerySaver: (File, String, String, String) -> Uri?,
) {

  @Inject
  constructor(
    @ApplicationContext context: Context,
    videoRepository: VideoRepository,
  ) : this(
    context = context,
    videoRepository = videoRepository,
    httpClient =
      AuraHttpClientProvider.baseClient
        .newBuilder()
        .readTimeout(45_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        .connectTimeout(15_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        .build(),
    gallerySaver = { tempFile, title, fileName, mimeType ->
      saveFileToDeviceGallery(context, tempFile, title, fileName, mimeType)
    },
  )

  internal constructor(
    context: Context,
    videoRepository: VideoRepository,
    httpClient: OkHttpClient,
  ) : this(
    context = context,
    videoRepository = videoRepository,
    httpClient = httpClient,
    gallerySaver = { tempFile, title, fileName, mimeType ->
      saveFileToDeviceGallery(context, tempFile, title, fileName, mimeType)
    },
  )

  internal constructor(
    context: Context,
    videoRepository: VideoRepository,
    httpClient: OkHttpClient,
    customSaver: (File, String, String, String) -> Uri?,
    @Suppress("UNUSED_PARAMETER") testMarker: Byte = 0,
  ) : this(
    context = context,
    videoRepository = videoRepository,
    httpClient = httpClient,
    gallerySaver = customSaver,
  )

  suspend fun downloadToGallery(
    video: VideoItem,
    activeStream: ResolvedNetworkStream?,
    onProgress: (percent: Int?, statusMessage: String) -> Unit = { _, _ -> },
  ): StreamDownloadResult =
    withContext(Dispatchers.IO) {
      val initialResolved =
        if (activeStream != null && activeStream.resolvedUrl.isNotBlank()) {
          activeStream
        } else {
          onProgress(null, "Resolving video stream...")
          NetworkStreamResolver.resolve(video.uri)
        }

      if (initialResolved.resolutionError != null) {
        return@withContext StreamDownloadResult.Failure(initialResolved.resolutionError)
      }
      if (initialResolved.isLive) {
        return@withContext StreamDownloadResult.Failure(
          "Live streams cannot be downloaded to the gallery."
        )
      }

      val initialResult =
        attemptDownloadWithResolvedStream(video, initialResolved, onProgress)
      if (initialResult is StreamDownloadResult.Success) {
        return@withContext initialResult
      }

      val firstFailureMsg = (initialResult as StreamDownloadResult.Failure).message
      val looksExpiredOrDenied =
        firstFailureMsg.contains("403") ||
          firstFailureMsg.contains("401") ||
          firstFailureMsg.contains("410") ||
          firstFailureMsg.contains("denied", ignoreCase = true) ||
          firstFailureMsg.contains("expired", ignoreCase = true)
      if (activeStream != null && looksExpiredOrDenied && video.uri.isNotBlank()) {
        onProgress(null, "Refreshing expired stream link...")
        val skipUrls =
          buildDownloadCandidateOrder(initialResolved, video.uri)
            .mapNotNull { it.resolvedUrl.takeIf(String::isNotBlank) }
            .toSet()
        val skipTags = setOfNotNull(initialResolved.sourceTag?.takeIf(String::isNotBlank))
        val refreshed =
          NetworkStreamResolver.resolve(
            rawUrl = video.uri,
            skipUrls = skipUrls,
            skipSourceTags = skipTags,
          )
        if (refreshed.resolutionError == null && !refreshed.isLive && refreshed.resolvedUrl.isNotBlank()) {
          return@withContext attemptDownloadWithResolvedStream(video, refreshed, onProgress)
        }
      }

      initialResult
    }

  private suspend fun attemptDownloadWithResolvedStream(
    video: VideoItem,
    resolved: ResolvedNetworkStream,
    onProgress: (percent: Int?, statusMessage: String) -> Unit,
  ): StreamDownloadResult {
    val baseTitle =
      resolved.resolvedTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: video.title.takeIf { it.isNotBlank() && !it.startsWith("YouTube (") }
        ?: "Aura_Video_${System.currentTimeMillis()}"

    val candidatePool = buildDownloadCandidateOrder(resolved, video.uri)
    if (candidatePool.isEmpty()) {
      return StreamDownloadResult.Failure(
        "No downloadable stream source is available for this video."
      )
    }

    var lastErrorMessage: String? = null
    for (candidate in candidatePool) {
      coroutineContext.ensureActive()
      if (candidate.isLive) {
        lastErrorMessage = "Live streams cannot be downloaded to the gallery."
        continue
      }

      val tempArtifact =
        try {
          downloadCandidateToTempFile(candidate, onProgress)
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          lastErrorMessage = e.localizedMessage ?: "Failed to download video stream."
          null
        } ?: continue

      try {
        if (!tempArtifact.file.exists() || tempArtifact.file.length() <= 0L) {
          lastErrorMessage = "Downloaded video file was empty."
          continue
        }
        val fileName = buildSafeFileName(baseTitle, tempArtifact.extension)
        onProgress(100, "Saving to Gallery...")
        val savedUri =
          gallerySaver(tempArtifact.file, baseTitle, fileName, tempArtifact.mimeType)
        if (savedUri == null) {
          lastErrorMessage = "Could not write downloaded video to device Gallery."
          continue
        }

        runCatching {
          videoRepository.importLocalVideos(listOf(savedUri), persistPermission = false)
        }
        return StreamDownloadResult.Success(
          savedUri = savedUri,
          displayName = fileName,
          mimeType = tempArtifact.mimeType,
          byteSize = tempArtifact.file.length(),
        )
      } finally {
        runCatching { tempArtifact.file.delete() }
      }
    }

    return StreamDownloadResult.Failure(
      lastErrorMessage ?: "Unable to download this stream to your gallery."
    )
  }

  internal fun buildDownloadCandidateOrder(
    primary: ResolvedNetworkStream,
    originalUri: String,
  ): List<ResolvedNetworkStream> {
    val all =
      (listOf(primary) + primary.fallbackStreams).distinctBy {
        "${it.resolvedUrl}|${it.companionAudioUrl.orEmpty()}"
      }

    fun rankCandidate(s: ResolvedNetworkStream): Int {
      val isManifest =
        s.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
          s.media3MimeType == MimeTypes.APPLICATION_MPD ||
          s.resolvedUrl.contains(".m3u8", ignoreCase = true) ||
          s.resolvedUrl.contains(".mpd", ignoreCase = true)
      val hasCompanionAudio = !s.companionAudioUrl.isNullOrBlank()
      val isYouTube = YouTubeUrlParser.isYouTubeUrl(originalUri)
      val videoMime = s.containerMimeType?.lowercase().orEmpty()
      return when {
        // For adaptive video+audio MP4 pairs we can mux HD H.264+AAC cleanly, or fall back to progressive MP4
        !isManifest && !hasCompanionAudio && videoMime == "video/mp4" ->
          if (isYouTube) 4 else 5
        !isManifest && hasCompanionAudio && videoMime.startsWith("video/mp4") -> 5
        !isManifest && !hasCompanionAudio -> 3
        !isManifest && hasCompanionAudio -> 2
        s.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
          s.resolvedUrl.contains(".m3u8", ignoreCase = true) -> 1
        else -> 0
      }
    }

    return all.sortedByDescending { rankCandidate(it) }
  }

  private data class DownloadedTempFile(
    val file: File,
    val mimeType: String,
    val extension: String,
  )

  private suspend fun downloadCandidateToTempFile(
    candidate: ResolvedNetworkStream,
    onProgress: (percent: Int?, statusMessage: String) -> Unit,
  ): DownloadedTempFile {
    val url = candidate.resolvedUrl
    val isHls =
      candidate.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
        url.contains(".m3u8", ignoreCase = true)
    val isDash =
      candidate.media3MimeType == MimeTypes.APPLICATION_MPD ||
        url.contains(".mpd", ignoreCase = true)

    if (isHls) {
      return downloadHlsVodToTempFile(url, candidate.requestHeaders, onProgress)
    }

    if (isDash) {
      val directDashMediaUrl = extractSingleBaseUrlFromDash(url, candidate.requestHeaders)
      if (directDashMediaUrl != null) {
        return downloadDirectFile(directDashMediaUrl, candidate.requestHeaders, 0, 100, onProgress)
      }
      throw IOException(
        "Segmented DASH streams without a direct MP4 fallback cannot be downloaded directly."
      )
    }

    val companionAudioUrl = candidate.companionAudioUrl
    if (companionAudioUrl.isNullOrBlank()) {
      return downloadDirectFile(url, candidate.requestHeaders, 0, 100, onProgress)
    }

    // Adaptive Video + Audio: download both streams and mux into a single playable file with sound
    val videoPart =
      downloadDirectFile(url, candidate.requestHeaders, 0, 75, onProgress)
    val audioPart =
      try {
        downloadDirectFile(companionAudioUrl, candidate.requestHeaders, 75, 95, onProgress)
      } catch (e: Exception) {
        runCatching { videoPart.file.delete() }
        throw e
      }

    val muxedFile = createTempFile("aura_mux", ".tmp")
    return try {
      onProgress(96, "Combining video & audio...")
      val muxFormat =
        resolveMuxerOutputFormat(videoPart.mimeType, audioPart.mimeType)
          ?: throw IOException("Adaptive codecs require progressive MP4 fallback for gallery save.")
      val muxed = muxVideoAndAudio(videoPart.file, audioPart.file, muxedFile, muxFormat.first)
      if (!muxed || muxedFile.length() <= 0L) {
        throw IOException("Failed to combine adaptive video and audio tracks.")
      }
      DownloadedTempFile(
        file = muxedFile,
        mimeType = muxFormat.second,
        extension = muxFormat.third,
      )
    } catch (e: Exception) {
      runCatching { muxedFile.delete() }
      throw e
    } finally {
      runCatching { videoPart.file.delete() }
      runCatching { audioPart.file.delete() }
    }
  }

  private fun resolveMuxerOutputFormat(
    videoMime: String,
    audioMime: String,
  ): Triple<Int, String, String>? {
    val vLower = videoMime.lowercase()
    val aLower = audioMime.lowercase()
    return when {
      vLower.contains("mp4") && (aLower.contains("mp4") || aLower.contains("aac") || aLower.contains("m4a")) ->
        Triple(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "video/mp4", "mp4")
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vLower.contains("webm") && aLower.contains("webm") ->
        Triple(MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM, "video/webm", "webm")
      else -> null
    }
  }

  private suspend fun downloadDirectFile(
    url: String,
    baseHeaders: Map<String, String>,
    progressStart: Int,
    progressEnd: Int,
    onProgress: (percent: Int?, statusMessage: String) -> Unit,
  ): DownloadedTempFile {
    val mergedHeaders = mergeRequestHeaders(baseHeaders, url)
    val reqBuilder = Request.Builder().url(url).get()
    mergedHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

    val tempFile = createTempFile("aura_dl", ".tmp")
    try {
      httpClient.newCall(reqBuilder.build()).execute().use { resp ->
        if (!resp.isSuccessful) {
          throw IOException("Server denied download (HTTP ${resp.code}).")
        }
        val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        if (contentType == "text/html" || contentType == "application/xhtml+xml") {
          throw IOException("Received an HTML page instead of a downloadable video stream.")
        }
        val body = resp.body ?: throw IOException("Empty response body while downloading.")
        val totalBytes = body.contentLength()
        var downloadedBytes = 0L
        var lastReportedPct = -1
        var firstChunk: ByteArray? = null

        body.byteStream().use { input ->
          FileOutputStream(tempFile).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
              coroutineContext.ensureActive()
              val read = input.read(buffer)
              if (read == -1) break
              if (firstChunk == null && read > 0) {
                firstChunk = buffer.copyOf(minOf(read, 512))
                val preview =
                  firstChunk!!.decodeToString(0, minOf(firstChunk!!.size, 256)).trimStart().lowercase()
                if (preview.startsWith("<!doctype html") || preview.startsWith("<html")) {
                  throw IOException("Received an HTML page instead of a video file.")
                }
              }
              output.write(buffer, 0, read)
              downloadedBytes += read
              if (totalBytes > 0L) {
                val fraction = (downloadedBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0)
                val scaledPct =
                  (progressStart + ((progressEnd - progressStart) * fraction)).toInt()
                if (scaledPct != lastReportedPct) {
                  lastReportedPct = scaledPct
                  onProgress(scaledPct, "Downloading $scaledPct%...")
                }
              } else if (lastReportedPct < 0) {
                lastReportedPct = progressStart
                onProgress(null, "Downloading...")
              }
            }
            output.flush()
          }
        }

        val sniffed = firstChunk?.let { NetworkStreamResolver.sniffBinaryVideoContainerMime(it) }
        val finalUrl = resp.request.url.toString()
        val (mime, ext) = resolveMimeAndExtension(finalUrl, contentType, sniffed)
        return DownloadedTempFile(tempFile, mime, ext)
      }
    } catch (e: Exception) {
      runCatching { tempFile.delete() }
      throw e
    }
  }

  private suspend fun downloadHlsVodToTempFile(
    manifestUrl: String,
    baseHeaders: Map<String, String>,
    onProgress: (percent: Int?, statusMessage: String) -> Unit,
  ): DownloadedTempFile {
    onProgress(0, "Reading stream playlist...")
    val rootText = fetchTextBody(manifestUrl, baseHeaders)
    val selectedPlaylistUrl = selectBestHlsMediaPlaylistUrl(manifestUrl, rootText, baseHeaders)
    val playlistText =
      if (selectedPlaylistUrl == manifestUrl) rootText else fetchTextBody(selectedPlaylistUrl, baseHeaders)

    val lines =
      playlistText
        .trimStart('\uFEFF')
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

    val hasEncryption =
      lines.any { line ->
        line.startsWith("#EXT-X-KEY:", ignoreCase = true) &&
          !line.contains("METHOD=NONE", ignoreCase = true)
      }
    if (hasEncryption) {
      throw IOException("Encrypted or DRM-protected HLS streams cannot be downloaded.")
    }

    val hasEndList = lines.any { it.equals("#EXT-X-ENDLIST", ignoreCase = true) }
    val segmentUrls =
      lines
        .filter { !it.startsWith("#") }
        .mapNotNull { seg -> resolveRelativeUrl(selectedPlaylistUrl, seg) }
    if (!hasEndList && segmentUrls.size <= 3) {
      throw IOException("Live HLS streams cannot be downloaded to the gallery.")
    }
    if (segmentUrls.isEmpty()) {
      throw IOException("No downloadable video segments found in HLS playlist.")
    }

    val mapUrl =
      lines.firstNotNullOfOrNull { line ->
        if (line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
          Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)?.let { uri ->
            resolveRelativeUrl(selectedPlaylistUrl, uri)
          }
        } else {
          null
        }
      }

    val tempFile = createTempFile("aura_hls", ".tmp")
    var isFmp4 = mapUrl != null
    try {
      FileOutputStream(tempFile).use { output ->
        if (mapUrl != null) {
          coroutineContext.ensureActive()
          val initBytes = fetchBinaryBytes(mapUrl, baseHeaders)
          output.write(initBytes)
        }
        val total = segmentUrls.size
        segmentUrls.forEachIndexed { idx, segUrl ->
          coroutineContext.ensureActive()
          val segBytes = fetchBinaryBytes(segUrl, baseHeaders)
          if (idx == 0 && !isFmp4 && NetworkStreamResolver.sniffBinaryVideoContainerMime(segBytes) == "video/mp4") {
            isFmp4 = true
          }
          output.write(segBytes)
          val pct = (((idx + 1) * 95) / total).coerceIn(1, 95)
          onProgress(pct, "Downloading $pct%...")
        }
        output.flush()
      }
      val mime = if (isFmp4) "video/mp4" else "video/mp2t"
      val ext = if (isFmp4) "mp4" else "ts"
      return DownloadedTempFile(tempFile, mime, ext)
    } catch (e: Exception) {
      runCatching { tempFile.delete() }
      throw e
    }
  }

  private fun selectBestHlsMediaPlaylistUrl(
    masterUrl: String,
    manifestText: String,
    baseHeaders: Map<String, String>,
  ): String {
    val lines =
      manifestText
        .trimStart('\uFEFF')
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()
    data class Variant(val url: String, val bandwidth: Long, val score: Int)
    val variants = ArrayList<Variant>()
    var pendingInf: String? = null
    for (line in lines) {
      if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
        pendingInf = line
        continue
      }
      if (pendingInf != null && !line.startsWith("#")) {
        val resolved = resolveRelativeUrl(masterUrl, line)
        if (resolved != null) {
          val bw =
            Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
              .find(pendingInf)
              ?.groupValues
              ?.getOrNull(1)
              ?.toLongOrNull() ?: 0L
          val lowerInf = pendingInf.lowercase()
          val codecScore =
            when {
              lowerInf.contains("avc1") -> 3
              lowerInf.contains("av01") -> 0
              else -> 2
            }
          val audioOnlyPenalty = if (lowerInf.contains("mp4a") && !lowerInf.contains("avc1") && !lowerInf.contains("hev1") && !lowerInf.contains("hvc1") && !lowerInf.contains("vp9")) -10 else 0
          variants.add(Variant(resolved, bw, codecScore + audioOnlyPenalty))
        }
        pendingInf = null
      }
    }
    if (variants.isEmpty()) return masterUrl
    // Avoid bandwidth exceeding 1080p ~6 Mbps when an H.264 variant exists
    val best =
      variants
        .sortedWith(compareByDescending<Variant> { it.score }.thenByDescending { it.bandwidth })
        .first()
    // Note: if master uses #EXT-X-MEDIA separate audio without muxed audio in variant, still best-effort
    return best.url
  }

  private fun extractSingleBaseUrlFromDash(
    mpdUrl: String,
    baseHeaders: Map<String, String>,
  ): String? {
    val mpdText = runCatching { fetchTextBody(mpdUrl, baseHeaders) }.getOrNull() ?: return null
    if (mpdText.contains("<SegmentTemplate", ignoreCase = true) ||
      mpdText.contains("<SegmentList", ignoreCase = true)
    ) {
      return null
    }
    val rawBase =
      Regex("""<BaseURL[^>]*>\s*([^<\s]+)\s*</BaseURL>""", RegexOption.IGNORE_CASE)
        .find(mpdText)
        ?.groupValues
        ?.getOrNull(1)
        ?.replace("&amp;", "&") ?: return null
    return resolveRelativeUrl(mpdUrl, rawBase)
  }

  private fun fetchTextBody(url: String, baseHeaders: Map<String, String>): String {
    val req =
      Request.Builder().url(url).get().apply {
        mergeRequestHeaders(baseHeaders, url).forEach { (k, v) -> header(k, v) }
      }.build()
    httpClient.newCall(req).execute().use { resp ->
      if (!resp.isSuccessful) throw IOException("Playlist request failed (HTTP ${resp.code}).")
      return resp.body?.string()?.takeIf { it.isNotBlank() }
        ?: throw IOException("Empty playlist response.")
    }
  }

  private fun fetchBinaryBytes(url: String, baseHeaders: Map<String, String>): ByteArray {
    val req =
      Request.Builder().url(url).get().apply {
        mergeRequestHeaders(baseHeaders, url).forEach { (k, v) -> header(k, v) }
      }.build()
    httpClient.newCall(req).execute().use { resp ->
      if (!resp.isSuccessful) throw IOException("Segment download failed (HTTP ${resp.code}).")
      return resp.body?.bytes() ?: throw IOException("Empty segment body.")
    }
  }

  private fun mergeRequestHeaders(
    baseHeaders: Map<String, String>,
    url: String,
  ): Map<String, String> {
    val merged = LinkedHashMap<String, String>()
    merged["User-Agent"] = NetworkStreamResolver.BROWSER_USER_AGENT
    baseHeaders.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) merged[k] = v }
    AuraStreamHeaderRegistry.headersForUri(url).forEach { (k, v) ->
      if (k.isNotBlank() && v.isNotBlank()) merged[k] = v
    }
    return merged
  }

  private fun resolveRelativeUrl(baseUrl: String, target: String): String? =
    baseUrl.toHttpUrlOrNull()?.resolve(target.trim())?.toString()

  private fun resolveMimeAndExtension(
    url: String,
    contentType: String?,
    sniffedMime: String?,
  ): Pair<String, String> {
    val candidateMime =
      sniffedMime
        ?: contentType?.takeIf { it.startsWith("video/") || it.startsWith("audio/") }
        ?: inferMimeFromUrl(url)
        ?: "video/mp4"
    val ext =
      when (candidateMime.lowercase()) {
        "video/webm" -> "webm"
        "video/x-matroska" -> "mkv"
        "video/quicktime" -> "mov"
        "video/mp2t" -> "ts"
        "video/x-flv" -> "flv"
        "video/x-msvideo" -> "avi"
        "audio/mp4", "audio/m4a" -> "m4a"
        "audio/webm" -> "webm"
        else -> "mp4"
      }
    return candidateMime to ext
  }

  private fun inferMimeFromUrl(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return when {
      path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
      path.endsWith(".webm") -> "video/webm"
      path.endsWith(".mkv") -> "video/x-matroska"
      path.endsWith(".mov") -> "video/quicktime"
      path.endsWith(".ts") -> "video/mp2t"
      path.endsWith(".m4a") -> "audio/mp4"
      else -> null
    }
  }

  private fun createTempFile(prefix: String, suffix: String): File {
    val dir = context.cacheDir.apply { mkdirs() }
    return File.createTempFile(prefix, suffix, dir)
  }

  private fun muxVideoAndAudio(
    videoFile: File,
    audioFile: File,
    outputFile: File,
    outputFormat: Int,
  ): Boolean {
    val videoExtractor = MediaExtractor()
    val audioExtractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    return try {
      videoExtractor.setDataSource(videoFile.absolutePath)
      audioExtractor.setDataSource(audioFile.absolutePath)

      val videoTrackIdx = findTrackIndex(videoExtractor, "video/")
      val audioTrackIdx = findTrackIndex(audioExtractor, "audio/")
      if (videoTrackIdx < 0 || audioTrackIdx < 0) return false

      videoExtractor.selectTrack(videoTrackIdx)
      audioExtractor.selectTrack(audioTrackIdx)

      val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
      val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

      muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
      val outVideoTrack = muxer.addTrack(videoFormat)
      val outAudioTrack = muxer.addTrack(audioFormat)
      muxer.start()

      val maxInputSize =
        maxOf(
          videoFormat.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024),
          audioFormat.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024),
          1024 * 1024,
        )
      val buffer = ByteBuffer.allocateDirect(maxInputSize)
      val bufferInfo = MediaCodec.BufferInfo()

      copyTrackSamples(videoExtractor, muxer, outVideoTrack, buffer, bufferInfo)
      copyTrackSamples(audioExtractor, muxer, outAudioTrack, buffer, bufferInfo)
      true
    } catch (_: Exception) {
      false
    } finally {
      runCatching { muxer?.stop() }
      runCatching { muxer?.release() }
      runCatching { videoExtractor.release() }
      runCatching { audioExtractor.release() }
    }
  }

  private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int {
    for (i in 0 until extractor.trackCount) {
      val format = extractor.getTrackFormat(i)
      val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
      if (mime.startsWith(mimePrefix, ignoreCase = true)) {
        return i
      }
    }
    return -1
  }

  private fun copyTrackSamples(
    extractor: MediaExtractor,
    muxer: MediaMuxer,
    muxerTrackIndex: Int,
    buffer: ByteBuffer,
    bufferInfo: MediaCodec.BufferInfo,
  ) {
    var lastPtsUs = -1L
    while (true) {
      buffer.clear()
      val sampleSize = extractor.readSampleData(buffer, 0)
      if (sampleSize < 0) break
      val rawPts = extractor.sampleTime.coerceAtLeast(0L)
      val ptsUs = if (rawPts <= lastPtsUs) lastPtsUs + 1L else rawPts
      lastPtsUs = ptsUs
      val sampleFlags = extractor.sampleFlags
      val isSync = (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
      val isPartial =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
          (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
      val bufferFlags =
        when {
          isSync && isPartial ->
            MediaCodec.BUFFER_FLAG_KEY_FRAME or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
          isSync -> MediaCodec.BUFFER_FLAG_KEY_FRAME
          isPartial -> MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
          else -> 0
        }
      bufferInfo.set(0, sampleSize, ptsUs, bufferFlags)
      muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
      extractor.advance()
    }
  }

  private fun MediaFormat.getIntegerOrDefault(key: String, defaultVal: Int): Int =
    if (containsKey(key)) getInteger(key) else defaultVal

  companion object {
    internal fun buildSafeFileName(title: String, extension: String): String {
      val cleanTitle =
        title
          .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), " ")
          .replace(Regex("""\s+"""), " ")
          .trim()
          .take(56)
          .ifEmpty { "Aura_Video_${System.currentTimeMillis()}" }
      val cleanExt = extension.trim().lowercase().ifEmpty { "mp4" }
      return "$cleanTitle.$cleanExt"
    }

    internal fun saveFileToDeviceGallery(
      context: Context,
      sourceFile: File,
      title: String,
      fileName: String,
      mimeType: String,
    ): Uri? {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values =
          ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.TITLE, title)
            put(MediaStore.Video.Media.MIME_TYPE, mimeType)
            put(
              MediaStore.Video.Media.RELATIVE_PATH,
              "${Environment.DIRECTORY_MOVIES}/Aura Gallery",
            )
            put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1_000L)
            put(MediaStore.Video.Media.IS_PENDING, 1)
          }
        val insertedUri =
          runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
          val outStream =
            resolver.openOutputStream(insertedUri)
              ?: throw IOException("Could not open MediaStore output stream.")
          outStream.use { out ->
            FileInputStream(sourceFile).use { input ->
              input.copyTo(out, bufferSize = 64 * 1024)
            }
            out.flush()
          }
          val publishValues =
            ContentValues().apply {
              put(MediaStore.Video.Media.IS_PENDING, 0)
            }
          resolver.update(insertedUri, publishValues, null, null)
          insertedUri
        } catch (_: Exception) {
          runCatching { resolver.delete(insertedUri, null, null) }
          null
        }
      }

      @Suppress("DEPRECATION")
      val publicMoviesDir =
        File(
          Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
          "Aura Gallery",
        )
      val destDir =
        if ((publicMoviesDir.exists() || publicMoviesDir.mkdirs()) && publicMoviesDir.canWrite()) {
          publicMoviesDir
        } else {
          File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
            "Aura Gallery",
          ).apply { mkdirs() }
        }
      val destFile = uniqueDestinationFile(destDir, fileName)
      return try {
        FileInputStream(sourceFile).use { input ->
          FileOutputStream(destFile).use { output ->
            input.copyTo(output, bufferSize = 64 * 1024)
            output.flush()
          }
        }
        if (destDir == publicMoviesDir) {
          runCatching {
            MediaScannerConnection.scanFile(
              context,
              arrayOf(destFile.absolutePath),
              arrayOf(mimeType),
              null,
            )
          }
        }
        Uri.fromFile(destFile)
      } catch (_: Exception) {
        runCatching { destFile.delete() }
        null
      }
    }

    private fun uniqueDestinationFile(dir: File, fileName: String): File {
      val candidate = File(dir, fileName)
      if (!candidate.exists()) return candidate
      val base = fileName.substringBeforeLast('.')
      val ext = fileName.substringAfterLast('.', "mp4")
      for (idx in 1..99) {
        val next = File(dir, "${base}_$idx.$ext")
        if (!next.exists()) return next
      }
      return File(dir, "${base}_${System.currentTimeMillis()}.$ext")
    }
  }
}
