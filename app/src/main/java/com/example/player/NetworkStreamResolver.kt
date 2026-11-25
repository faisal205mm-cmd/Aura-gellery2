package com.example.player

import androidx.media3.common.MimeTypes
import com.example.domain.model.ExternalSubtitleAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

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
  val requiresWebPlayerFallback: Boolean = false,
)

/**
 * Multi-tier resolver for Network Stream URLs:
 * 1. YouTube links -> [YouTubeStreamResolver] (native ExoPlayer SW streams).
 * 2. Popular web video platforms (Vimeo, Dailymotion, Streamable) -> public config/HLS/MP4 extraction.
 * 3. General HTTP/HTTPS URLs -> redirect-following HEAD/GET probe (with Referer/Origin retry on 401/403),
 *    HLS/DASH BOM-safe manifest sniffing, and deep 512KB HTML/JSON-LD/JS/iframe media extraction.
 * 4. Optional live Android WebView sniffer ([webSniffer]) for JS-rendered, cookie-gated, or
 *    hotlink-protected websites — returning direct streams + cookies/Referer for ExoPlayer SW, or
 *    signaling [ResolvedNetworkStream.requiresWebPlayerFallback] for blob:// MSE players.
 */
object NetworkStreamResolver {

  const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

  private const val MAX_TEXT_INSPECT_BYTES = 524_288L // 512 KB for HTML/JSON/Manifests
  private const val MAX_BINARY_PEEK_BYTES = 16_384L // 16 KB peek for unknown binary bodies

