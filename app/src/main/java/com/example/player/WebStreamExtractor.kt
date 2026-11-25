package com.example.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.media3.common.MimeTypes
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Off-screen WebView stream extractor for websites whose video URLs are injected dynamically by
 * JavaScript, protected behind session cookies / Cloudflare checks, or routed through XHR/fetch.
 * Extracted HTTP/HTTPS media URLs + live Cookie/Referer/User-Agent headers are handed back to
 * ExoPlayer for native Software Decoder playback. If the site exclusively renders an MSE blob://
 * stream, signals [ResolvedNetworkStream.requiresWebPlayerFallback] so the in-app Web Player can
 * play it seamlessly instead of failing with HTTP 403 / Unsupported Stream Manifest.
 */
object WebStreamExtractor {

  private val ignoredSubstrings =
    listOf(
      "doubleclick.net",
      "googlesyndication.com",
      "google-analytics.com",
      "googletagmanager.com",
      "facebook.net/tr",
      "scorecardresearch.com",
      ".css",
      ".js",
      ".woff",
      ".woff2",
      ".ttf",
      ".png",
      ".jpg",
      ".jpeg",
      ".gif",
      ".webp",
      ".svg",
      ".ico",
      "favicon",
    )

  private val mediaExtensions =
    listOf(".m3u8", ".mpd", ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".ts", ".flv", ".avi")

