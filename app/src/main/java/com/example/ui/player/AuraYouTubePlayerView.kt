package com.example.ui.player

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.player.NetworkStreamResolver
import com.example.player.YouTubeUrlParser
import com.example.player.YouTubeVideoRef

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AuraYouTubePlayerView(
  videoRef: YouTubeVideoRef,
  fallbackToMobileWeb: Boolean,
  reloadToken: Int,
  isInPipMode: Boolean = false,
  modifier: Modifier = Modifier,
  onReady: () -> Unit = {},
  onStateChanged: (isPlaying: Boolean, isBuffering: Boolean) -> Unit = { _, _ -> },
  onProgress: (positionMs: Long, durationMs: Long, title: String?) -> Unit = { _, _, _ -> },
  onEmbedError: (errorCode: Int) -> Unit = {},
  onWebError: (message: String) -> Unit = {},
) {
  val latestOnReady by rememberUpdatedState(onReady)
  val latestOnStateChanged by rememberUpdatedState(onStateChanged)
  val latestOnProgress by rememberUpdatedState(onProgress)
  val latestOnEmbedError by rememberUpdatedState(onEmbedError)
  val latestOnWebError by rememberUpdatedState(onWebError)
  val latestIsInPipMode by rememberUpdatedState(isInPipMode)

  var activeWebView by remember(videoRef.videoId, fallbackToMobileWeb, reloadToken) {
    mutableStateOf<WebView?>(null)
  }

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    activeWebView?.onResume()
  }
  LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
    if (!latestIsInPipMode) {
      activeWebView?.evaluateJavascript(
        "try{if(ytPlayer&&ytPlayer.pauseVideo)ytPlayer.pauseVideo();}catch(e){}",
        null,
      )
      activeWebView?.onPause()
    }
  }

  key(videoRef.videoId, fallbackToMobileWeb, reloadToken) {
    AndroidView(
      modifier = modifier.testTag("youtube_web_player_view"),
      factory = { ctx ->
        val mainHandler = Handler(Looper.getMainLooper())
        val container =
          FrameLayout(ctx).apply {
            layoutParams =
              ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
              )
            setBackgroundColor(AndroidColor.BLACK)
          }

        val fullscreenHolder =
          FrameLayout(ctx).apply {
            layoutParams =
              FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
              )
            visibility = View.GONE
            setBackgroundColor(AndroidColor.BLACK)
          }

        var customFullscreenView: View? = null
        var customViewCallback: WebChromeClient.CustomViewCallback? = null

        val webView =
          WebView(ctx).apply {
            layoutParams =
              FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
              )
            setBackgroundColor(AndroidColor.BLACK)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            settings.apply {
              javaScriptEnabled = true
              domStorageEnabled = true
              mediaPlaybackRequiresUserGesture = false
              useWideViewPort = true
              loadWithOverviewMode = true
              mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
              userAgentString = NetworkStreamResolver.BROWSER_USER_AGENT
              setSupportZoom(false)
              builtInZoomControls = false
              displayZoomControls = false
            }

            webChromeClient =
              object : WebChromeClient() {
                override fun getDefaultVideoPoster(): Bitmap {
                  return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                  if (view == null) {
                    callback?.onCustomViewHidden()
                    return
                  }
                  if (customFullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                  }
                  customFullscreenView = view
                  customViewCallback = callback
                  fullscreenHolder.removeAllViews()
                  fullscreenHolder.addView(
                    view,
                    FrameLayout.LayoutParams(
                      ViewGroup.LayoutParams.MATCH_PARENT,
                      ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                  )
                  fullscreenHolder.visibility = View.VISIBLE
                  this@apply.visibility = View.GONE
                }

                override fun onHideCustomView() {
                  customFullscreenView?.let { fullscreenHolder.removeView(it) }
                  customFullscreenView = null
                  fullscreenHolder.visibility = View.GONE
                  this@apply.visibility = View.VISIBLE
                  customViewCallback?.onCustomViewHidden()
                  customViewCallback = null
                }
              }

            webViewClient =
              object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                  view: WebView?,
                  request: WebResourceRequest?,
                ): Boolean {
                  val targetUri = request?.url ?: return false
                  val scheme = targetUri.scheme?.lowercase()
                  if (scheme != "http" && scheme != "https") return true
                  val host = targetUri.host?.lowercase().orEmpty()
                  val isAllowedYouTubeDomain =
                    host.endsWith("youtube.com") ||
                      host.endsWith("youtu.be") ||
                      host.endsWith("youtube-nocookie.com") ||
                      host.endsWith("googlevideo.com") ||
                      host.endsWith("ytimg.com") ||
                      host.endsWith("google.com")
                  if (isAllowedYouTubeDomain && (fallbackToMobileWeb || request.isForMainFrame == false)) {
                    return false
                  }
                  if (isAllowedYouTubeDomain && targetUri.path.orEmpty().startsWith("/embed/")) {
                    return false
                  }
                  runCatching {
                    val intent =
                      Intent(Intent.ACTION_VIEW, targetUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(intent)
                  }
                  return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                  super.onPageFinished(view, url)
                  if (fallbackToMobileWeb) {
                    mainHandler.post {
                      latestOnReady()
                      latestOnStateChanged(true, false)
                    }
                  }
                }

                override fun onReceivedError(
                  view: WebView?,
                  request: WebResourceRequest?,
                  error: WebResourceError?,
                ) {
                  super.onReceivedError(view, request, error)
                  if (request?.isForMainFrame == true) {
                    val msg =
                      error?.description?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Unable to load YouTube video. Check your internet connection."
                    mainHandler.post { latestOnWebError(msg) }
                  }
                }
              }

            val bridge =
              object {
                @JavascriptInterface
                fun onReady() {
                  mainHandler.post { latestOnReady() }
                }

                @JavascriptInterface
                fun onPlayerState(stateCode: Int) {
                  mainHandler.post {
                    when (stateCode) {
                      1 -> latestOnStateChanged(true, false) // PLAYING
                      2 -> latestOnStateChanged(false, false) // PAUSED
                      3 -> latestOnStateChanged(false, true) // BUFFERING
                      0 -> latestOnStateChanged(false, false) // ENDED
                    }
                  }
                }

                @JavascriptInterface
                fun onProgress(positionMs: Long, durationMs: Long, title: String?) {
                  mainHandler.post {
                    latestOnProgress(
                      positionMs.coerceAtLeast(0L),
                      durationMs.coerceAtLeast(0L),
                      title?.trim()?.takeIf { it.isNotBlank() },
                    )
                  }
                }

                @JavascriptInterface
                fun onError(errorCode: Int) {
                  mainHandler.post { latestOnEmbedError(errorCode) }
                }
              }
            addJavascriptInterface(bridge, "AuraYouTubeBridge")

            if (fallbackToMobileWeb) {
              loadUrl(videoRef.mobileWatchUrl)
            } else {
              loadDataWithBaseURL(
                "https://www.youtube.com",
                YouTubeUrlParser.buildIFramePlayerHtml(videoRef),
                "text/html",
                "UTF-8",
                null,
              )
            }
          }

        activeWebView = webView
        container.addView(webView)
        container.addView(fullscreenHolder)
        container.setTag(webView)
        container
      },
      onRelease = { container ->
        val webView = container.tag as? WebView
        if (webView != null) {
          runCatching {
            webView.removeJavascriptInterface("AuraYouTubeBridge")
            webView.stopLoading()
            webView.onPause()
            webView.loadUrl("about:blank")
            webView.destroy()
          }
          if (activeWebView === webView) {
            activeWebView = null
          }
        }
        container.removeAllViews()
      },
    )
  }
}

fun openExternalYouTubeUrl(context: android.content.Context, url: String) {
  runCatching {
    val intent =
      Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }
}