  private val probeClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
      .readTimeout(6_000L, TimeUnit.MILLISECONDS)
      .writeTimeout(5_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val htmlVideoTagRegex =
    Regex(
      """<(?:video|source)[^>]+(?:src|data-src)\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoRegex =
    Regex(
      """<meta[^>]+(?:property|name)\s*=\s*["'](?:og:video(?::(?:url|secure_url))?|twitter:player:stream)["'][^>]+content\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoReversedRegex =
    Regex(
      """<meta[^>]+content\s*=\s*["']([^"'\s>]+)["'][^>]+(?:property|name)\s*=\s*["'](?:og:video(?::(?:url|secure_url))?|twitter:player:stream)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val linkVideoSrcRegex =
    Regex(
      """<link[^>]+rel\s*=\s*["']video_src["'][^>]+href\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val jsonMediaFieldRegex =
    Regex(
      """"(?:contentUrl|hlsUrl|hls_url|hls|dashUrl|dash_url|dash|playbackUrl|streamUrl|stream_url|videoUrl|video_url|mp4|file|src)"\s*:\s*"(https?:[^"\\]+(?:\?[^"\\]*)?)"""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val iframeSrcRegex =
    Regex(
      """<iframe[^>]+(?:src|data-src)\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val htmlTitleRegex =
    Regex("""<title[^>]*>([^<]{1,180})</title>""", setOf(RegexOption.IGNORE_CASE))
  private val embeddedStreamUrlRegex =
    Regex(
      """https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|m4v|mkv|webm|mov|ts|avi|flv)(?:\?[^\s"'<>\\]*)?""",
      setOf(RegexOption.IGNORE_CASE),
    )

  private val vimeoUrlRegex =
    Regex("""^https?://(?:www\.|player\.)?vimeo\.com/(?:video/|channels/[^/]+/|groups/[^/]+/videos/)?(\d+)""", RegexOption.IGNORE_CASE)
  private val dailymotionUrlRegex =
    Regex("""^https?://(?:(?:www\.|touch\.)?dailymotion\.com/(?:video|embed/video)|dai\.ly)/([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)
  private val streamableUrlRegex =
    Regex("""^https?://(?:www\.)?streamable\.com/(?:e/)?([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)

  @Volatile
  internal var resolverOverrideForTest: (suspend (String) -> ResolvedNetworkStream)? = null

  @Volatile
  internal var youtubeRetryResolverOverrideForTest:
    (suspend (String, Set<String>, Boolean) -> ResolvedNetworkStream)? =
    null

  @Volatile
  var webSniffer: (suspend (String) -> ResolvedNetworkStream?)? = null

  @Volatile
  internal var webSnifferOverrideForTest: (suspend (String) -> ResolvedNetworkStream?)? = null

  suspend fun resolve(
    rawUrl: String,
    skipUrls: Set<String> = emptySet(),
    preferProxyFallback: Boolean = false,
    preferWebSniff: Boolean = false,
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

      if (hasExplicitAdaptiveExtension && !preferWebSniff) {
        return@withContext ResolvedNetworkStream(
          originalUrl = rawUrl,
          resolvedUrl = normalized,
          media3MimeType = initialMedia3Mime,
          containerMimeType = initialContainerMime,
        )
      }

      if (!preferWebSniff) {
        // Check well-known public web video hosts before generic HTML probing
        runCatching { resolveKnownVideoHost(rawUrl, normalized, skipUrls) }
          .getOrNull()
          ?.let { return@withContext it }
      }

      val probeOutcome =
        if (!preferWebSniff) {
          runCatching {
            probeHttpStream(
              originalInput = rawUrl,
              url = normalized,
              fallbackMedia3Mime = initialMedia3Mime,
              fallbackContainerMime = initialContainerMime,
              depth = 0,
            )
          }.getOrNull()
        } else {
          null
        }

      if (probeOutcome?.stream != null && probeOutcome.stream.resolvedUrl !in skipUrls) {
        return@withContext probeOutcome.stream
      }

      val shouldTryWebSniffer =
        preferWebSniff ||
          probeOutcome?.needsWebSniff == true ||
          probeOutcome == null

      if (shouldTryWebSniffer) {
        val sniffer = webSnifferOverrideForTest ?: webSniffer
        if (sniffer != null) {
          val sniffed = runCatching { sniffer(normalized) }.getOrNull()
          if (sniffed != null && (sniffed.requiresWebPlayerFallback || sniffed.resolvedUrl !in skipUrls)) {
            return@withContext sniffed
          }
        }
      }

      probeOutcome?.fallbackStream
        ?: ResolvedNetworkStream(
          originalUrl = rawUrl,
          resolvedUrl = normalized,
          media3MimeType = initialMedia3Mime,
          containerMimeType = initialContainerMime,
        )
    }

  private data class HttpProbeOutcome(
    val stream: ResolvedNetworkStream? = null,
    val fallbackStream: ResolvedNetworkStream? = null,
    val needsWebSniff: Boolean = false,
  )

  private fun probeHttpStream(
    originalInput: String,
    url: String,
    fallbackMedia3Mime: String?,
    fallbackContainerMime: String?,
    extraRequestHeaders: Map<String, String> = emptyMap(),
    depth: Int,
  ): HttpProbeOutcome {
    if (depth > 2) return HttpProbeOutcome()

    val targetHttpUrl = url.toHttpUrlOrNull()
    val hostRefererHeaders =
      if (targetHttpUrl != null) {
        val origin = "${targetHttpUrl.scheme}://${targetHttpUrl.host}"
        mapOf(
          "Referer" to "$origin/",
          "Origin" to origin,
        )
      } else {
        emptyMap()
      }

    // 1. Try lightweight HEAD first (retry with Referer/Origin if server returns 401/403)
    var activeHeaders = extraRequestHeaders
    var finalUrl = url
    var contentType: String? = null
    var headBlocked = false
    var shouldPeekBody = true

    fun executeHead(headersToUse: Map<String, String>): Int {
      val builder =
        Request.Builder()
          .url(url)
          .head()
          .header("User-Agent", BROWSER_USER_AGENT)
          .header("Accept", "*/*")
      headersToUse.forEach { (k, v) -> builder.header(k, v) }
      AuraStreamHeaderRegistry.cookiesForUri(url)?.let { cookie ->
        if (headersToUse.keys.none { it.equals("Cookie", ignoreCase = true) }) {
          builder.header("Cookie", cookie)
        }
      }
      return probeClient.newCall(builder.build()).execute().use { response ->
        if (response.isSuccessful) {
          finalUrl = response.request.url.toString()
          contentType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
          if (isDefinitiveVideoOrManifestMime(contentType)) {
            shouldPeekBody = false
          }
        }
        response.code
      }
    }

    val firstHeadCode = runCatching { executeHead(activeHeaders) }.getOrDefault(-1)
    if (firstHeadCode in listOf(401, 403) && hostRefererHeaders.isNotEmpty() && activeHeaders.isEmpty()) {
      val secondHeadCode = runCatching { executeHead(hostRefererHeaders) }.getOrDefault(-1)
      if (secondHeadCode in 200..299) {
        activeHeaders = hostRefererHeaders
      } else if (secondHeadCode in listOf(401, 403)) {
        headBlocked = true
      }
    }

    val headMedia3Mime = mapHeaderToMedia3Mime(finalUrl, contentType)
    if (!shouldPeekBody && (headMedia3Mime != null || isDirectVideoMime(contentType))) {
      return HttpProbeOutcome(
        stream =
          ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = finalUrl,
            media3MimeType = headMedia3Mime,
            containerMimeType = contentType ?: fallbackContainerMime,
            requestHeaders = buildStreamHeadersForPlayback(finalUrl, activeHeaders),
          )
      )
    }

    // 2. Smart GET probe (without forcing Range so full HTML up to 512KB can be inspected;
    // binary video bodies are closed after 16KB).
    fun executeGet(headersToUse: Map<String, String>): HttpProbeOutcome {
      val builder =
        Request.Builder()
          .url(finalUrl)
          .get()
          .header("User-Agent", BROWSER_USER_AGENT)
          .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
      headersToUse.forEach { (k, v) -> builder.header(k, v) }
      AuraStreamHeaderRegistry.cookiesForUri(finalUrl)?.let { cookie ->
        if (headersToUse.keys.none { it.equals("Cookie", ignoreCase = true) }) {
          builder.header("Cookie", cookie)
        }
      }

      return probeClient.newCall(builder.build()).execute().use { response ->
        val resolvedAfterGet = response.request.url.toString()
        val headerMime =
          response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: contentType

        if (response.code in listOf(401, 403, 406, 429, 503)) {
          return HttpProbeOutcome(
            needsWebSniff = true,
            fallbackStream =
              ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = finalUrl,
                media3MimeType = fallbackMedia3Mime,
                containerMimeType = fallbackContainerMime,
                requestHeaders = buildStreamHeadersForPlayback(finalUrl, headersToUse),
              ),
          )
        }

        if (response.isSuccessful) {
          val fromHeader = mapHeaderToMedia3Mime(resolvedAfterGet, headerMime)
          if (fromHeader != null) {
            return HttpProbeOutcome(
              stream =
                ResolvedNetworkStream(
                  originalUrl = originalInput,
                  resolvedUrl = resolvedAfterGet,
                  media3MimeType = fromHeader,
                  containerMimeType = headerMime ?: fromHeader,
                  requestHeaders = buildStreamHeadersForPlayback(resolvedAfterGet, headersToUse),
                )
            )
          }

          if (isDirectVideoMime(headerMime)) {
            return HttpProbeOutcome(
              stream =
                ResolvedNetworkStream(
                  originalUrl = originalInput,
                  resolvedUrl = resolvedAfterGet,
                  media3MimeType = null,
                  containerMimeType = headerMime ?: fallbackContainerMime,
                  requestHeaders = buildStreamHeadersForPlayback(resolvedAfterGet, headersToUse),
                )
            )
          }

          val isTextLike = isTextOrManifestOrHtmlMime(headerMime)
          val maxInspectBytes = if (isTextLike) MAX_TEXT_INSPECT_BYTES else MAX_BINARY_PEEK_BYTES
          val bodyBytes =
            response.body?.source()?.let { source ->
              source.request(maxInspectBytes)
              val buffer = source.buffer.clone()
              val count = minOf(buffer.size, maxInspectBytes)
              if (count > 0L) buffer.readByteArray(count) else ByteArray(0)
            } ?: ByteArray(0)

          if (bodyBytes.isNotEmpty()) {
            val textPreview =
              bodyBytes
                .decodeToString(0, minOf(bodyBytes.size, maxInspectBytes.toInt()))
                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            val previewLower = textPreview.lowercase()

            when {
              textPreview.startsWith("#EXTM3U") -> {
                return HttpProbeOutcome(
                  stream =
                    ResolvedNetworkStream(
                      originalUrl = originalInput,
                      resolvedUrl = resolvedAfterGet,
                      media3MimeType = MimeTypes.APPLICATION_M3U8,
                      containerMimeType = MimeTypes.APPLICATION_M3U8,
                      requestHeaders = buildStreamHeadersForPlayback(resolvedAfterGet, headersToUse),
                    )
                )
              }
              previewLower.contains("<mpd") &&
                (previewLower.contains("dash") ||
                  previewLower.contains("xmlns") ||
                  previewLower.contains("<period")) -> {
                return HttpProbeOutcome(
                  stream =
                    ResolvedNetworkStream(
                      originalUrl = originalInput,
                      resolvedUrl = resolvedAfterGet,
                      media3MimeType = MimeTypes.APPLICATION_MPD,
                      containerMimeType = MimeTypes.APPLICATION_MPD,
                      requestHeaders = buildStreamHeadersForPlayback(resolvedAfterGet, headersToUse),
                    )
                )
              }
              headerMime == "text/html" ||
                headerMime == "application/xhtml+xml" ||
                previewLower.startsWith("<!doctype html") ||
                previewLower.startsWith("<html") ||
                previewLower.contains("<video") ||
                previewLower.contains("og:video") -> {
                val pageOrigin = "${response.request.url.scheme}://${response.request.url.host}"
                val pageRefererHeaders =
                  mapOf(
                    "Referer" to resolvedAfterGet,
                    "Origin" to pageOrigin,
                  )
                val pageTitle = extractHtmlTitle(textPreview)
                val extractedUrl = extractMediaUrlFromHtml(textPreview, response.request.url)
                if (extractedUrl != null && extractedUrl != resolvedAfterGet) {
                  if (YouTubeUrlParser.parse(extractedUrl) != null) {
                    val ytStream = kotlinx.coroutines.runBlocking {
                      YouTubeStreamResolver.resolve(extractedUrl)
                    }
                    return HttpProbeOutcome(stream = ytStream)
                  }
                  val extractedValidation =
                    NetworkStreamUrlValidator.validate(extractedUrl) as? StreamUrlValidationResult.Valid
                  return HttpProbeOutcome(
                    stream =
                      ResolvedNetworkStream(
                        originalUrl = originalInput,
                        resolvedUrl = extractedUrl,
                        media3MimeType = extractedValidation?.protocol?.media3MimeType,
                        containerMimeType =
                          extractedValidation?.inferredContainerMime ?: fallbackContainerMime,
                        requestHeaders =
                          buildStreamHeadersForPlayback(extractedUrl, pageRefererHeaders),
                        resolvedTitle = pageTitle,
                      )
                  )
                }

                // Follow embedded video <iframe> if no direct stream was in the outer page
                val iframeUrl = extractVideoIframeFromHtml(textPreview, response.request.url)
                if (iframeUrl != null && iframeUrl != resolvedAfterGet && depth < 2) {
                  if (YouTubeUrlParser.parse(iframeUrl) != null) {
                    val ytStream = kotlinx.coroutines.runBlocking {
                      YouTubeStreamResolver.resolve(iframeUrl)
                    }
                    return HttpProbeOutcome(stream = ytStream)
                  }
                  val nested =
                    runCatching {
                      probeHttpStream(
                        originalInput = originalInput,
                        url = iframeUrl,
                        fallbackMedia3Mime = fallbackMedia3Mime,
                        fallbackContainerMime = fallbackContainerMime,
                        extraRequestHeaders = pageRefererHeaders,
                        depth = depth + 1,
                      )
                    }.getOrNull()
                  if (nested?.stream != null) {
                    return HttpProbeOutcome(
                      stream =
                        nested.stream.copy(
                          resolvedTitle = nested.stream.resolvedTitle ?: pageTitle,
                        )
                    )
                  }
                }

                // HTML page had no statically extractable stream -> allow live WebView sniffer
                return HttpProbeOutcome(
                  needsWebSniff = true,
                  fallbackStream =
                    ResolvedNetworkStream(
                      originalUrl = originalInput,
                      resolvedUrl = resolvedAfterGet,
                      media3MimeType = fallbackMedia3Mime,
                      containerMimeType = headerMime ?: fallbackContainerMime,
                      resolvedTitle = pageTitle,
                    ),
                )
              }
            }
          }
        }

        val validatedRedirect =
          NetworkStreamUrlValidator.validate(resolvedAfterGet) as? StreamUrlValidationResult.Valid
        val safeUrl = if (response.isSuccessful) resolvedAfterGet else url
        val resultStream =
          ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = safeUrl,
            media3MimeType = validatedRedirect?.protocol?.media3MimeType ?: fallbackMedia3Mime,
            containerMimeType =
              headerMime ?: validatedRedirect?.inferredContainerMime ?: fallbackContainerMime,
            requestHeaders = buildStreamHeadersForPlayback(safeUrl, headersToUse),
          )
        HttpProbeOutcome(
          stream = if (response.isSuccessful) resultStream else null,
          fallbackStream = resultStream,
          needsWebSniff = !response.isSuccessful && response.code in listOf(401, 403, 406, 429, 503),
        )
      }
    }

    val firstGetOutcome = executeGet(activeHeaders)
    if (
      firstGetOutcome.needsWebSniff &&
        activeHeaders.isEmpty() &&
        hostRefererHeaders.isNotEmpty() &&
        !headBlocked
    ) {
      val refererGetOutcome = executeGet(hostRefererHeaders)
      if (refererGetOutcome.stream != null) {
        return refererGetOutcome
      }
    }
    return firstGetOutcome
  }

  private fun resolveKnownVideoHost(
    originalInput: String,
    normalizedUrl: String,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    vimeoUrlRegex.find(normalizedUrl)?.groupValues?.getOrNull(1)?.let { videoId ->
      resolveVimeoVideo(originalInput, videoId, skipUrls)?.let { return it }
    }
    dailymotionUrlRegex.find(normalizedUrl)?.groupValues?.getOrNull(1)?.let { videoId ->
      resolveDailymotionVideo(originalInput, videoId, skipUrls)?.let { return it }
    }
    streamableUrlRegex.find(normalizedUrl)?.groupValues?.getOrNull(1)?.let { videoId ->
      resolveStreamableVideo(originalInput, videoId, skipUrls)?.let { return it }
    }
    return null
  }

  private fun resolveVimeoVideo(
    originalInput: String,
    videoId: String,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    val configUrl = "https://player.vimeo.com/video/$videoId/config"
    val request =
      Request.Builder()
        .url(configUrl)
        .get()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Referer", "https://vimeo.com/")
        .header("Origin", "https://vimeo.com")
        .header("Accept", "application/json")
        .build()

    return probeClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) return null
      val body = response.body?.string() ?: return null
      val json = JSONObject(body)
      val videoObj = json.optJSONObject("video")
      val title = videoObj?.optString("title")?.takeIf { it.isNotBlank() }
      val author = videoObj?.optJSONObject("owner")?.optString("name")?.takeIf { it.isNotBlank() }
      val durationMs = (videoObj?.optLong("duration", 0L) ?: 0L) * 1_000L
      val files = json.optJSONObject("request")?.optJSONObject("files") ?: return null

      val headers =
        mapOf(
          "User-Agent" to BROWSER_USER_AGENT,
          "Referer" to "https://player.vimeo.com/",
          "Origin" to "https://player.vimeo.com",
        )

      val candidates = mutableListOf<ResolvedNetworkStream>()

      // Prefer HLS stream first (best adaptive + SW compatibility)
      val hlsObj = files.optJSONObject("hls")
      val defaultCdn = hlsObj?.optString("default_cdn").orEmpty()
      val cdnsObj = hlsObj?.optJSONObject("cdns")
      val hlsUrl =
        cdnsObj?.optJSONObject(defaultCdn)?.optString("url")?.takeIf { it.isNotBlank() }
          ?: cdnsObj?.keys()?.asSequence()?.firstNotNullOfOrNull { key ->
            cdnsObj.optJSONObject(key)?.optString("url")?.takeIf { it.isNotBlank() }
          }
      if (!hlsUrl.isNullOrBlank() && hlsUrl !in skipUrls) {
        candidates.add(
          ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = hlsUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            requestHeaders = headers,
            resolvedTitle = title,
            resolvedAuthor = author,
            resolvedDurationMs = durationMs,
          )
        )
      }

      // Progressive MP4 sorted highest quality <= 1080p first
      val progArray = files.optJSONArray("progressive")
      if (progArray != null) {
        val mp4s =
          (0 until progArray.length())
            .mapNotNull { idx -> progArray.optJSONObject(idx) }
            .filter { obj -> obj.optString("url").isNotBlank() && obj.optString("url") !in skipUrls }
            .sortedByDescending { obj ->
              val h = obj.optInt("height", 0)
              if (h <= 1080) h + 10_000 else h
            }
        mp4s.forEach { obj ->
          candidates.add(
            ResolvedNetworkStream(
              originalUrl = originalInput,
              resolvedUrl = obj.optString("url"),
              media3MimeType = null,
              containerMimeType = obj.optString("mime").ifBlank { "video/mp4" },
              requestHeaders = headers,
              resolvedTitle = title,
              resolvedAuthor = author,
              resolvedDurationMs = durationMs,
            )
          )
        }
      }

      val primary = candidates.firstOrNull() ?: return null
      primary.copy(fallbackStreams = candidates.drop(1))
    }
  }

  private fun resolveDailymotionVideo(
    originalInput: String,
    videoId: String,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    val metaUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
    val request =
      Request.Builder()
        .url(metaUrl)
        .get()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Referer", "https://www.dailymotion.com/")
        .header("Origin", "https://www.dailymotion.com")
        .header("Accept", "application/json")
        .build()

    return probeClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) return null
      val body = response.body?.string() ?: return null
      val json = JSONObject(body)
      if (json.has("error")) return null

      val title = json.optString("title").takeIf { it.isNotBlank() }
      val author = json.optJSONObject("owner")?.optString("screenname")?.takeIf { it.isNotBlank() }
      val durationMs = json.optLong("duration", 0L) * 1_000L
      val qualities = json.optJSONObject("qualities") ?: return null

      val autoArr = qualities.optJSONArray("auto")
      val hlsUrl =
        (0 until (autoArr?.length() ?: 0))
          .mapNotNull { idx -> autoArr?.optJSONObject(idx) }
          .firstOrNull { obj ->
            obj.optString("type").contains("mpegURL", ignoreCase = true) &&
              obj.optString("url").isNotBlank() &&
              obj.optString("url") !in skipUrls
          }
          ?.optString("url")
          ?: return null

      ResolvedNetworkStream(
        originalUrl = originalInput,
        resolvedUrl = hlsUrl,
        media3MimeType = MimeTypes.APPLICATION_M3U8,
        containerMimeType = MimeTypes.APPLICATION_M3U8,
        requestHeaders =
          mapOf(
            "User-Agent" to BROWSER_USER_AGENT,
            "Referer" to "https://www.dailymotion.com/",
            "Origin" to "https://www.dailymotion.com",
          ),
        resolvedTitle = title,
        resolvedAuthor = author,
        resolvedDurationMs = durationMs,
      )
    }
  }

