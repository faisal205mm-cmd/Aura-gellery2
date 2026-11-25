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
import android.webkit.PermissionRequest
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
import com.example.domain.model.VideoItem
import com.example.player.NetworkStreamResolver

data class WebVideoPlaybackState(
  val videoItem: VideoItem,
  val pageUrl: String,
  val isBuffering: Boolean = true,
  val isReady: Boolean = false,
  val resolvedTitle: String? = null,
  val errorMessage: String? = null,
  val reloadToken: Int = 0,
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AuraWebVideoPlayerView(
  pageUrl: String,
  reloadToken: Int,
  isInPipMode: Boolean = false,
  modifier: Modifier = Modifier,
  onReady: (title: String?) -> Unit = {},
  onWebError: (message: String) -> Unit = {},
) {
  val latestOnReady by rememberUpdatedState(onReady)
  val latestOnWebError by rememberUpdatedState(onWebError)
  val latestIsInPipMode by rememberUpdatedState(isInPipMode)

  var activeWebView by remember(pageUrl, reloadToken) { mutableStateOf<WebView?>(null) }

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    activeWebView?.onResume()
  }
  LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
    if (!latestIsInPipMode) {
      activeWebView?.evaluateJavascript(
        "try{document.querySelectorAll('video').forEach(function(v){v.pause();});}catch(e){}",
        null,
      )
      activeWebView?.onPause()
    }
  }

  key(pageUrl, reloadToken) {
    AndroidView(
      modifier = modifier.testTag("generic_web_player_view"),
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
              setSupportMultipleWindows(false)
              setSupportZoom(true)
              builtInZoomControls = true
              displayZoomControls = false
            }

            webChromeClient =
              object : WebChromeClient() {
                override fun getDefaultVideoPoster(): Bitmap {
                  return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                  if (request == null) return
                  val protectedMedia =
                    request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                  if (protectedMedia.isNotEmpty()) {
                    request.grant(protectedMedia.toTypedArray())
                  } else {
                    request.deny()
                  }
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
                  // Block app-store/intent hijacks while keeping http/https links inside player
                  return scheme != "http" && scheme != "https"
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                  super.onPageFinished(view, url)
                  val title = view?.title?.trim()?.takeIf { it.isNotBlank() && it != "about:blank" }
                  mainHandler.post { latestOnReady(title) }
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
                        ?: "Unable to load webpage video."
                    mainHandler.post { latestOnWebError(msg) }
                  }
                }
              }

            loadUrl(pageUrl)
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

fun openExternalBrowserUrl(context: android.content.Context, url: String) {
  runCatching {
    val intent =
      Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }
}
