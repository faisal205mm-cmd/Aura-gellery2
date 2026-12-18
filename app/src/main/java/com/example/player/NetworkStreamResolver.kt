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
  val sourceTag: String? = null,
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
  private const val MAX_PEEK_BYTES = 524_288L
  private const val MAX_BINARY_PEEK_BYTES = 4_096L
  private const val CACHE_TTL_MS = 60_000L

  private data class CachedStreamEntry(
    val storedAtMs: Long,
    val stream: ResolvedNetworkStream,
  )

  private val resolutionCache = java.util.concurrent.ConcurrentHashMap<String, CachedStreamEntry>()
  private val directMediaPathExtensions =
    setOf(".mp4", ".m4v", ".mkv", ".webm", ".mov", ".avi", ".flv", ".wmv", ".ts", ".m3u8", ".mpd", ".3gp")

  fun hasDirectMediaExtension(url: String): Boolean {
    val cleanPath = url.trim().substringBefore('?').substringBefore('#').lowercase()
    return directMediaPathExtensions.any { cleanPath.endsWith(it) }
  }

  fun clearResolutionCache() {
    resolutionCache.clear()
  }

  private val probeClient: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
      .readTimeout(6_500L, TimeUnit.MILLISECONDS)
      .writeTimeout(5_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val htmlVideoSrcRegex =
    Regex(
      """<(?:video|source)\b[^>]*?\bsrc\s*=\s*(?:["']([^"'\s>]+)["']|([^\s>]+))""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val htmlDataSrcRegex =
    Regex(
      """<(?:video|source)\b[^>]*?\bdata-(?:src|video-src|url|stream)\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoRegex =
    Regex(
      """<meta\b[^>]*?(?:property|name)\s*=\s*["'](?:og:video(?::url|:secure_url)?|twitter:player:stream)["'][^>]*?\bcontent\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val ogVideoReversedRegex =
    Regex(
      """<meta\b[^>]*?\bcontent\s*=\s*["']([^"'\s>]+)["'][^>]*?(?:property|name)\s*=\s*["'](?:og:video(?::url|:secure_url)?|twitter:player:stream)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val linkVideoSrcRegex =
    Regex(
      """<link\b[^>]*?\brel\s*=\s*["']video_src["'][^>]*?\bhref\s*=\s*["']([^"'\s>]+)["']""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val jsonLdMediaRegex =
    Regex(
      """"(?:contentUrl|embedUrl|streamUrl|hlsUrl|dashUrl|videoUrl|playbackUrl)"\s*:\s*"((?:\\/|[^"\\])+)"""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val embeddedStreamUrlRegex =
    Regex(
      """(?:https?:)?(?:\\/|/){2}[^\s"'<>\\]+?\.(?:m3u8|mpd|mp4|m4v|mkv|webm|mov|flv|ts)(?:\?[^\s"'<>\\]*)?""",
      setOf(RegexOption.IGNORE_CASE),
    )
  private val iframeSrcRegex =
    Regex(
      """<iframe\b[^>]*?\bsrc\s*=\s*["']([^"'\s>]+)["']""",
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
    skipSourceTags: Set<String> = emptySet(),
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

      val bypassCache =
        skipUrls.isNotEmpty() || skipSourceTags.isNotEmpty() || preferProxyFallback
      if (bypassCache) {
        resolutionCache.remove(normalized)
      } else {
        val cached = resolutionCache[normalized]
        if (cached != null && System.currentTimeMillis() - cached.storedAtMs <= CACHE_TTL_MS) {
          return@withContext cached.stream
        }
      }

      if (initialProtocol == StreamProtocol.YOUTUBE || YouTubeUrlParser.parse(normalized) != null) {
        val ytResult =
          YouTubeStreamResolver.resolve(
            rawUrl = normalized,
            skipUrls = skipUrls,
            preferProxyFallback = preferProxyFallback,
            skipSourceTags = skipSourceTags,
          )
        if (!bypassCache && ytResult.resolutionError == null) {
          putCachedResolution(normalized, ytResult)
        }
        return@withContext ytResult
      }

      if (initialProtocol == StreamProtocol.FACEBOOK || FacebookStreamResolver.isFacebookUrl(normalized)) {
        val fbResult =
          FacebookStreamResolver.resolve(
            rawUrl = normalized,
            skipUrls = skipUrls,
          )
        if (!bypassCache && fbResult.resolutionError == null) {
          putCachedResolution(normalized, fbResult)
        }
        return@withContext fbResult
      }

      // Resolve known public single-video API platforms (Vimeo, Dailymotion, dai.ly, PeerTube)
      // before probing HTML pages, avoiding premature HTTP 403 failures on webpage fetches.
      val initialHost = runCatching { java.net.URI(normalized).host.orEmpty() }.getOrDefault("")
      if (ChannelStreamResolver.isKnownPlatformSingleVideoUrl(initialHost, normalized)) {
        val apiResolved =
          resolvePlatformSingleVideo(
            originalInput = rawUrl,
            pageUrl = normalized,
            htmlPreview = "",
            skipUrls = skipUrls,
            requestHeaders = buildMediaPlaybackHeaders(normalized, null),
          )
        if (apiResolved != null) {
          if (!bypassCache && apiResolved.resolutionError == null) {
            putCachedResolution(normalized, apiResolved)
          }
          return@withContext apiResolved
        }
      }

      val resolved =
        runCatching {
          probeHttpStream(
            originalInput = rawUrl,
            url = normalized,
            fallbackMedia3Mime = initialMedia3Mime,
            fallbackContainerMime = initialContainerMime,
            skipUrls = skipUrls,
          )
        }.getOrElse { err ->
          ResolvedNetworkStream(
            originalUrl = rawUrl,
            resolvedUrl = normalized,
            media3MimeType = initialMedia3Mime,
            containerMimeType = initialContainerMime,
            resolutionError =
              if (isHtmlLikeUrl(normalized)) {
                "Could not load this webpage to check for an HTML5 video stream (${err.localizedMessage ?: "network error"})."
              } else {
                null
              },
          )
        }
      if (!bypassCache && resolved.resolutionError == null) {
        putCachedResolution(normalized, resolved)
      }
      resolved
    }

  private fun putCachedResolution(key: String, stream: ResolvedNetworkStream) {
    if (resolutionCache.size >= 24) {
      val now = System.currentTimeMillis()
      val iterator = resolutionCache.entries.iterator()
      while (iterator.hasNext()) {
        val entry = iterator.next()
        if (now - entry.value.storedAtMs > CACHE_TTL_MS) {
          iterator.remove()
        }
      }
      if (resolutionCache.size >= 24) {
        resolutionCache.clear()
      }
    }
    resolutionCache[key] = CachedStreamEntry(storedAtMs = System.currentTimeMillis(), stream = stream)
  }

  private fun probeHttpStream(
    originalInput: String,
    url: String,
    fallbackMedia3Mime: String?,
    fallbackContainerMime: String?,
    skipUrls: Set<String>,
    depth: Int = 0,
    refererOverride: String? = null,
    inheritedCookies: String? = null,
  ): ResolvedNetworkStream {
    var finalUrl = url
    var contentType: String? = null
    var shouldPeekBody = true
    var capturedCookies = inheritedCookies

    val probeHeaders = buildProbeHeaders(refererOverride, capturedCookies)

    // 1. Lightweight HEAD probe to resolve redirects, capture cookies, and check Content-Type
    runCatching {
      val headBuilder = Request.Builder().url(url).head()
      probeHeaders.forEach { (k, v) -> headBuilder.header(k, v) }
      probeClient.newCall(headBuilder.build()).execute().use { response ->
        capturedCookies = mergeCookies(capturedCookies, response.headers("Set-Cookie"))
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
    val effectiveMediaHeaders =
      buildMediaPlaybackHeaders(
        pageOrRefererUrl = refererOverride ?: finalUrl,
        cookies = capturedCookies,
      )
    if (!shouldPeekBody && (headMedia3Mime != null || isDirectVideoMime(contentType))) {
      return ResolvedNetworkStream(
        originalUrl = originalInput,
        resolvedUrl = finalUrl,
        media3MimeType = headMedia3Mime,
        containerMimeType = contentType ?: fallbackContainerMime,
        requestHeaders = effectiveMediaHeaders,
      )
    }

    // 2. Peek response bytes via Range GET (retrying un-ranged GET if server denies Range)
    val effectiveProbeHeaders = buildProbeHeaders(refererOverride, capturedCookies)
    return executePeekGet(finalUrl, effectiveProbeHeaders, allowRange = true).use { initialResponse ->
      val response =
        if (!initialResponse.isSuccessful && initialResponse.code in setOf(400, 403, 405, 416)) {
          initialResponse.close()
          executePeekGet(finalUrl, effectiveProbeHeaders, allowRange = false)
        } else {
          initialResponse
        }
      response.use { resp ->
        capturedCookies = mergeCookies(capturedCookies, resp.headers("Set-Cookie"))
        val resolvedAfterGet = resp.request.url.toString()
        val headerMime =
          resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: contentType
        val responseHeaders =
          buildMediaPlaybackHeaders(
            pageOrRefererUrl = refererOverride ?: resolvedAfterGet,
            cookies = capturedCookies,
          )

        if (!resp.isSuccessful) {
          if (resp.code == 401 || resp.code == 403) {
            resolvePlatformSingleVideo(
              originalInput = originalInput,
              pageUrl = resolvedAfterGet,
              htmlPreview = "",
              skipUrls = skipUrls,
              requestHeaders = responseHeaders,
            )?.let { return@use it }
            return@use ResolvedNetworkStream(
              originalUrl = originalInput,
              resolvedUrl = resolvedAfterGet,
              media3MimeType = fallbackMedia3Mime,
              containerMimeType = headerMime ?: fallbackContainerMime,
              requestHeaders = responseHeaders,
              resolutionError =
                "Server denied access to this URL (HTTP ${resp.code}). Protected or login-required sources cannot be bypassed.",
            )
          }
          val validatedRedirect =
            NetworkStreamUrlValidator.validate(resolvedAfterGet) as? StreamUrlValidationResult.Valid
          return@use ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = url,
            media3MimeType = validatedRedirect?.protocol?.media3MimeType ?: fallbackMedia3Mime,
            containerMimeType =
              headerMime ?: validatedRedirect?.inferredContainerMime ?: fallbackContainerMime,
            requestHeaders = responseHeaders,
          )
        }

        val fromHeader = mapHeaderToMedia3Mime(resolvedAfterGet, headerMime)
        if (fromHeader != null) {
          return@use ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = resolvedAfterGet,
            media3MimeType = fromHeader,
            containerMimeType = headerMime ?: fromHeader,
            requestHeaders = responseHeaders,
          )
        }

        if (isDirectVideoMime(headerMime)) {
          return@use ResolvedNetworkStream(
            originalUrl = originalInput,
            resolvedUrl = resolvedAfterGet,
            media3MimeType = null,
            containerMimeType = headerMime ?: fallbackContainerMime,
            requestHeaders = responseHeaders,
          )
        }

        val isHtmlResponse =
          headerMime == "text/html" ||
            headerMime == "application/xhtml+xml" ||
            isHtmlLikeUrl(resolvedAfterGet)
        val maxReadBytes = if (isHtmlResponse || headerMime == null || headerMime.contains("text/")) {
          MAX_PEEK_BYTES
        } else {
          MAX_BINARY_PEEK_BYTES
        }
        val bodyBytes =
          resp.body?.source()?.let { source ->
            source.request(maxReadBytes)
            val buffer = source.buffer.clone()
            val count = minOf(buffer.size, maxReadBytes)
            if (count > 0L) buffer.readByteArray(count) else ByteArray(0)
          } ?: ByteArray(0)

        if (bodyBytes.isNotEmpty()) {
          // Check binary container magic bytes for octet-stream or extensionless URLs
          val sniffedContainer = sniffBinaryVideoContainerMime(bodyBytes)
          if (sniffedContainer != null) {
            return@use ResolvedNetworkStream(
              originalUrl = originalInput,
              resolvedUrl = resolvedAfterGet,
              media3MimeType = null,
              containerMimeType = sniffedContainer,
              requestHeaders = responseHeaders,
            )
          }

          val textPreview =
            bodyBytes
              .decodeToString(0, minOf(bodyBytes.size, maxReadBytes.toInt()))
              .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
          val previewLower = textPreview.lowercase()

          when {
            textPreview.startsWith("#EXTM3U") -> {
              return@use ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = resolvedAfterGet,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
                requestHeaders = responseHeaders,
              )
            }
            previewLower.contains("<mpd") &&
              (previewLower.contains("dash") || previewLower.contains("xmlns") || previewLower.contains("<period")) -> {
              return@use ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = resolvedAfterGet,
                media3MimeType = MimeTypes.APPLICATION_MPD,
                containerMimeType = MimeTypes.APPLICATION_MPD,
                requestHeaders = responseHeaders,
              )
            }
            isHtmlResponse ||
              previewLower.startsWith("<!doctype html") ||
              previewLower.startsWith("<html") ||
              previewLower.contains("<video") ||
              previewLower.contains("og:video") ||
              previewLower.contains("twitter:player:stream") -> {
              val candidates =
                extractMediaCandidatesFromHtml(textPreview, resp.request.url)
                  .filter { it != resolvedAfterGet && it !in skipUrls }

              for (candidate in candidates) {
                if (YouTubeUrlParser.parse(candidate) != null) {
                  val ytResolved =
                    kotlinx.coroutines.runBlocking {
                      YouTubeStreamResolver.resolve(candidate, skipUrls = skipUrls)
                    }
                  if (ytResolved.resolutionError == null) {
                    return@use ytResolved.copy(originalUrl = originalInput)
                  }
                } else if (FacebookStreamResolver.parseVideoRef(candidate) != null) {
                  val fbResolved =
                    kotlinx.coroutines.runBlocking {
                      FacebookStreamResolver.resolve(candidate, skipUrls = skipUrls)
                    }
                  if (fbResolved.resolutionError == null) {
                    return@use fbResolved.copy(originalUrl = originalInput)
                  }
                }
              }

              val pageTitle = extractHtmlPageTitle(textPreview)
              val resolvedDirectOrManifest =
                buildHtmlMediaCandidatesStream(
                  originalInput = originalInput,
                  pageUrl = resolvedAfterGet,
                  candidates = candidates,
                  pageHeaders =
                    buildMediaPlaybackHeaders(
                      pageOrRefererUrl = resolvedAfterGet,
                      cookies = capturedCookies,
                    ),
                  fallbackContainerMime = fallbackContainerMime,
                  pageTitle = pageTitle,
                )
              if (resolvedDirectOrManifest != null) {
                return@use resolvedDirectOrManifest
              }

              // 1-hop safe inspection of authorized HTML5 <iframe> player embeds
              if (depth < 1) {
                val iframeUrls =
                  extractIframeCandidates(textPreview, resp.request.url)
                    .filter { it != resolvedAfterGet && it !in skipUrls }
                for (iframeUrl in iframeUrls.take(2)) {
                  if (YouTubeUrlParser.parse(iframeUrl) != null) {
                    val ytResolved =
                      kotlinx.coroutines.runBlocking {
                        YouTubeStreamResolver.resolve(iframeUrl, skipUrls = skipUrls)
                      }
                    if (ytResolved.resolutionError == null) {
                      return@use ytResolved.copy(originalUrl = originalInput)
                    }
                  } else if (FacebookStreamResolver.isFacebookUrl(iframeUrl)) {
                    val fbResolved =
                      kotlinx.coroutines.runBlocking {
                        FacebookStreamResolver.resolve(iframeUrl, skipUrls = skipUrls)
                      }
                    if (fbResolved.resolutionError == null) {
                      return@use fbResolved.copy(originalUrl = originalInput)
                    }
                  } else {
                    val nested =
                      runCatching {
                        probeHttpStream(
                          originalInput = originalInput,
                          url = iframeUrl,
                          fallbackMedia3Mime = null,
                          fallbackContainerMime = fallbackContainerMime,
                          skipUrls = skipUrls,
                          depth = depth + 1,
                          refererOverride = resolvedAfterGet,
                          inheritedCookies = capturedCookies,
                        )
                      }.getOrNull()
                    if (nested != null && nested.resolutionError == null && nested.resolvedUrl != iframeUrl) {
                      return@use nested
                    }
                  }
                }
              }

              resolvePlatformSingleVideo(
                originalInput = originalInput,
                pageUrl = resolvedAfterGet,
                htmlPreview = textPreview,
                skipUrls = skipUrls,
                requestHeaders = responseHeaders,
              )?.let { return@use it }

              val requiresAuthOrDrm =
                previewLower.contains("drm") && previewLower.contains("license") ||
                  previewLower.contains("paywall") ||
                  (previewLower.contains("type=\"password\"") && candidates.isEmpty())
              val msg =
                if (requiresAuthOrDrm) {
                  "This webpage appears to require login, subscription, or DRM protection that Aura Gellery cannot bypass."
                } else {
                  "No accessible HTML5 video source was found on this webpage."
                }
              return@use ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = resolvedAfterGet,
                media3MimeType = null,
                containerMimeType = "text/html",
                requestHeaders = responseHeaders,
                resolutionError = msg,
              )
            }
          }
        }

        val validatedRedirect =
          NetworkStreamUrlValidator.validate(resolvedAfterGet) as? StreamUrlValidationResult.Valid
        ResolvedNetworkStream(
          originalUrl = originalInput,
          resolvedUrl = resolvedAfterGet,
          media3MimeType = validatedRedirect?.protocol?.media3MimeType ?: fallbackMedia3Mime,
          containerMimeType =
            headerMime ?: validatedRedirect?.inferredContainerMime ?: fallbackContainerMime,
          requestHeaders = responseHeaders,
        )
      }
    }
  }

  private fun executePeekGet(
    url: String,
    headers: Map<String, String>,
    allowRange: Boolean,
  ): okhttp3.Response {
    val builder = Request.Builder().url(url).get()
    headers.forEach { (k, v) -> builder.header(k, v) }
    if (allowRange) {
      builder.header("Range", "bytes=0-${MAX_PEEK_BYTES - 1}")
    }
    return probeClient.newCall(builder.build()).execute()
  }

  private fun buildProbeHeaders(
    refererUrl: String?,
    cookies: String?,
  ): Map<String, String> =
    buildMap {
      put("User-Agent", BROWSER_USER_AGENT)
      put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,video/*,*/*;q=0.8")
      put("Accept-Language", "en-US,en;q=0.9")
      refererUrl?.let { ref ->
        put("Referer", ref)
        runCatching {
          val parsed = java.net.URI(ref)
          if (!parsed.scheme.isNullOrBlank() && !parsed.authority.isNullOrBlank()) {
            put("Origin", "${parsed.scheme}://${parsed.authority}")
          }
        }
      }
      if (!cookies.isNullOrBlank()) {
        put("Cookie", cookies)
      }
    }

  private fun buildMediaPlaybackHeaders(
    pageOrRefererUrl: String?,
    cookies: String?,
  ): Map<String, String> =
    buildMap {
      put("User-Agent", BROWSER_USER_AGENT)
      put("Accept", "*/*")
      put("Accept-Language", "en-US,en;q=0.9")
      pageOrRefererUrl?.let { ref ->
        put("Referer", ref)
        runCatching {
          val parsed = java.net.URI(ref)
          if (!parsed.scheme.isNullOrBlank() && !parsed.authority.isNullOrBlank()) {
            put("Origin", "${parsed.scheme}://${parsed.authority}")
          }
        }
      }
      if (!cookies.isNullOrBlank()) {
        put("Cookie", cookies)
      }
    }

  private fun mergeCookies(existing: String?, setCookieHeaders: List<String>): String? {
    if (setCookieHeaders.isEmpty()) return existing
    val pairs = LinkedHashMap<String, String>()
    existing
      ?.split(';')
      ?.map { it.trim() }
      ?.filter { it.contains('=') }
      ?.forEach { kv ->
        val k = kv.substringBefore('=').trim()
        val v = kv.substringAfter('=').trim()
        if (k.isNotEmpty()) pairs[k] = v
      }
    setCookieHeaders.forEach { header ->
      val nv = header.substringBefore(';').trim()
      if (nv.contains('=')) {
        val k = nv.substringBefore('=').trim()
        val v = nv.substringAfter('=').trim()
        if (k.isNotEmpty()) pairs[k] = v
      }
    }
    return if (pairs.isEmpty()) null else pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
  }

  private fun buildHtmlMediaCandidatesStream(
    originalInput: String,
    pageUrl: String,
    candidates: List<String>,
    pageHeaders: Map<String, String>,
    fallbackContainerMime: String?,
    pageTitle: String? = null,
  ): ResolvedNetworkStream? {
    if (candidates.isEmpty()) return null
    val verified = ArrayList<ResolvedNetworkStream>(3)
    val unverifiedFallbacks = ArrayList<ResolvedNetworkStream>(3)
    for (candidate in candidates.take(6)) {
      if (verified.size >= 3) break
      val validated =
        NetworkStreamUrlValidator.validate(candidate) as? StreamUrlValidationResult.Valid ?: continue
      val probeOutcome = verifyPlayableMediaCandidate(candidate, pageHeaders)
      if (probeOutcome.isHtmlTrap) continue
      val resolvedUrl = probeOutcome.resolvedUrl ?: candidate
      val detectedMedia3Mime =
        probeOutcome.media3MimeType ?: validated.protocol.media3MimeType
      val detectedContainerMime =
        probeOutcome.containerMimeType ?: validated.inferredContainerMime ?: fallbackContainerMime
      val entry =
        ResolvedNetworkStream(
          originalUrl = originalInput,
          resolvedUrl = resolvedUrl,
          media3MimeType = detectedMedia3Mime,
          containerMimeType = detectedContainerMime,
          requestHeaders = pageHeaders,
          resolvedTitle = pageTitle,
        )
      if (probeOutcome.playable) {
        verified.add(entry)
      } else if (unverifiedFallbacks.size < 3) {
        unverifiedFallbacks.add(entry)
      }
    }
    val ordered = verified.ifEmpty { unverifiedFallbacks }
    val primary = ordered.firstOrNull() ?: return null
    return primary.copy(fallbackStreams = ordered.drop(1))
  }

  private fun extractHtmlPageTitle(html: String): String? {
    val ogTitle =
      Regex(
        """<meta\b[^>]*?(?:property|name)\s*=\s*["'](?:og:title|twitter:title|title)["'][^>]*?\bcontent\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
      ).find(html)?.groupValues?.getOrNull(1)
        ?: Regex(
          """<meta\b[^>]*?\bcontent\s*=\s*["']([^"']+)["'][^>]*?(?:property|name)\s*=\s*["'](?:og:title|twitter:title|title)["']""",
          RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.getOrNull(1)
    val rawTitle =
      ogTitle?.takeIf { it.isNotBlank() }
        ?: Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)
    return rawTitle
      ?.replace("&amp;", "&")
      ?.replace("&quot;", "\"")
      ?.replace("&#39;", "'")
      ?.replace("&lt;", "<")
      ?.replace("&gt;", ">")
      ?.replace(Regex("""\s+"""), " ")
      ?.trim()
      ?.takeIf { it.length in 2..160 }
  }

  private data class CandidateProbeOutcome(
    val playable: Boolean,
    val isHtmlTrap: Boolean = false,
    val resolvedUrl: String? = null,
    val media3MimeType: String? = null,
    val containerMimeType: String? = null,
  )

  private fun verifyPlayableMediaCandidate(
    url: String,
    headers: Map<String, String>,
  ): CandidateProbeOutcome =
    runCatching {
      val req =
        Request.Builder()
          .url(url)
          .get()
          .apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=0-4095")
          }
          .build()
      probeClient.newCall(req).execute().use { resp ->
        val ct = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        if (ct == "text/html" || ct == "application/xhtml+xml") {
          return@use CandidateProbeOutcome(playable = false, isHtmlTrap = resp.isSuccessful)
        }
        if (!resp.isSuccessful) {
          return@use CandidateProbeOutcome(playable = false)
        }
        val finalUrl = resp.request.url.toString()
        val peek =
          resp.body?.source()?.let { src ->
            src.request(4_096L)
            val buf = src.buffer.clone()
            val count = minOf(buf.size, 4_096L)
            if (count > 0L) buf.readByteArray(count) else ByteArray(0)
          } ?: ByteArray(0)

        val sniffedContainer = sniffBinaryVideoContainerMime(peek)
        val preview =
          if (peek.isNotEmpty()) {
            peek.decodeToString(0, minOf(peek.size, 1024)).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
          } else {
            ""
          }
        val previewLower = preview.lowercase()
        if (previewLower.startsWith("<!doctype html") || previewLower.startsWith("<html")) {
          return@use CandidateProbeOutcome(playable = false, isHtmlTrap = true)
        }
        val media3Mime =
          when {
            preview.startsWith("#EXTM3U") || ct?.contains("mpegurl") == true -> MimeTypes.APPLICATION_M3U8
            previewLower.contains("<mpd") || ct == "application/dash+xml" -> MimeTypes.APPLICATION_MPD
            else -> mapHeaderToMedia3Mime(finalUrl, ct)
          }
        val containerMime =
          media3Mime
            ?: sniffedContainer
            ?: ct?.takeIf { isDirectVideoMime(it) }
        CandidateProbeOutcome(
          playable = true,
          resolvedUrl = finalUrl,
          media3MimeType = media3Mime,
          containerMimeType = containerMime,
        )
      }
    }.getOrDefault(CandidateProbeOutcome(playable = false))

  internal fun extractMediaCandidatesFromHtml(html: String, baseUrl: HttpUrl): List<String> {
    val rawCandidates = LinkedHashSet<String>()

    fun addCandidate(raw: String?) {
      val cleaned = cleanHtmlExtractedUrl(raw) ?: return
      val resolved = baseUrl.resolve(cleaned)?.toString() ?: cleaned
      if (resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
        rawCandidates.add(resolved)
      }
    }

    // 1. Direct HTML5 <video src=...> / <source src=...> & data-src
    htmlVideoSrcRegex.findAll(html).forEach { match ->
      addCandidate(match.groupValues[1].ifBlank { match.groupValues[2] })
    }
    htmlDataSrcRegex.findAll(html).forEach { match ->
      addCandidate(match.groupValues[1])
    }

    // 2. OpenGraph / Twitter / video_src metadata
    ogVideoRegex.findAll(html).forEach { addCandidate(it.groupValues[1]) }
    ogVideoReversedRegex.findAll(html).forEach { addCandidate(it.groupValues[1]) }
    linkVideoSrcRegex.findAll(html).forEach { addCandidate(it.groupValues[1]) }

    // 3. JSON-LD contentUrl / streamUrl / hlsUrl / dashUrl
    jsonLdMediaRegex.findAll(html).forEach { addCandidate(it.groupValues[1]) }

    // 4. Explicit media/manifest URLs in inline player scripts
    embeddedStreamUrlRegex.findAll(html).forEach { addCandidate(it.value) }

    return rawCandidates
      .sortedByDescending { candidate ->
        val lower = candidate.lowercase()
        when {
          lower.contains(".m3u8") -> 5
          lower.contains(".mpd") -> 4
          lower.contains(".mp4") || lower.contains(".m4v") || lower.contains(".mov") -> 3
          lower.contains(".webm") || lower.contains(".mkv") -> 2
          else -> 1
        }
      }
  }

  private fun extractIframeCandidates(html: String, baseUrl: HttpUrl): List<String> {
    val result = LinkedHashSet<String>()
    iframeSrcRegex.findAll(html).forEach { match ->
      val cleaned = cleanHtmlExtractedUrl(match.groupValues[1]) ?: return@forEach
      val lower = cleaned.lowercase()
      val isNonVideoFacebookPlugin =
        lower.contains("facebook.com/plugins/") && !lower.contains("facebook.com/plugins/video.php")
      if (lower.contains("doubleclick") || lower.contains("googlesyndication") || isNonVideoFacebookPlugin) {
        return@forEach
      }
      val resolved = baseUrl.resolve(cleaned)?.toString() ?: cleaned
      if (resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
        result.add(resolved)
      }
    }
    return result.toList()
  }

  private fun cleanHtmlExtractedUrl(raw: String?): String? {
    val trimmed =
      raw
        ?.replace("\\u0026", "&")
        ?.replace("\\u002F", "/")
        ?.replace("\\/", "/")
        ?.replace("&amp;", "&")
        ?.replace("&#x2F;", "/")
        ?.trim()
        ?.takeIf { it.isNotBlank() } ?: return null
    val lower = trimmed.lowercase()
    if (lower.startsWith("blob:") || lower.startsWith("data:") || lower.startsWith("javascript:")) {
      return null
    }
    return trimmed
  }

  internal fun sniffBinaryVideoContainerMime(bytes: ByteArray): String? {
    if (bytes.size < 4) return null
    // Matroska / WebM EBML header: 1A 45 DF A3
    if (
      bytes[0] == 0x1A.toByte() &&
        bytes[1] == 0x45.toByte() &&
        bytes[2] == 0xDF.toByte() &&
        bytes[3] == 0xA3.toByte()
    ) {
      val headerAscii = bytes.decodeToString(0, minOf(bytes.size, 64)).lowercase()
      return if (headerAscii.contains("webm")) "video/webm" else "video/x-matroska"
    }
    // ISO BMFF (MP4 / QuickTime MOV): box size + "ftyp" at bytes 4..7
    if (bytes.size >= 12 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() && bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()) {
      val brand = bytes.decodeToString(8, 12).lowercase()
      return if (brand.startsWith("qt")) "video/quicktime" else "video/mp4"
    }
    // FLV header: "FLV"
    if (bytes[0] == 'F'.code.toByte() && bytes[1] == 'L'.code.toByte() && bytes[2] == 'V'.code.toByte()) {
      return "video/x-flv"
    }
    // Ogg header: "OggS"
    if (bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() && bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()) {
      return "video/ogg"
    }
    // RIFF AVI header: "RIFF" ... "AVI "
    if (bytes.size >= 12 &&
      bytes[0] == 'R'.code.toByte() &&
      bytes[1] == 'I'.code.toByte() &&
      bytes[2] == 'F'.code.toByte() &&
      bytes[3] == 'F'.code.toByte() &&
      bytes[8] == 'A'.code.toByte() &&
      bytes[9] == 'V'.code.toByte() &&
      bytes[10] == 'I'.code.toByte()
    ) {
      return "video/x-msvideo"
    }
    // MPEG-TS sync byte 0x47 at 0 and 188
    if (bytes.size >= 189 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte()) {
      return "video/mp2t"
    }
    return null
  }

  private fun isHtmlLikeUrl(url: String): Boolean {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return path.endsWith(".html") || path.endsWith(".htm")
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

  private fun resolvePlatformSingleVideo(
    originalInput: String,
    pageUrl: String,
    htmlPreview: String,
    skipUrls: Set<String>,
    requestHeaders: Map<String, String>,
  ): ResolvedNetworkStream? {
    val parsed = pageUrl.toHttpUrlOrNull() ?: return null
    val host = parsed.host.lowercase()
    val path = parsed.encodedPath

    // PeerTube single video (/w/{id} or /videos/watch/{uuid})
    val peerTubeId =
      Regex("""^/(?:w|videos/watch)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
        .find(path)?.groupValues?.getOrNull(1)
    if (peerTubeId != null || htmlPreview.contains("PeerTube", ignoreCase = true)) {
      val idForApi =
        peerTubeId
          ?: Regex("""/videos/watch/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
            .find(path)?.groupValues?.getOrNull(1)
      if (idForApi != null) {
        val portPart = if (parsed.port != 80 && parsed.port != 443) ":${parsed.port}" else ""
        val apiUrl = "${parsed.scheme}://$host$portPart/api/v1/videos/$idForApi"
        fetchJsonObject(apiUrl)?.let { json ->
          val title = json.optString("name").trim().takeIf { it.isNotBlank() }
          val author = json.optJSONObject("channel")?.optString("displayName")?.trim()?.takeIf { it.isNotBlank() }
          val durationMs = json.optLong("duration", 0L).coerceAtLeast(0L) * 1_000L
          val candidates = ArrayList<ResolvedNetworkStream>()

          val playlists = json.optJSONArray("streamingPlaylists")
          for (i in 0 until (playlists?.length() ?: 0)) {
            val playlistUrl =
              playlists?.optJSONObject(i)
                ?.optString("playlistUrl")
                ?.trim()
                ?.takeIf { it.startsWith("http") && it !in skipUrls }
                ?: continue
            candidates +=
              ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = playlistUrl,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
                requestHeaders = requestHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                sourceTag = "peertube_hls",
              )
          }

          val files = json.optJSONArray("files")
          if (files != null && files.length() > 0) {
            (0 until files.length())
              .mapNotNull { files.optJSONObject(it) }
              .sortedBy { file ->
                val h = file.optJSONObject("resolution")?.optInt("id", 0) ?: 0
                when (h) {
                  in 480..720 -> 0
                  in 360..479 -> 1
                  in 721..1080 -> 2
                  else -> 3
                }
              }
              .mapNotNull { it.optString("fileUrl").trim().takeIf { u -> u.startsWith("http") && u !in skipUrls } }
              .distinct()
              .forEach { mp4Url ->
                candidates +=
                  ResolvedNetworkStream(
                    originalUrl = originalInput,
                    resolvedUrl = mp4Url,
                    media3MimeType = null,
                    containerMimeType = "video/mp4",
                    requestHeaders = requestHeaders,
                    resolvedTitle = title,
                    resolvedAuthor = author,
                    resolvedDurationMs = durationMs,
                    sourceTag = "peertube_mp4",
                  )
              }
          }

          if (candidates.isNotEmpty()) {
            val distinct = candidates.distinctBy { it.resolvedUrl }
            return distinct.first().copy(fallbackStreams = distinct.drop(1).take(5))
          }
        }
      }
    }

    // Dailymotion single video (/video/{id}, /embed/video/{id}, or dai.ly/{id})
    val isDailymotion =
      host.contains("dailymotion.com") || host == "dai.ly" || host.endsWith(".dai.ly")
    if (isDailymotion) {
      val dmId =
        when {
          host == "dai.ly" || host.endsWith(".dai.ly") ->
            Regex("""^/([A-Za-z0-9]+)""").find(path)?.groupValues?.getOrNull(1)
          else ->
            Regex("""^/(?:embed/)?video/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
              .find(path)?.groupValues?.getOrNull(1)
        }
      if (dmId != null) {
        val dmHeaders =
          buildMediaPlaybackHeaders(
            pageOrRefererUrl = "https://www.dailymotion.com/video/$dmId",
            cookies = null,
          )
        fetchJsonObject("https://www.dailymotion.com/player/metadata/video/$dmId")?.let { json ->
          val title = json.optString("title").trim().takeIf { it.isNotBlank() }
          val author = json.optJSONObject("owner")?.optString("screenname")?.trim()?.takeIf { it.isNotBlank() }
          val durationMs = json.optLong("duration", 0L).coerceAtLeast(0L) * 1_000L
          val qualitiesObj = json.optJSONObject("qualities")
          val candidates = ArrayList<ResolvedNetworkStream>()

          val preferredKeys = listOf("auto", "720", "480", "380", "1080", "240")
          val seenKeys = LinkedHashSet<String>()
          preferredKeys.forEach { if (qualitiesObj?.has(it) == true) seenKeys.add(it) }
          qualitiesObj?.keys()?.forEach { seenKeys.add(it) }

          for (qKey in seenKeys) {
            val arr = qualitiesObj?.optJSONArray(qKey) ?: continue
            for (i in 0 until arr.length()) {
              val entry = arr.optJSONObject(i) ?: continue
              val streamUrl = entry.optString("url").trim().takeIf { it.startsWith("http") && it !in skipUrls } ?: continue
              val entryType = entry.optString("type").lowercase()
              val isHls = entryType.contains("mpegurl") || streamUrl.contains(".m3u8", ignoreCase = true)
              candidates +=
                ResolvedNetworkStream(
                  originalUrl = originalInput,
                  resolvedUrl = streamUrl,
                  media3MimeType = if (isHls) MimeTypes.APPLICATION_M3U8 else null,
                  containerMimeType = if (isHls) MimeTypes.APPLICATION_M3U8 else "video/mp4",
                  requestHeaders = dmHeaders,
                  resolvedTitle = title,
                  resolvedAuthor = author,
                  resolvedDurationMs = durationMs,
                  sourceTag = if (isHls) "dailymotion_hls" else "dailymotion_mp4",
                )
            }
          }

          if (candidates.isNotEmpty()) {
            val distinct = candidates.distinctBy { it.resolvedUrl }
            return distinct.first().copy(fallbackStreams = distinct.drop(1).take(5))
          }
        }
      }
    }

    // Vimeo public video config fallback
    if (host == "vimeo.com" || host == "www.vimeo.com" || host == "player.vimeo.com") {
      val vimeoId =
        Regex("""/(?:video/|channels/[^/]+/)?(\d{5,12})""", RegexOption.IGNORE_CASE)
          .find(path)?.groupValues?.getOrNull(1)
      if (vimeoId != null) {
        val vimeoHeaders =
          buildMediaPlaybackHeaders(
            pageOrRefererUrl = "https://player.vimeo.com/video/$vimeoId",
            cookies = null,
          )
        fetchJsonObject("https://player.vimeo.com/video/$vimeoId/config")?.let { json ->
          val videoObj = json.optJSONObject("video")
          val title = videoObj?.optString("title")?.trim()?.takeIf { it.isNotBlank() }
          val author = videoObj?.optJSONObject("owner")?.optString("name")?.trim()?.takeIf { it.isNotBlank() }
          val durationMs = (videoObj?.optLong("duration", 0L) ?: 0L).coerceAtLeast(0L) * 1_000L
          val filesObj = json.optJSONObject("request")?.optJSONObject("files")
          val candidates = ArrayList<ResolvedNetworkStream>()

          filesObj?.optJSONArray("progressive")?.let { arr ->
            (0 until arr.length())
              .mapNotNull { arr.optJSONObject(it) }
              .sortedWith(
                compareBy<JSONObject> { obj ->
                  val h = obj.optInt("height", 0)
                  when (h) {
                    in 480..720 -> 0
                    in 360..479 -> 1
                    in 721..1080 -> 2
                    else -> 3
                  }
                }.thenByDescending { it.optInt("height", 0) },
              )
              .mapNotNull { obj ->
                val url = obj.optString("url").trim().takeIf { u -> u.startsWith("http") && u !in skipUrls }
                val mime = obj.optString("mime").trim().takeIf { it.isNotBlank() } ?: "video/mp4"
                url?.let { it to mime }
              }
              .forEach { (url, mime) ->
                candidates +=
                  ResolvedNetworkStream(
                    originalUrl = originalInput,
                    resolvedUrl = url,
                    media3MimeType = null,
                    containerMimeType = mime,
                    requestHeaders = vimeoHeaders,
                    resolvedTitle = title,
                    resolvedAuthor = author,
                    resolvedDurationMs = durationMs,
                    sourceTag = "vimeo_progressive",
                  )
              }
          }

          val hlsObj = filesObj?.optJSONObject("hls")
          val hlsCdns = hlsObj?.optJSONObject("cdns")
          val defaultCdn = hlsObj?.optString("default_cdn").orEmpty()
          val cdnKeys = LinkedHashSet<String>()
          if (defaultCdn.isNotBlank() && hlsCdns?.has(defaultCdn) == true) cdnKeys.add(defaultCdn)
          hlsCdns?.keys()?.forEach { cdnKeys.add(it) }
          for (cdn in cdnKeys) {
            val hlsUrl =
              hlsCdns?.optJSONObject(cdn)?.optString("url")?.trim()
                ?.takeIf { it.startsWith("http") && it !in skipUrls }
                ?: continue
            candidates +=
              ResolvedNetworkStream(
                originalUrl = originalInput,
                resolvedUrl = hlsUrl,
                media3MimeType = MimeTypes.APPLICATION_M3U8,
                containerMimeType = MimeTypes.APPLICATION_M3U8,
                requestHeaders = vimeoHeaders,
                resolvedTitle = title,
                resolvedAuthor = author,
                resolvedDurationMs = durationMs,
                sourceTag = "vimeo_hls",
              )
          }

          if (candidates.isNotEmpty()) {
            val distinct = candidates.distinctBy { it.resolvedUrl }
            return distinct.first().copy(fallbackStreams = distinct.drop(1).take(5))
          }
        }
      }
    }

    return null
  }

  private fun fetchJsonObject(url: String): JSONObject? {
    val req =
      Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", BROWSER_USER_AGENT)
        .header("Accept", "application/json")
        .build()
    return runCatching {
      probeClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val text = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
        JSONObject(text)
      }
    }.getOrNull()
  }
}