  private fun resolveStreamableVideo(
    originalInput: String,
    videoId: String,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    val apiUrl = "https://api.streamable.com/videos/$videoId"
    val request =
      Request.Builder()
        .url(apiUrl)
        .get()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Accept", "application/json")
        .build()

    return probeClient.newCall(request).execute().use { response ->
      if (!response.isSuccessful) return null
      val body = response.body?.string() ?: return null
      val json = JSONObject(body)
      val files = json.optJSONObject("files") ?: return null
      val title = json.optString("title").takeIf { it.isNotBlank() }
      val mp4Url =
        files.optJSONObject("mp4")?.optString("url")?.takeIf { it.isNotBlank() && it !in skipUrls }
          ?: files.optJSONObject("mp4-mobile")?.optString("url")?.takeIf { it.isNotBlank() && it !in skipUrls }
          ?: return null

      val fullUrl = if (mp4Url.startsWith("//")) "https:$mp4Url" else mp4Url
      ResolvedNetworkStream(
        originalUrl = originalInput,
        resolvedUrl = fullUrl,
        media3MimeType = null,
        containerMimeType = "video/mp4",
        requestHeaders =
          mapOf(
            "User-Agent" to BROWSER_USER_AGENT,
            "Referer" to "https://streamable.com/",
          ),
        resolvedTitle = title,
      )
    }
  }

