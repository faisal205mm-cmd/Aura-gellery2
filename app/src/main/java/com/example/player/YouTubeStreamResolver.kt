package com.example.player

import androidx.media3.common.MimeTypes
import com.example.domain.model.ExternalSubtitleAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extracts direct playable Media3 stream URLs (HLS .m3u8, DASH .mpd, progressive MP4, or
 * adaptive video + audio for MergingMediaSource) from any YouTube video URL so YouTube links
 * play inside Aura Gallery's native ExoPlayer (with SW/HW decoder, gestures, speed, aspect ratio,
 * subtitles, track quality selector, and PiP) identically to HTTP URLs.
 */
object YouTubeStreamResolver {

  private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

  private val apiClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(4_500L, TimeUnit.MILLISECONDS)
      .readTimeout(5_500L, TimeUnit.MILLISECONDS)
      .writeTimeout(4_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val verifyClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
      .readTimeout(3_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private data class InnertubeClientProfile(
    val name: String,
    val version: String,
    val clientIdHeader: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
    val isTvEmbed: Boolean = false,
  ) {
    fun requestHeaders(visitorData: String?): Map<String, String> =
      buildMap {
        put("User-Agent", userAgent)
        put("X-YouTube-Client-Name", clientIdHeader)
        put("X-YouTube-Client-Version", version)
        put("Accept", "*/*")
        if (!visitorData.isNullOrBlank()) {
          put("X-Goog-Visitor-Id", visitorData)
        }
      }

    fun exoPlayerHeaders(): Map<String, String> =
      buildMap {
        put("User-Agent", userAgent)
        if (isTvEmbed) {
          put("Origin", "https://www.youtube.com")
          put("Referer", "https://www.youtube.com/")
        }
      }
  }

  private val clientProfiles =
    listOf(
      InnertubeClientProfile(
        name = "ANDROID_VR",
        version = "1.62.27",
        clientIdHeader = "28",
        userAgent =
          "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12",
        androidSdkVersion = 32,
      ),
      InnertubeClientProfile(
        name = "IOS",
        version = "20.10.4",
        clientIdHeader = "5",
        userAgent =
          "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iPhone",
        osVersion = "18.3.1.22D72",
      ),
      InnertubeClientProfile(
        name = "ANDROID_CREATOR",
        version = "24.47.100",
        clientIdHeader = "14",
        userAgent = "com.google.android.apps.youtube.creator/24.47.100 (Linux; U; Android 14) gzip",
        osName = "Android",
        osVersion = "14",
        androidSdkVersion = 34,
      ),
      InnertubeClientProfile(
        name = "ANDROID",
        version = "19.44.38",
        clientIdHeader = "3",
        userAgent = "com.google.android.youtube/19.44.38 (Linux; U; Android 14) gzip",
        osName = "Android",
        osVersion = "14",
        androidSdkVersion = 34,
      ),
      InnertubeClientProfile(
        name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        version = "2.0",
        clientIdHeader = "85",
        userAgent = NetworkStreamResolver.BROWSER_USER_AGENT,
        isTvEmbed = true,
      ),
    )

  private val pipedFallbacks =
    listOf(
      "https://pipedapi.kavin.rocks",
      "https://pipedapi.adminforge.de",
      "https://api.piped.private.coffee",
      "https://pipedapi.darkness.services",
    )

  private val invidiousFallbacks =
    listOf(
      "https://inv.nadeko.net",
      "https://yewtu.be",
      "https://invidious.nerdvpn.de",
    )

  internal data class ParsedFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val codecs: String,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
    val isDefaultAudio: Boolean = true,
  )

  internal data class CandidateStream(
    val videoUrl: String,
    val media3MimeType: String?,
    val containerMimeType: String?,
    val companionAudioUrl: String? = null,
    val companionAudioMimeType: String? = null,
    val priorityLabel: String,
  )

  internal data class ParsedYouTubePlayerResponse(
    val playabilityStatus: String,
    val playabilityReason: String?,
    val title: String?,
    val author: String?,
    val durationMs: Long,
    val isLive: Boolean,
    val candidates: List<CandidateStream>,
    val captionTracks: List<ExternalSubtitleAttachment>,
  )

  private data class WatchPageContext(
    val visitorData: String?,
    val apiKey: String?,
    val playerResponse: JSONObject?,
  )

  suspend fun resolve(rawUrl: String): ResolvedNetworkStream =
    withContext(Dispatchers.IO) {
      val ref =
        YouTubeUrlParser.parse(rawUrl)
          ?: return@withContext ResolvedNetworkStream(
            originalUrl = rawUrl,
            resolvedUrl = rawUrl,
            media3MimeType = null,
            containerMimeType = null,
            resolutionError = "Not a valid YouTube video URL.",
          )

      var lastErrorReason: String? = null
      var bestTitle: String? = null
      var bestAuthor: String? = null
      var bestDurationMs: Long = 0L
      var bestCaptions: List<ExternalSubtitleAttachment> = emptyList()

      fun captureMetadata(parsed: ParsedYouTubePlayerResponse) {
        if (bestTitle == null && !parsed.title.isNullOrBlank()) bestTitle = parsed.title
        if (bestAuthor == null && !parsed.author.isNullOrBlank()) bestAuthor = parsed.author
        if (bestDurationMs <= 0L && parsed.durationMs > 0L) bestDurationMs = parsed.durationMs
        if (bestCaptions.isEmpty() && parsed.captionTracks.isNotEmpty()) {
          bestCaptions = parsed.captionTracks
        }
        if (!parsed.playabilityReason.isNullOrBlank()) {
          lastErrorReason = parsed.playabilityReason
        }
      }

      // Phase 1: Try primary Innertube mobile/VR clients first (fast JSON, no HTML scrape needed)
      for (profile in clientProfiles.take(2)) {
        val json = fetchInnertubePlayer(ref.videoId, profile, visitorData = null, apiKey = null)
        if (json != null) {
          val parsed = parsePlayerResponseJson(ref.videoId, json)
          captureMetadata(parsed)
          pickFirstReachableStream(rawUrl, parsed, profile.exoPlayerHeaders())?.let {
            return@withContext it
          }
        }
      }

      // Phase 2: Fetch watch page for visitorData + API key + ytInitialPlayerResponse
      val watchContext = fetchWatchPageContext(ref.videoId)
      if (watchContext?.playerResponse != null) {
        val parsed = parsePlayerResponseJson(ref.videoId, watchContext.playerResponse)
        captureMetadata(parsed)
        val webHeaders =
          mapOf(
            "User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT,
            "Origin" to "https://www.youtube.com",
            "Referer" to "https://www.youtube.com/",
          )
        pickFirstReachableStream(rawUrl, parsed, webHeaders)?.let { return@withContext it }
      }

      // Phase 3: Retry remaining Innertube clients with fresh visitorData & apiKey
      for (profile in clientProfiles) {
        val json =
          fetchInnertubePlayer(
            videoId = ref.videoId,
            profile = profile,
            visitorData = watchContext?.visitorData,
            apiKey = watchContext?.apiKey,
          )
        if (json != null) {
          val parsed = parsePlayerResponseJson(ref.videoId, json)
          captureMetadata(parsed)
          pickFirstReachableStream(rawUrl, parsed, profile.exoPlayerHeaders())?.let {
            return@withContext it
          }
        }
      }

      // Phase 4: Best-effort Piped & Invidious public stream proxy fallbacks if YouTube blocked direct clients
      resolveViaPipedFallback(rawUrl, ref.videoId, bestTitle, bestAuthor, bestDurationMs, bestCaptions)
        ?.let { return@withContext it }
      resolveViaInvidiousFallback(rawUrl, ref.videoId, bestTitle, bestAuthor, bestDurationMs, bestCaptions)
        ?.let { return@withContext it }

      // Phase 5: Non-fatal oEmbed title enrichment for error reporting
      if (bestTitle == null) {
        val oembed = YouTubeUrlParser.fetchOEmbedMetadata(ref)
        if (oembed != null) {
          bestTitle = oembed.title
          bestAuthor = oembed.authorName
        }
      }

      ResolvedNetworkStream(
        originalUrl = rawUrl,
        resolvedUrl = ref.canonicalWatchUrl,
        media3MimeType = null,
        containerMimeType = "video/youtube",
        resolvedTitle = bestTitle,
        resolvedAuthor = bestAuthor,
        resolvedDurationMs = bestDurationMs,
        subtitleTracks = bestCaptions,
        resolutionError =
          lastErrorReason
            ?: "Could not extract a direct playable stream for this YouTube video. Check your connection or try again.",
      )
    }

  private fun fetchInnertubePlayer(
    videoId: String,
    profile: InnertubeClientProfile,
    visitorData: String?,
    apiKey: String?,
    endpointBase: String = "https://www.youtube.com",
  ): JSONObject? {
    val clientObj =
      JSONObject().apply {
        put("clientName", profile.name)
        put("clientVersion", profile.version)
        put("hl", "en")
        put("gl", "US")
        profile.deviceMake?.let { put("deviceMake", it) }
        profile.deviceModel?.let { put("deviceModel", it) }
        profile.osName?.let { put("osName", it) }
        profile.osVersion?.let { put("osVersion", it) }
        profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
        if (!visitorData.isNullOrBlank()) {
          put("visitorData", visitorData)
        }
      }

    val contextObj =
      JSONObject().apply {
        put("client", clientObj)
        if (profile.isTvEmbed) {
          put("thirdParty", JSONObject().apply { put("embedUrl", "https://www.youtube.com/") })
        }
      }

    val payload =
      JSONObject().apply {
        put("videoId", videoId)
        put("context", contextObj)
        put("contentCheckOk", true)
        put("racyCheckOk", true)
      }

    val keyQuery = if (!apiKey.isNullOrBlank()) "&key=$apiKey" else ""
    val url = "$endpointBase/youtubei/v1/player?prettyPrint=false$keyQuery"
    val builder =
      Request.Builder()
        .url(url)
        .post(payload.toString().toRequestBody(jsonMediaType))
    profile.requestHeaders(visitorData).forEach { (k, v) -> builder.header(k, v) }

    return runCatching {
      apiClient.newCall(builder.build()).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val text = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        JSONObject(text)
      }
    }.getOrNull()
  }

