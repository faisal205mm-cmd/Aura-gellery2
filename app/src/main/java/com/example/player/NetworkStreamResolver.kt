package com.example.player

import androidx.media3.common.MimeTypes
import com.example.domain.model.ExternalSubtitleAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * Lightweight, non-blocking HTTP probe for Network Stream URLs.
 * Follows redirects (including HTTP <-> HTTPS), inspects Content-Type headers,
 * peeks up to 32KB when needed to sniff HLS (#EXTM3U) / DASH (<MPD) / HTML <video> links,
 * and falls back safely to the validator-inferred metadata if probing is blocked or times out.
 */
object NetworkStreamResolver {

  const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

  private val probeClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(4_000L, TimeUnit.MILLISECONDS)
      .readTimeout(4_000L, TimeUnit.MILLISECONDS)
      .writeTimeout(4_000L, TimeUnit.MILLISECONDS)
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
      """<meta[^>]+(?:property|name)\s*=\s*["']og:video(?::(?:url|secure_url))?["'][^>]+content\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoReversedRegex =
    Regex(
      """<meta[^>]+content\s*=\s*["']([^"'\s>]+)["'][^>]+(?:property|name)\s*=\s*["']og:video(?::(?:url|secure_url))?["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val embeddedStreamUrlRegex =
    Regex(
      """https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|mkv|webm|mov|ts|avi|flv)(?:\?[^\s"'<>\\]*)?""",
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

      val probed =
        runCatching { probeHttpStream(normalized, initialMedia3Mime, initialContainerMime) }
          .getOrNull()

      probed
        ?: ResolvedNetworkStream(
          originalUrl = rawUrl,
          resolvedUrl = normalized,
          media3MimeType = initialMedia3Mime,
          containerMimeType = initialContainerMime,
        )
    }

  private fun probeHttpStream(
    url: String,
    fallbackMedia3Mime: String?,
    fallbackContainerMime: String?,
  ): ResolvedNetworkStream? {
    // 1. Try lightweight HEAD first to resolve redirects and Content-Type
    val headRequest =
      Request.Builder()
        .url(url)
        .head()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Accept", "*/*")
        .build()

    var finalUrl = url
    var contentType: String? = null
    var shouldPeekBody = true

    runCatching {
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
        originalUrl = url,
        resolvedUrl = finalUrl,
        media3MimeType = headMedia3Mime,
        containerMimeType = contentType ?: fallbackContainerMime,
      )
    }

    // 2. Peek first bytes via ranged GET (covers servers blocking HEAD, extensionless playlists, or HTML wrappers)
    val getRequest =
      Request.Builder()
        .url(finalUrl)
        .get()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Accept", "*/*")
        .header("Range", "bytes=0-16383")
        .build()

    probeClient.newCall(getRequest).execute().use { response ->
      val resolvedAfterGet = response.request.url.toString()
      val headerMime =
        response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: contentType
      val fromHeader = mapHeaderToMedia3Mime(resolvedAfterGet, headerMime)
      if (fromHeader != null) {
        return ResolvedNetworkStream(
          originalUrl = url,
          resolvedUrl = resolvedAfterGet,
          media3MimeType = fromHeader,
          containerMimeType = headerMime ?: fromHeader,
        )
      }

      if (isDirectVideoMime(headerMime)) {
        return ResolvedNetworkStream(
          originalUrl = url,
          resolvedUrl = resolvedAfterGet,
          media3MimeType = null,
          containerMimeType = headerMime ?: fallbackContainerMime,
        )
      }

      val bodyBytes =
        response.body?.source()?.let { source ->
          source.request(16_384L)
          val buffer = source.buffer.clone()
          val count = minOf(buffer.size, 16_384L).toInt()
          if (count > 0) buffer.readByteArray(count.toLong()) else ByteArray(0)
        } ?: ByteArray(0)

      if (bodyBytes.isNotEmpty() && response.isSuccessful) {
        val textPreview =
          bodyBytes
            .decodeToString(0, minOf(bodyBytes.size, 16_384))
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val previewLower = textPreview.lowercase()

        when {
          textPreview.startsWith("#EXTM3U") -> {
            return ResolvedNetworkStream(
              originalUrl = url,
              resolvedUrl = resolvedAfterGet,
              media3MimeType = MimeTypes.APPLICATION_M3U8,
              containerMimeType = MimeTypes.APPLICATION_M3U8,
            )
          }
          previewLower.contains("<mpd") &&
            (previewLower.contains("dash") ||
              previewLower.contains("xmlns") ||
              previewLower.contains("<period")) -> {
            return ResolvedNetworkStream(
              originalUrl = url,
              resolvedUrl = resolvedAfterGet,
              media3MimeType = MimeTypes.APPLICATION_MPD,
              containerMimeType = MimeTypes.APPLICATION_MPD,
            )
          }
          headerMime == "text/html" ||
            previewLower.startsWith("<!doctype html") ||
            previewLower.startsWith("<html") -> {
            val extractedUrl = extractMediaUrlFromHtml(textPreview, response.request.url)
            if (extractedUrl != null && extractedUrl != resolvedAfterGet) {
              if (YouTubeUrlParser.parse(extractedUrl) != null) {
                return kotlinx.coroutines.runBlocking {
                  YouTubeStreamResolver.resolve(extractedUrl)
                }
              }
              val extractedValidation =
                NetworkStreamUrlValidator.validate(extractedUrl) as? StreamUrlValidationResult.Valid
              return ResolvedNetworkStream(
                originalUrl = url,
                resolvedUrl = extractedUrl,
                media3MimeType = extractedValidation?.protocol?.media3MimeType,
                containerMimeType = extractedValidation?.inferredContainerMime ?: fallbackContainerMime,
              )
            }
          }
        }
      }

      val validatedRedirect =
        NetworkStreamUrlValidator.validate(resolvedAfterGet) as? StreamUrlValidationResult.Valid
      return ResolvedNetworkStream(
        originalUrl = url,
        resolvedUrl = resolvedAfterGet,
        media3MimeType = validatedRedirect?.protocol?.media3MimeType ?: fallbackMedia3Mime,
        containerMimeType = headerMime ?: validatedRedirect?.inferredContainerMime ?: fallbackContainerMime,
      )
    }
  }

  private fun extractMediaUrlFromHtml(html: String, baseUrl: okhttp3.HttpUrl): String? {
    val rawCandidate =
      ogVideoRegex.find(html)?.groupValues?.getOrNull(1)
        ?: ogVideoReversedRegex.find(html)?.groupValues?.getOrNull(1)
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