  fun cookiesForUrl(url: String): String? {
    if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) return null
    return runCatching {
        CookieManager.getInstance().getCookie(url)?.trim()?.takeIf { it.isNotBlank() }
      }
      .getOrNull()
  }

  @SuppressLint("SetJavaScriptEnabled")
  suspend fun extract(
    context: Context,
    pageUrl: String,
    timeoutMs: Long = 7_000L,
  ): ResolvedNetworkStream? {
    if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) return null

    return withContext(Dispatchers.Main) {
      val resultDeferred = CompletableDeferred<ResolvedNetworkStream?>()
      val finished = AtomicBoolean(false)
      var webView: WebView? = null
      var sawBlobStream = false
      var sawEmbeddedVideoElement = false
      var pageTitle: String? = null
      var bestFallbackIframe: String? = null

      fun completeWith(stream: ResolvedNetworkStream?) {
        if (finished.compareAndSet(false, true) && !resultDeferred.isCompleted) {
          resultDeferred.complete(stream)
        }
      }

      fun buildHeaders(targetUrl: String, extraHeaders: Map<String, String> = emptyMap()): Map<String, String> {
        val pageUri = runCatching { Uri.parse(pageUrl) }.getOrNull()
        val pageOrigin =
          if (pageUri?.scheme != null && pageUri.host != null) {
            "${pageUri.scheme}://${pageUri.host}"
          } else {
            null
          }
        val cookies =
          listOfNotNull(cookiesForUrl(targetUrl), cookiesForUrl(pageUrl))
            .flatMap { it.split(';') }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("; ")
            .takeIf { it.isNotBlank() }

        return buildMap {
          put("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
          put("Referer", extraHeaders["Referer"] ?: extraHeaders["referer"] ?: pageUrl)
          if (pageOrigin != null) {
            put("Origin", extraHeaders["Origin"] ?: extraHeaders["origin"] ?: pageOrigin)
          }
          if (cookies != null) {
            put("Cookie", cookies)
          }
        }
      }

      fun acceptCandidateUrl(
        candidateUrl: String,
        sourceHeaders: Map<String, String> = emptyMap(),
      ) {
        val clean = candidateUrl.trim()
        if (clean.isBlank()) return
        if (clean.startsWith("blob:", ignoreCase = true)) {
          sawBlobStream = true
          return
        }
        if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) {
          return
        }
        if (isIgnoredAssetUrl(clean)) return

        val validated = NetworkStreamUrlValidator.validate(clean) as? StreamUrlValidationResult.Valid
        val mime3 = validated?.protocol?.media3MimeType ?: inferMedia3MimeFromUrl(clean)
        val containerMime = validated?.inferredContainerMime ?: mime3 ?: "video/mp4"
        completeWith(
          ResolvedNetworkStream(
            originalUrl = pageUrl,
            resolvedUrl = clean,
            media3MimeType = mime3,
            containerMimeType = containerMime,
            requestHeaders = buildHeaders(clean, sourceHeaders),
            resolvedTitle = pageTitle,
          )
        )
      }

      val pollerJob =
        launch {
          val probeDelays = listOf(500L, 900L, 1_300L, 1_600L, 1_800L)
          for (waitMs in probeDelays) {
            delay(waitMs)
            if (finished.get()) break
            webView?.evaluateJavascript(DOM_PROBE_JS, null)
          }
          delay(700L)
          if (!finished.get()) {
            if (sawBlobStream || sawEmbeddedVideoElement || bestFallbackIframe != null) {
              completeWith(
                ResolvedNetworkStream(
                  originalUrl = pageUrl,
                  resolvedUrl = pageUrl,
                  media3MimeType = null,
                  containerMimeType = "text/html",
                  resolvedTitle = pageTitle,
                  requiresWebPlayerFallback = true,
                )
              )
            } else {
              completeWith(null)
            }
          }
        }

      try {
        val appContext = context.applicationContext
        val wv =
          WebView(appContext).apply {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.apply {
              javaScriptEnabled = true
              domStorageEnabled = true
              mediaPlaybackRequiresUserGesture = false
              mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
              userAgentString = NetworkStreamResolver.BROWSER_USER_AGENT
            }

            val bridge =
              object {
                @JavascriptInterface
                fun onTitle(title: String?) {
                  val trimmed = title?.trim()?.takeIf { it.isNotBlank() }
                  if (trimmed != null) {
                    pageTitle = trimmed
                  }
                }

                @JavascriptInterface
                fun onVideoFound(src: String?, isBlob: Boolean, hasVideoTag: Boolean) {
                  if (hasVideoTag) {
                    sawEmbeddedVideoElement = true
                  }
                  if (isBlob || src?.startsWith("blob:", ignoreCase = true) == true) {
                    sawBlobStream = true
                  } else if (!src.isNullOrBlank()) {
                    acceptCandidateUrl(src)
                  }
                }

                @JavascriptInterface
                fun onIframeFound(src: String?) {
                  val clean = src?.trim()?.takeIf { it.startsWith("http", ignoreCase = true) } ?: return
                  if (bestFallbackIframe == null && isLikelyVideoEmbedUrl(clean)) {
                    bestFallbackIframe = clean
                  }
                }
              }
            addJavascriptInterface(bridge, "AuraStreamSniffer")

            webViewClient =
              object : WebViewClient() {
                override fun shouldInterceptRequest(
                  view: WebView?,
                  request: WebResourceRequest?,
                ): WebResourceResponse? {
                  val reqUrl = request?.url?.toString() ?: return null
                  val accept =
                    request.requestHeaders?.entries
                      ?.firstOrNull { it.key.equals("Accept", ignoreCase = true) }
                      ?.value
                      .orEmpty()
                  if (isLikelyInterceptedMediaRequest(reqUrl, accept)) {
                    acceptCandidateUrl(reqUrl, request.requestHeaders.orEmpty())
                  }
                  return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                  super.onPageFinished(view, url)
                  view?.evaluateJavascript(DOM_PROBE_JS, null)
                }
              }

            loadUrl(pageUrl)
          }
        webView = wv

        withTimeoutOrNull(timeoutMs) { resultDeferred.await() }
          ?: if (sawBlobStream || sawEmbeddedVideoElement || bestFallbackIframe != null) {
            ResolvedNetworkStream(
              originalUrl = pageUrl,
              resolvedUrl = pageUrl,
              media3MimeType = null,
              containerMimeType = "text/html",
              resolvedTitle = pageTitle,
              requiresWebPlayerFallback = true,
            )
          } else {
            null
          }
      } catch (_: Exception) {
        null
      } finally {
        pollerJob.cancel()
        webView?.let { wv ->
          runCatching {
            wv.removeJavascriptInterface("AuraStreamSniffer")
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.destroy()
          }
        }
      }
    }
  }

  private fun isIgnoredAssetUrl(url: String): Boolean {
    val lower = url.lowercase().substringBefore('?').substringBefore('#')
    return ignoredSubstrings.any { token ->
      if (token.startsWith(".")) lower.endsWith(token) else url.lowercase().contains(token)
    }
  }

  private fun isLikelyInterceptedMediaRequest(url: String, acceptHeader: String): Boolean {
    if (isIgnoredAssetUrl(url)) return false
    val lower = url.lowercase()
    val pathOnly = lower.substringBefore('?').substringBefore('#')
    if (mediaExtensions.any { pathOnly.endsWith(it) }) return true
    if (
      lower.contains(".m3u8?") ||
        lower.contains(".mpd?") ||
        lower.contains(".mp4?") ||
        lower.contains(".webm?") ||
        lower.contains("format=m3u8") ||
        lower.contains("format=mpd") ||
        lower.contains("mime=video") ||
        lower.contains("/videoplayback")
    ) {
      return true
    }
    val acceptLower = acceptHeader.lowercase()
    return acceptLower.contains("video/") ||
      acceptLower.contains("application/vnd.apple.mpegurl") ||
      acceptLower.contains("application/x-mpegurl") ||
      acceptLower.contains("application/dash+xml")
  }

  private fun isLikelyVideoEmbedUrl(url: String): Boolean {
    val lower = url.lowercase()
    return lower.contains("youtube") ||
      lower.contains("youtu.be") ||
      lower.contains("vimeo") ||
      lower.contains("dailymotion") ||
      lower.contains("streamable") ||
      lower.contains("player") ||
      lower.contains("embed") ||
      lower.contains("video")
  }

  private fun inferMedia3MimeFromUrl(url: String): String? {
    val lower = url.lowercase()
    return when {
      lower.contains(".m3u8") || lower.contains("format=m3u8") -> MimeTypes.APPLICATION_M3U8
      lower.contains(".mpd") || lower.contains("format=mpd") -> MimeTypes.APPLICATION_MPD
      else -> null
    }
  }

  private const val DOM_PROBE_JS =
    """
    (function() {
      try {
        if (document.title) {
          AuraStreamSniffer.onTitle(document.title);
        }
        var videos = document.querySelectorAll('video');
        for (var i = 0; i < videos.length; i++) {
          var v = videos[i];
          var src = v.currentSrc || v.src || v.getAttribute('data-src') || '';
          if (src) {
            AuraStreamSniffer.onVideoFound(src, src.indexOf('blob:') === 0, true);
          } else {
            AuraStreamSniffer.onVideoFound('', false, true);
            var sources = v.querySelectorAll('source');
            for (var j = 0; j < sources.length; j++) {
              var s = sources[j].src || sources[j].getAttribute('data-src') || '';
              if (s) AuraStreamSniffer.onVideoFound(s, s.indexOf('blob:') === 0, true);
            }
          }
          try {
            if (v.paused) {
              v.muted = true;
              var p = v.play();
              if (p && p.catch) p.catch(function(){});
            }
          } catch(e2) {}
        }
        var iframes = document.querySelectorAll('iframe');
        for (var k = 0; k < iframes.length; k++) {
          var isrc = iframes[k].src || iframes[k].getAttribute('data-src') || '';
          if (isrc) AuraStreamSniffer.onIframeFound(isrc);
        }
      } catch (err) {}
    })();
    """
}