  private fun fetchWatchPageContext(videoId: String): WatchPageContext? {
    val request =
      Request.Builder()
        .url("https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1")
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+999")
        .build()

    return runCatching {
      apiClient.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val html = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val visitorData =
          Regex(""""visitorData"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val apiKey =
          Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val playerJson = extractBalancedJsonAfter(html, "ytInitialPlayerResponse")
        WatchPageContext(visitorData = visitorData, apiKey = apiKey, playerResponse = playerJson)
      }
    }.getOrNull()
  }

  internal fun extractBalancedJsonAfter(source: String, marker: String): JSONObject? {
    val markerIdx = source.indexOf(marker)
    if (markerIdx < 0) return null
    val braceStart = source.indexOf('{', markerIdx)
    if (braceStart < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in braceStart until source.length) {
      val ch = source[i]
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\' && inString) {
        escaped = true
        continue
      }
      if (ch == '"') {
        inString = !inString
        continue
      }
      if (!inString) {
        if (ch == '{') depth++
        else if (ch == '}') {
          depth--
          if (depth == 0) {
            val raw = source.substring(braceStart, i + 1)
            return runCatching { JSONObject(raw) }.getOrNull()
          }
        }
      }
    }
    return null
  }

  internal fun parsePlayerResponseJson(
    videoId: String,
    root: JSONObject,
  ): ParsedYouTubePlayerResponse {
    val playabilityObj = root.optJSONObject("playabilityStatus")
    val status = playabilityObj?.optString("status")?.trim().orEmpty().ifEmpty { "UNKNOWN" }
    val reason =
      playabilityObj?.optString("reason")?.trim()?.takeIf { it.isNotBlank() }
        ?: playabilityObj
          ?.optJSONObject("errorScreen")
          ?.optJSONObject("playerErrorMessageRenderer")
          ?.optJSONObject("reason")
          ?.optString("simpleText")
          ?.trim()
          ?.takeIf { it.isNotBlank() }

    val details = root.optJSONObject("videoDetails")
    val title = details?.optString("title")?.trim()?.takeIf { it.isNotBlank() }
    val author = details?.optString("author")?.trim()?.takeIf { it.isNotBlank() }
    val durationMs = (details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1_000L
    val isLive =
      details?.optBoolean("isLive", false) == true ||
        ((details?.optBoolean("isLiveContent", false) == true ||
          root.optJSONObject("streamingData")?.optString("hlsManifestUrl")?.isNotBlank() == true) &&
          durationMs == 0L)

    val captions = parseCaptions(videoId, root.optJSONObject("captions"))
    val streamingData = root.optJSONObject("streamingData")
    if (streamingData == null) {
      return ParsedYouTubePlayerResponse(
        playabilityStatus = status,
        playabilityReason = reason,
        title = title,
        author = author,
        durationMs = durationMs,
        isLive = isLive,
        candidates = emptyList(),
        captionTracks = captions,
      )
    }

    val hlsUrl = streamingData.optString("hlsManifestUrl").trim().takeIf { it.isNotBlank() }
    val dashUrl = streamingData.optString("dashManifestUrl").trim().takeIf { it.isNotBlank() }
    val progressiveFormats = parseFormatsArray(streamingData.optJSONArray("formats"))
    val adaptiveFormats = parseFormatsArray(streamingData.optJSONArray("adaptiveFormats"))

    val candidates = buildList {
      // For live streams, HLS manifest is always best
      if (isLive && hlsUrl != null) {
        add(
          CandidateStream(
            videoUrl = hlsUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            priorityLabel = "HLS Live",
          )
        )
      }

      // Adaptive HLS VOD (multi-quality + audio in a single ExoPlayer manifest)
      if (!isLive && hlsUrl != null) {
        add(
          CandidateStream(
            videoUrl = hlsUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            priorityLabel = "HLS Adaptive",
          )
        )
      }

      // Best Adaptive H.264/VP9 Video (<= 1080p) + Best Default AAC/Opus Audio via MergingMediaSource
      val videoOnly = adaptiveFormats.filter { it.hasVideo && !it.hasAudio }
      val audioOnly = adaptiveFormats.filter { it.hasAudio && !it.hasVideo }
      val bestAudio =
        audioOnly
          .sortedWith(
            compareByDescending<ParsedFormat> { it.isDefaultAudio }
              .thenByDescending { it.mimeType.startsWith("audio/mp4") }
              .thenByDescending { it.bitrate }
          )
          .firstOrNull()

      if (bestAudio != null) {
        fun videoCodecRank(format: ParsedFormat): Int =
          when {
            format.codecs.contains("avc1") || format.codecs.contains("h264") -> 3
            format.codecs.contains("vp9") || format.codecs.contains("vp09") || format.mimeType == "video/webm" -> 2
            format.mimeType.startsWith("video/mp4") && !format.codecs.contains("av01") -> 1
            else -> 0
          }
        val preferredVideos =
          videoOnly
            .filter { it.height in 144..1080 }
            .sortedWith(
              compareByDescending<ParsedFormat> { videoCodecRank(it) }
                .thenByDescending { it.height }
                .thenByDescending { it.bitrate }
            )
            .ifEmpty {
              videoOnly.sortedWith(
                compareByDescending<ParsedFormat> { videoCodecRank(it) }
                  .thenByDescending { it.height }
                  .thenByDescending { it.bitrate }
              )
            }

        preferredVideos.take(2).forEach { v ->
          add(
            CandidateStream(
              videoUrl = v.url,
              media3MimeType = null,
              containerMimeType = v.mimeType,
              companionAudioUrl = bestAudio.url,
              companionAudioMimeType = null,
              priorityLabel = "Adaptive ${v.height}p + Audio",
            )
          )
        }
      }

      // Progressive muxed MP4 formats (single URL: e.g. 720p itag 22 or 360p itag 18)
      progressiveFormats
        .filter { it.hasVideo && it.hasAudio }
        .sortedWith(
          compareByDescending<ParsedFormat> { it.height }
            .thenByDescending { it.mimeType.startsWith("video/mp4") }
            .thenByDescending { it.bitrate }
        )
        .forEach { p ->
          add(
            CandidateStream(
              videoUrl = p.url,
              media3MimeType = null,
              containerMimeType = p.mimeType,
              priorityLabel = "Progressive ${p.height}p",
            )
          )
        }

      // DASH MPD fallback if available
      if (dashUrl != null) {
        add(
          CandidateStream(
            videoUrl = dashUrl,
            media3MimeType = MimeTypes.APPLICATION_MPD,
            containerMimeType = MimeTypes.APPLICATION_MPD,
            priorityLabel = "DASH Adaptive",
          )
        )
      }
    }

    return ParsedYouTubePlayerResponse(
      playabilityStatus = status,
      playabilityReason = reason,
      title = title,
      author = author,
      durationMs = durationMs,
      isLive = isLive,
      candidates = candidates,
      captionTracks = captions,
    )
  }

  private fun parseFormatsArray(array: JSONArray?): List<ParsedFormat> {
    if (array == null || array.length() == 0) return emptyList()
    val result = ArrayList<ParsedFormat>(array.length())
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      val url = item.optString("url").trim().takeIf { it.startsWith("http") } ?: continue
      val rawMime = item.optString("mimeType").trim()
      val baseMime = rawMime.substringBefore(';').trim().lowercase()
      val codecs =
        Regex("""codecs="([^"]+)"""").find(rawMime)?.groupValues?.getOrNull(1).orEmpty().lowercase()
      val width = item.optInt("width", 0)
      val height = item.optInt("height", 0)
      val bitrate = item.optInt("bitrate", 0)
      val itag = item.optInt("itag", -1)
      val isVideoMime = baseMime.startsWith("video/")
      val isAudioMime = baseMime.startsWith("audio/")
      val audioTrackObj = item.optJSONObject("audioTrack")
      val isDefaultAudio =
        audioTrackObj?.optBoolean("audioIsDefault", true) ?: true
      val hasAudio =
        isAudioMime ||
          item.has("audioChannels") ||
          item.has("audioSampleRate") ||
          codecs.contains("mp4a") ||
          codecs.contains("opus") ||
          codecs.contains("vorbis")
      val hasVideo = isVideoMime && (width > 0 || height > 0 || codecs.isNotEmpty())
      result.add(
        ParsedFormat(
          itag = itag,
          url = url,
          mimeType = baseMime.ifEmpty { "video/mp4" },
          codecs = codecs,
          width = width,
          height = height,
          bitrate = bitrate,
          hasAudio = hasAudio,
          hasVideo = hasVideo,
          isDefaultAudio = isDefaultAudio,
        )
      )
    }
    return result
  }

  private fun parseCaptions(
    videoId: String,
    captionsObj: JSONObject?,
  ): List<ExternalSubtitleAttachment> {
    val tracksArray =
      captionsObj
        ?.optJSONObject("playerCaptionsTracklistRenderer")
        ?.optJSONArray("captionTracks") ?: return emptyList()

    val result = ArrayList<ExternalSubtitleAttachment>()
    for (i in 0 until minOf(tracksArray.length(), 6)) {
      val obj = tracksArray.optJSONObject(i) ?: continue
      val rawBase = obj.optString("baseUrl").trim().takeIf { it.startsWith("http") } ?: continue
      val vttUrl =
        if (rawBase.contains("fmt=")) rawBase
        else if (rawBase.contains('?')) "$rawBase&fmt=vtt"
        else "$rawBase?fmt=vtt"
      val lang = obj.optString("languageCode").trim().takeIf { it.isNotBlank() } ?: "und"
      val label =
        obj.optJSONObject("name")?.optString("simpleText")?.trim()?.takeIf { it.isNotBlank() }
          ?: obj.optJSONObject("name")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?.trim()?.takeIf { it.isNotBlank() }
          ?: lang.uppercase()
      result.add(
        ExternalSubtitleAttachment(
          videoId = videoId,
          subtitleUri = vttUrl,
          displayName = "$label (YouTube CC)",
          mimeType = MimeTypes.TEXT_VTT,
          language = lang,
          isAutoDiscovered = true,
        )
      )
    }
    return result
  }

  internal fun pickFirstReachableStream(
    originalUrl: String,
    parsed: ParsedYouTubePlayerResponse,
    headers: Map<String, String>,
    verifier: (String, Map<String, String>, Boolean) -> Boolean = ::verifyStreamReachable,
  ): ResolvedNetworkStream? {
    if (parsed.candidates.isEmpty()) return null
    val verifiedStreams = ArrayList<ResolvedNetworkStream>(3)
    for (candidate in parsed.candidates) {
      val isManifest =
        candidate.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
          candidate.media3MimeType == MimeTypes.APPLICATION_MPD
      if (!verifier(candidate.videoUrl, headers, isManifest)) {
        continue
      }
      val companionAudio = candidate.companionAudioUrl
      if (companionAudio != null && !verifier(companionAudio, headers, false)) {
        continue
      }
      verifiedStreams.add(
        ResolvedNetworkStream(
          originalUrl = originalUrl,
          resolvedUrl = candidate.videoUrl,
          media3MimeType = candidate.media3MimeType,
          containerMimeType = candidate.containerMimeType,
          companionAudioUrl = companionAudio,
          companionAudioMimeType = candidate.companionAudioMimeType,
          requestHeaders = headers,
          resolvedTitle = parsed.title,
          resolvedAuthor = parsed.author,
          resolvedDurationMs = parsed.durationMs,
          isLive = parsed.isLive,
          subtitleTracks = parsed.captionTracks,
        )
      )
      if (verifiedStreams.size >= 3) break
    }
    val primary = verifiedStreams.firstOrNull() ?: return null
    return primary.copy(fallbackStreams = verifiedStreams.drop(1))
  }

  private fun verifyStreamReachable(
    url: String,
    headers: Map<String, String>,
    isManifest: Boolean,
  ): Boolean {
    val builder = Request.Builder().url(url).get()
    headers.forEach { (k, v) -> builder.header(k, v) }
    if (!isManifest) {
      builder.header("Range", "bytes=0-255")
    }
    val primaryResult =
      runCatching {
        verifyClient.newCall(builder.build()).execute().use { resp ->
          if (resp.code == 416 && !isManifest) return@use null
          if (!resp.isSuccessful) return@use false
          if (!isManifest) return@use true
          val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
          val peek =
            resp.body?.source()?.let { src ->
              src.request(256L)
              val buf = src.buffer.clone()
              val count = minOf(buf.size, 256L).toInt()
              if (count > 0) buf.readUtf8(count.toLong()) else ""
            }.orEmpty()
          contentType.contains("mpegurl") ||
            contentType.contains("dash") ||
            peek.trimStart().startsWith("#EXTM3U") ||
            peek.contains("<MPD", ignoreCase = true)
        }
      }.getOrDefault(false)
    if (primaryResult != null) return primaryResult

    // Retry once via HEAD if the server rejected Range: bytes=0-255 with HTTP 416
    val headBuilder = Request.Builder().url(url).head()
    headers.forEach { (k, v) -> headBuilder.header(k, v) }
    return runCatching {
      verifyClient.newCall(headBuilder.build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)
  }

  private fun resolveViaPipedFallback(
    originalUrl: String,
    videoId: String,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackDurationMs: Long,
    fallbackCaptions: List<ExternalSubtitleAttachment>,
  ): ResolvedNetworkStream? {
    val browserHeaders = mapOf("User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT)
    for (base in pipedFallbacks) {
      val resolved =
        runCatching {
          val req =
            Request.Builder()
              .url("$base/streams/$videoId")
              .get()
              .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
              .build()
          verifyClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
            val json = JSONObject(body)
            val title = json.optString("title").trim().takeIf { it.isNotBlank() } ?: fallbackTitle
            val author = json.optString("uploader").trim().takeIf { it.isNotBlank() } ?: fallbackAuthor
            val durationMs =
              json.optLong("duration", 0L).takeIf { it > 0L }?.times(1_000L) ?: fallbackDurationMs
            val isLive = json.optBoolean("livestream", false)

            val hls = json.optString("hls").trim().takeIf { it.startsWith("http") }
            if (hls != null && verifyStreamReachable(hls, browserHeaders, true)) {
              return@use ResolvedNetworkStream(
                originalUrl = originalUrl,
                resolvedUrl = hls,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
                requestHeaders = browserHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                isLive = isLive,
                subtitleTracks = fallbackCaptions,
              )
            }

            val videoStreams = json.optJSONArray("videoStreams")
            val audioStreams = json.optJSONArray("audioStreams")
            var muxedUrl: String? = null
            var muxedMime: String? = null
            var bestHeight = -1
            if (videoStreams != null) {
              for (i in 0 until videoStreams.length()) {
                val vs = videoStreams.optJSONObject(i) ?: continue
                if (vs.optBoolean("videoOnly", true)) continue
                val u = vs.optString("url").trim().takeIf { it.startsWith("http") } ?: continue
                val h = vs.optInt("height", 0)
                if (h > bestHeight) {
                  bestHeight = h
                  muxedUrl = u
                  muxedMime = vs.optString("mimeType").substringBefore(';').trim().takeIf { it.isNotBlank() }
                }
              }
            }
            if (muxedUrl != null && verifyStreamReachable(muxedUrl, browserHeaders, false)) {
              return@use ResolvedNetworkStream(
                originalUrl = originalUrl,
                resolvedUrl = muxedUrl,
                media3MimeType = null,
                containerMimeType = muxedMime ?: "video/mp4",
                requestHeaders = browserHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                isLive = isLive,
                subtitleTracks = fallbackCaptions,
              )
            }

            // Try separate video + audio
            var sepVideoUrl: String? = null
            var sepVideoMime: String? = null
            var sepHeight = -1
            if (videoStreams != null) {
              for (i in 0 until videoStreams.length()) {
                val vs = videoStreams.optJSONObject(i) ?: continue
                val u = vs.optString("url").trim().takeIf { it.startsWith("http") } ?: continue
                val mime = vs.optString("mimeType").substringBefore(';').trim()
                val h = vs.optInt("height", 0)
                if (h in 144..1080 && (h > sepHeight || (h == sepHeight && mime.startsWith("video/mp4")))) {
                  sepHeight = h
                  sepVideoUrl = u
                  sepVideoMime = mime
                }
              }
            }
            var sepAudioUrl: String? = null
            var bestBitrate = -1
            if (audioStreams != null) {
              for (i in 0 until audioStreams.length()) {
                val a = audioStreams.optJSONObject(i) ?: continue
                val u = a.optString("url").trim().takeIf { it.startsWith("http") } ?: continue
                val br = a.optInt("bitrate", 0)
                if (br > bestBitrate) {
                  bestBitrate = br
                  sepAudioUrl = u
                }
              }
            }
            if (
              sepVideoUrl != null &&
                sepAudioUrl != null &&
                verifyStreamReachable(sepVideoUrl, browserHeaders, false) &&
                verifyStreamReachable(sepAudioUrl, browserHeaders, false)
            ) {
              return@use ResolvedNetworkStream(
                originalUrl = originalUrl,
                resolvedUrl = sepVideoUrl,
                media3MimeType = null,
                containerMimeType = sepVideoMime ?: "video/mp4",
                companionAudioUrl = sepAudioUrl,
                requestHeaders = browserHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                isLive = isLive,
                subtitleTracks = fallbackCaptions,
              )
            }
            null
          }
        }.getOrNull()
      if (resolved != null) return resolved
    }
    return null
  }

  private fun resolveViaInvidiousFallback(
    originalUrl: String,
    videoId: String,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackDurationMs: Long,
    fallbackCaptions: List<ExternalSubtitleAttachment>,
  ): ResolvedNetworkStream? {
    val browserHeaders = mapOf("User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT)
    for (base in invidiousFallbacks) {
      val resolved =
        runCatching {
          val req =
            Request.Builder()
              .url("$base/api/v1/videos/$videoId?local=true")
              .get()
              .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
              .build()
          verifyClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
            val json = JSONObject(body)
            val title = json.optString("title").trim().takeIf { it.isNotBlank() } ?: fallbackTitle
            val author = json.optString("author").trim().takeIf { it.isNotBlank() } ?: fallbackAuthor
            val durationMs =
              json.optLong("lengthSeconds", 0L).takeIf { it > 0L }?.times(1_000L) ?: fallbackDurationMs
            val isLive = json.optBoolean("liveNow", false)

            fun normalizeProxyUrl(raw: String): String? {
              val trimmed = raw.trim()
              return when {
                trimmed.startsWith("http") -> trimmed
                trimmed.startsWith("/") -> "$base$trimmed"
                else -> null
              }
            }

            val hls = normalizeProxyUrl(json.optString("hlsUrl"))
            if (hls != null && verifyStreamReachable(hls, browserHeaders, true)) {
              return@use ResolvedNetworkStream(
                originalUrl = originalUrl,
                resolvedUrl = hls,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
                requestHeaders = browserHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                isLive = isLive,
                subtitleTracks = fallbackCaptions,
              )
            }

            val formatStreams = json.optJSONArray("formatStreams")
            var bestMuxedUrl: String? = null
            var bestMuxedMime: String? = null
            var bestMuxedRes = -1
            if (formatStreams != null) {
              for (i in 0 until formatStreams.length()) {
                val fs = formatStreams.optJSONObject(i) ?: continue
                val u = normalizeProxyUrl(fs.optString("url")) ?: continue
                val res = fs.optString("resolution").removeSuffix("p").toIntOrNull() ?: 0
                if (res > bestMuxedRes) {
                  bestMuxedRes = res
                  bestMuxedUrl = u
                  bestMuxedMime = fs.optString("type").substringBefore(';').trim().takeIf { it.isNotBlank() }
                }
              }
            }
            if (bestMuxedUrl != null && verifyStreamReachable(bestMuxedUrl, browserHeaders, false)) {
              return@use ResolvedNetworkStream(
                originalUrl = originalUrl,
                resolvedUrl = bestMuxedUrl,
                media3MimeType = null,
                containerMimeType = bestMuxedMime ?: "video/mp4",
                requestHeaders = browserHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                isLive = isLive,
                subtitleTracks = fallbackCaptions,
              )
            }
            null
          }
        }.getOrNull()
      if (resolved != null) return resolved
    }
    return null
  }
}
