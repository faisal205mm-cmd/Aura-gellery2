package com.example.player

import androidx.media3.common.MimeTypes
import com.example.domain.model.ExternalSubtitleAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class ResolvedNetworkStream(
  val originalUrl: String,
  val resolvedUrl: String,
  val media3MimeType: String?,
  val containerMimeType: String?,
  val companionAudioUrl: String? = null,
  val companionAudioMimeType: String? = null,
  val requestHeaders: Map<String, String> = emptyMap(),
  val resolvedTitle: String? = null,
  val resolvedAuthor: String? = null,
  val resolvedDurationMs: Long = 0L,
  val isLive: Boolean = false,
  val subtitleTracks: List<ExternalSubtitleAttachment> = emptyList(),
  val fallbackStreams: List<ResolvedNetworkStream> = emptyList(),
  val resolutionError: String? = null,
)

/**
 * Lightweight pre-playback probe that resolves redirects, YouTube watch/shorts URLs (via
 * [YouTubeStreamResolver]), extensionless HTTP manifests (#EXTM3U / <MPD), and simple HTML video
 * landing pages (og:video / <video src=...>) into ExoPlayer-ready URLs and MIME hints.
 */
object NetworkStreamResolver {

  const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
  private const val USER_AGENT = "AuraMediaPlayer/1.0 (Linux; Android)"
  private const val MAX_PEEK_BYTES = 16_384L