  private fun buildStreamHeadersForPlayback(
    targetUrl: String,
    explicitHeaders: Map<String, String>,
  ): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    result["User-Agent"] = BROWSER_USER_AGENT
    explicitHeaders.forEach { (k, v) ->
      if (k.isNotBlank() && v.isNotBlank()) {
        result[k] = v
      }
    }
    if (result.keys.none { it.equals("Cookie", ignoreCase = true) }) {
      AuraStreamHeaderRegistry.cookiesForUri(targetUrl)?.let { cookie ->
        result["Cookie"] = cookie
      }
    }
    return result
  }

  private fun extractHtmlTitle(html: String): String? =
    htmlTitleRegex.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }

  private fun extractMediaUrlFromHtml(html: String, baseUrl: HttpUrl): String? {
    val unescapedHtml =
      html
        .replace("\\/", "/")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\u0026", "&")
        .replace("&amp;", "&")

    val rawCandidate =
      ogVideoRegex.find(unescapedHtml)?.groupValues?.getOrNull(1)
        ?: ogVideoReversedRegex.find(unescapedHtml)?.groupValues?.getOrNull(1)
        ?: linkVideoSrcRegex.find(unescapedHtml)?.groupValues?.getOrNull(1)
        ?: htmlVideoTagRegex.find(unescapedHtml)?.groupValues?.getOrNull(1)
        ?: jsonMediaFieldRegex.findAll(unescapedHtml)
          .mapNotNull { it.groupValues.getOrNull(1) }
          .firstOrNull { isLikelyDirectMediaOrEmbedUrl(it) }
        ?: embeddedStreamUrlRegex.find(unescapedHtml)?.value
        ?: return null

    val cleaned = rawCandidate.trim()
    if (cleaned.startsWith("blob:", ignoreCase = true) || cleaned.startsWith("data:", ignoreCase = true)) {
      return null
    }
    return baseUrl.resolve(cleaned)?.toString() ?: cleaned
  }

  private fun extractVideoIframeFromHtml(html: String, baseUrl: HttpUrl): String? {
    for (match in iframeSrcRegex.findAll(html)) {
      val raw = match.groupValues.getOrNull(1)?.replace("&amp;", "&")?.trim() ?: continue
      val resolved = baseUrl.resolve(raw)?.toString() ?: raw
      val lower = resolved.lowercase()
      if (
        lower.contains("youtube") ||
          lower.contains("youtu.be") ||
          lower.contains("vimeo") ||
          lower.contains("dailymotion") ||
          lower.contains("streamable") ||
          lower.contains("player") ||
          lower.contains("embed") ||
          lower.contains("video")
      ) {
        return resolved
      }
    }
    return null
  }

  private fun isLikelyDirectMediaOrEmbedUrl(url: String): Boolean {
    val lower = url.lowercase()
    return lower.contains(".m3u8") ||
      lower.contains(".mpd") ||
      lower.contains(".mp4") ||
      lower.contains(".m4v") ||
      lower.contains(".webm") ||
      lower.contains(".mkv") ||
      lower.contains(".mov") ||
      lower.contains(".ts") ||
      lower.contains(".flv") ||
      lower.contains("youtube.com") ||
      lower.contains("youtu.be") ||
      lower.contains("player.vimeo.com")
  }

  private fun isTextOrManifestOrHtmlMime(contentType: String?): Boolean {
    if (contentType.isNullOrBlank()) return true
    return contentType.startsWith("text/") ||
      contentType.contains("html") ||
      contentType.contains("xml") ||
      contentType.contains("json") ||
      contentType.contains("mpegurl") ||
      contentType == "application/octet-stream"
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