  private val probeClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(4_500L, TimeUnit.MILLISECONDS)
      .readTimeout(5_000L, TimeUnit.MILLISECONDS)
      .writeTimeout(4_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val htmlVideoTagRegex =
    Regex(
      """<(?:video|source)[^>]+src\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoRegex =
    Regex(
      """<meta[^>]+(?:property|name)\s*=\s*["']og:video(?::url|:secure_url)?["'][^>]+content\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoReversedRegex =
    Regex(
      """<meta[^>]+content\s*=\s*["']([^"'\s>]+)["'][^>]+(?:property|name)\s*=\s*["']og:video(?::url|:secure_url)?["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val linkVideoSrcRegex =
    Regex(
      """<link[^>]+rel\s*=\s*["']video_src["'][^>]+href\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val embeddedStreamUrlRegex =
    Regex(
      """https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|m4v|mkv|webm|mov)(?:\?[^\s"'<>\\]*)?""",
      setOf(RegexOption.IGNORE_CASE),
    )

  @Volatile
  internal var resolverOverrideForTest: (suspend (String) -> ResolvedNetworkStream)? = null

  @Volatile
  internal var youtubeRetryResolverOverrideForTest:
    (suspend (String, Set<String>, Boolean) -> ResolvedNetworkStream)? =
    null

  suspend fun resolve(
    rawUrl: String,
    skipUrls: Set<String> = emptySet(),
    preferProxyFallback: Boolean = false,
  ): ResolvedNetworkStream =
    withContext(Dispatchers.IO) {
      youtubeRetryResolverOverrideForTest?.let {
        return@withContext it(rawUrl, skipUrls, preferProxyFallback)
      }
      resolverOverrideForTest?.let { return@withContext it(rawUrl) }

      val validated = NetworkStreamUrlValidator.validate(rawUrl)
      val normalized =
        (validated as? StreamUrlValidationResult.Valid)?.normalizedUrl ?: rawUrl.trim()
      val initialProtocol = (validated as? StreamUrlValidationResult.Valid)?.protocol
      val initialMedia3Mime = initialProtocol?.media3MimeType
      val initialContainerMime =
        (validated as? StreamUrlValidationResult.Valid)?.inferredContainerMime

      if (initialProtocol == StreamProtocol.YOUTUBE || YouTubeUrlParser.parse(normalized) != null) {
        return@withContext YouTubeStreamResolver.resolve(
          rawUrl = normalized,
          skipUrls = skipUrls,
          preferProxyFallback = preferProxyFallback,
        )
      }

      val lower = normalized.lowercase()
      val hasExplicitAdaptiveExtension =
        lower.endsWith(".m3u8") ||
          lower.contains(".m3u8?") ||
          lower.contains(".m3u8#") ||
          lower.endsWith(".mpd") ||
          lower.contains(".mpd?") ||
          lower.contains(".mpd#")

      if (hasExplicitAdaptiveExtension) {
        return@withContext ResolvedNetworkStream(
          originalUrl = rawUrl,
          resolvedUrl = normalized,
          media3MimeType = initialMedia3Mime,
          containerMimeType = initialContainerMime,
        )
      }

      runCatching {
        probeHttpStream(
          originalInput = rawUrl,
          url = normalized,
          fallbackMedia3Mime = initialMedia3Mime,
          fallbackContainerMime = initialContainerMime,
        )
      }.getOrNull()
        ?: ResolvedNetworkStream(
          originalUrl = rawUrl,
          resolvedUrl = normalized,
          media3MimeType = initialMedia3Mime,
          containerMimeType = initialContainerMime,
        )
    }

  private fun probeHttpStream(
    originalInput: String,
    url: String,
    fallbackMedia3Mime: String?,
    fallbackContainerMime: String?,
  ): ResolvedNetworkStream {
    var finalUrl = url
    var contentType: String? = null
    var shouldPeekBody = true

    // 1. Lightweight HEAD probe to resolve redirects and check Content-Type
    runCatching {
      val headRequest =
        Request.Builder()
          .url(url)
          .head()
          .header("User-Agent", USER_AGENT)
          .build()
      probeClient.newCall(headRequest).execute().use { response ->
        if (response.isSuccessful) {
          finalUrl = response.request.url.toString()
          contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
          if (isDefinitiveVideoOrManifestMime(contentType)) {
            shouldPeekBody = false
          }
        }
      }
    }

    val headMedia3Mime = mapHeaderToMedia3Mime(finalUrl, contentType)
    if (!shouldPeekBody && (headMedia3Mime != null || isDirectVideoMime(contentType))) {
      return ResolvedNetworkStream(
        originalUrl = originalInput,
        resolvedUrl = finalUrl,
        media3MimeType = headMedia3Mime,
        containerMimeType = contentType ?: fallbackContainerMime,
      )
    }

    // 2. Peek first 16 KB if extension/HEAD didn't conclusively identify a video/manifest
    val rangeRequest =
      Request.Builder()
        .url(finalUrl)
        .get()
        .header("User-Agent", USER_AGENT)
        .header("Range", "bytes=0-${MAX_PEEK_BYTES - 1}")
        .build()

    return probeClient.newCall(rangeRequest).execute().use { response ->
      val resolvedAfterGet = response.request.url.toString()
      val headerMime =
        response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: contentType

      if (response.isSuccessful) {
        val fromHeader = mapHeaderToMedia3Mime(resolvedAfterGet, headerMime)
        if (fromHeader != null) {
          return@use ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = resolvedAfterGet,
            media3MimeType = fromHeader,
            containerMimeType = headerMime ?: fromHeader,
          )
        }

        if (isDirectVideoMime(headerMime)) {
          return@use ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = resolvedAfterGet,
            media3MimeType = null,
            containerMimeType = headerMime ?: fallbackContainerMime,
          )
        }

        val bodyBytes =
          response.body?.source()?.let { source ->
            source.request(MAX_PEEK_BYTES)
            val buffer = source.buffer.clone()
            val count = minOf(buffer.size, MAX_PEEK_BYTES)
            if (count > 0L) buffer.readByteArray(count) else ByteArray(0)
          } ?: ByteArray(0)

        if (bodyBytes.isNotEmpty()) {
          val textPreview =
            bodyBytes
              .decodeToString(0, minOf(bodyBytes.size, MAX_PEEK_BYTES.toInt()))
              .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
          val previewLower = textPreview.lowercase()

          when {
            textPreview.startsWith("#EXTM3U") -> {
              return@use ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = resolvedAfterGet,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
              )
            }
            previewLower.contains("<mpd") &&
              (previewLower.contains("dash") || previewLower.contains("xmlns") || previewLower.contains("<period")) -> {
              return@use ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = resolvedAfterGet,
                media3MimeType = MimeTypes.APPLICATION_MPD,
                containerMimeType = MimeTypes.APPLICATION_MPD,
              )
            }
            headerMime == "text/html" ||
              previewLower.startsWith("<!doctype html") ||
              previewLower.startsWith("<html") ||
              previewLower.contains("<video") ||
              previewLower.contains("og:video") -> {
              val extractedUrl = extractMediaUrlFromHtml(textPreview, response.request.url)
              if (extractedUrl != null && extractedUrl != resolvedAfterGet) {
                if (YouTubeUrlParser.parse(extractedUrl) != null) {
                  return@use kotlinx.coroutines.runBlocking {
                    YouTubeStreamResolver.resolve(extractedUrl)
                  }
                }
                val extractedValidation =
                  NetworkStreamUrlValidator.validate(extractedUrl) as? StreamUrlValidationResult.Valid
                return@use ResolvedNetworkStream(
                  originalUrl = originalInput,
                  resolvedUrl = extractedUrl,
                  media3MimeType = extractedValidation?.protocol?.media3MimeType,
                  containerMimeType =
                    extractedValidation?.inferredContainerMime ?: fallbackContainerMime,
                )
              }
            }
          }
        }
      }

      val validatedRedirect =
        NetworkStreamUrlValidator.validate(resolvedAfterGet) as? StreamUrlValidationResult.Valid
      val safeUrl = if (response.isSuccessful) resolvedAfterGet else url
      ResolvedNetworkStream(
        originalUrl = originalInput,
        resolvedUrl = safeUrl,
        media3MimeType = validatedRedirect?.protocol?.media3MimeType ?: fallbackMedia3Mime,
        containerMimeType =
          headerMime ?: validatedRedirect?.inferredContainerMime ?: fallbackContainerMime,
      )
    }
  }

  private fun extractMediaUrlFromHtml(html: String, baseUrl: HttpUrl): String? {
    val rawCandidate =
      ogVideoRegex.find(html)?.groupValues?.getOrNull(1)
        ?: ogVideoReversedRegex.find(html)?.groupValues?.getOrNull(1)
        ?: linkVideoSrcRegex.find(html)?.groupValues?.getOrNull(1)
        ?: htmlVideoTagRegex.find(html)?.groupValues?.getOrNull(1)
        ?: embeddedStreamUrlRegex.find(html)?.value
        ?: return null

    val cleaned = rawCandidate.replace("&amp;", "&").trim()
    return baseUrl.resolve(cleaned)?.toString() ?: cleaned
  }

  private fun isDefinitiveVideoOrManifestMime(contentType: String?): Boolean {
    if (contentType.isNullOrBlank()) return false
    return isAdaptivePlaylistMime(contentType) || isDirectVideoMime(contentType)
  }

  private fun isAdaptivePlaylistMime(contentType: String?): Boolean {
    val mime = contentType?.lowercase() ?: return false
    return mime.contains("mpegurl") || mime == "application/dash+xml"
  }

  private fun isDirectVideoMime(contentType: String?): Boolean {
    val mime = contentType?.lowercase() ?: return false
    return mime.startsWith("video/") || mime == "application/mp4"
  }

  private fun mapHeaderToMedia3Mime(url: String, contentType: String?): String? {
    val mime = contentType?.lowercase().orEmpty()
    val urlLower = url.lowercase()
    return when {
      mime.contains("mpegurl") ||
        urlLower.endsWith(".m3u8") ||
        urlLower.contains(".m3u8?") ||
        urlLower.contains(".m3u8#") -> MimeTypes.APPLICATION_M3U8
      mime == "application/dash+xml" ||
        urlLower.endsWith(".mpd") ||
        urlLower.contains(".mpd?") ||
        urlLower.contains(".mpd#") -> MimeTypes.APPLICATION_MPD
      else -> null
    }
  }
}
