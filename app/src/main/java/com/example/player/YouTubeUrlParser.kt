package com.example.player

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class YouTubeVideoRef(
  val videoId: String,
  val startSeconds: Long = 0L,
  val playlistId: String? = null,
  val canonicalWatchUrl: String,
  val embedUrl: String,
  val mobileWatchUrl: String,
)

data class YouTubePlaybackState(
  val videoItem: com.example.domain.model.VideoItem,
  val videoRef: YouTubeVideoRef,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = true,
  val isReady: Boolean = false,
  val resolvedTitle: String? = null,
  val currentPositionMs: Long = 0L,
  val durationMs: Long = 0L,
  val errorCode: Int? = null,
  val errorMessage: String? = null,
  val fallbackToMobileWeb: Boolean = false,
  val reloadToken: Int = 0,
)

data class YouTubeOEmbedMetadata(
  val title: String,
  val authorName: String?,
  val thumbnailUrl: String?,
)

object YouTubeUrlParser {

  private val youtubeHosts =
    setOf(
      "youtube.com",
      "www.youtube.com",
      "m.youtube.com",
      "music.youtube.com",
      "gaming.youtube.com",
      "studio.youtube.com",
      "youtu.be",
      "www.youtu.be",
      "youtube-nocookie.com",
      "www.youtube-nocookie.com",
    )

  private val videoIdRegex = Regex("""^[A-Za-z0-9_-]{6,20}$""")

  private val oEmbedClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(2_500L, TimeUnit.MILLISECONDS)
      .readTimeout(2_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .build()
  }

  fun isYouTubeUrl(rawUrl: String): Boolean = parse(rawUrl) != null

  fun isYouTubeChannelOrPlaylistUrl(rawUrl: String): Boolean {
    if (parse(rawUrl) != null) return false
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val withScheme =
      if (!trimmed.contains("://") &&
        (trimmed.contains("youtube.com", ignoreCase = true) ||
          trimmed.contains("youtube-nocookie.com", ignoreCase = true))
      ) {
        "https://$trimmed"
      } else {
        trimmed
      }
    val uri = runCatching { URI(withScheme) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "http" && scheme != "https") return false
    val host = uri.host?.lowercase() ?: return false
    if (host !in youtubeHosts || host.contains("youtu.be")) return false

    val queryParams = parseQueryParams(uri.rawQuery)
    val pathSegments =
      uri.rawPath
        ?.split('/')
        ?.filter { it.isNotBlank() }
        .orEmpty()
    val first = pathSegments.firstOrNull()?.lowercase() ?: return false
    return when {
      first.startsWith("@") && first.length > 1 -> true
      first in setOf("channel", "c", "user") && pathSegments.size >= 2 -> true
      first == "playlist" && !queryParams["list"].isNullOrBlank() -> true
      first == "feeds" && (!queryParams["channel_id"].isNullOrBlank() || !queryParams["playlist_id"].isNullOrBlank()) -> true
      else -> false
    }
  }

  private val embeddedHttpUrlRegex =
    Regex("""https?://[^\s<>]+""", setOf(RegexOption.IGNORE_CASE))

  fun parse(rawUrl: String): YouTubeVideoRef? {
    val trimmedInput = rawUrl.trim()
    if (trimmedInput.isEmpty()) return null
    val trimmed =
      if (
        !trimmedInput.startsWith("http://", ignoreCase = true) &&
          !trimmedInput.startsWith("https://", ignoreCase = true) &&
          trimmedInput.any { it.isWhitespace() }
      ) {
        embeddedHttpUrlRegex.find(trimmedInput)?.value?.trimEnd('.', ',', ')', ']', '>', ';', '"', '\'')
          ?: trimmedInput
      } else {
        trimmedInput
      }
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null

    val withScheme =
      if (!trimmed.contains("://") &&
        (trimmed.contains("youtube.com", ignoreCase = true) ||
          trimmed.contains("youtu.be", ignoreCase = true) ||
          trimmed.contains("youtube-nocookie.com", ignoreCase = true))
      ) {
        "https://$trimmed"
      } else {
        trimmed
      }

    val safeUriString =
      withScheme
        .replace("|", "%7C")
        .replace("[", "%5B")
        .replace("]", "%5D")
        .replace("{", "%7B")
        .replace("}", "%7D")
    val uri = runCatching { URI(safeUriString) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null

    val host = uri.host?.lowercase() ?: return null
    if (host !in youtubeHosts) return null

    val queryParams = parseQueryParams(uri.rawQuery)
    val pathSegments =
      uri.rawPath
        ?.split('/')
        ?.filter { it.isNotBlank() }
        .orEmpty()

    var videoId: String? = null
    var startSeconds =
      parseTimeSeconds(
        queryParams["t"]
          ?: queryParams["start"]
          ?: queryParams["time_continue"]
          ?: parseFragmentTime(uri.rawFragment)
      )
    val playlistId = queryParams["list"]?.takeIf { it.isNotBlank() }

    if (host == "youtu.be" || host == "www.youtu.be") {
      videoId = pathSegments.firstOrNull()
    } else {
      when (pathSegments.firstOrNull()?.lowercase()) {
        "watch" -> videoId = queryParams["v"] ?: queryParams["vi"] ?: pathSegments.getOrNull(1)
        "video",
        "shorts",
        "live",
        "embed",
        "v",
        "e" -> videoId = pathSegments.getOrNull(1)
        "attribution_link" -> {
          val nested = queryParams["u"]
          if (!nested.isNullOrBlank()) {
            val decoded = runCatching { URLDecoder.decode(nested, "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) {
              val nestedRef = parse("https://www.youtube.com$decoded")
              if (nestedRef != null) return nestedRef
            }
          }
        }
        else -> {
          videoId = queryParams["v"] ?: queryParams["vi"]
        }
      }
    }

    val cleanId = videoId?.trim()?.takeIf { videoIdRegex.matches(it) } ?: return null
    if (startSeconds < 0L) startSeconds = 0L

    val startParam = if (startSeconds > 0L) "&start=$startSeconds" else ""
    val listParam =
      playlistId?.let { "&list=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
    val canonicalWatchUrl =
      buildString {
        append("https://www.youtube.com/watch?v=").append(cleanId)
        if (playlistId != null) append("&list=").append(URLEncoder.encode(playlistId, "UTF-8"))
        if (startSeconds > 0L) append("&t=").append(startSeconds).append("s")
      }
    val embedUrl =
      "https://www.youtube.com/embed/$cleanId?enablejsapi=1&playsinline=1&autoplay=1&rel=0&fs=1&controls=1&iv_load_policy=3$startParam$listParam&origin=https%3A%2F%2Fwww.youtube.com"
    val mobileWatchUrl =
      buildString {
        append("https://m.youtube.com/watch?v=").append(cleanId)
        if (startSeconds > 0L) append("&t=").append(startSeconds).append("s")
      }

    return YouTubeVideoRef(
      videoId = cleanId,
      startSeconds = startSeconds,
      playlistId = playlistId,
      canonicalWatchUrl = canonicalWatchUrl,
      embedUrl = embedUrl,
      mobileWatchUrl = mobileWatchUrl,
    )
  }

  fun withStartSeconds(ref: YouTubeVideoRef, startSeconds: Long): YouTubeVideoRef {
    val cleanStart = startSeconds.coerceAtLeast(0L)
    if (cleanStart == ref.startSeconds) return ref
    val startParam = if (cleanStart > 0L) "&start=$cleanStart" else ""
    val listParam =
      ref.playlistId?.let { "&list=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
    val canonicalWatchUrl =
      buildString {
        append("https://www.youtube.com/watch?v=").append(ref.videoId)
        if (ref.playlistId != null) append("&list=").append(URLEncoder.encode(ref.playlistId, "UTF-8"))
        if (cleanStart > 0L) append("&t=").append(cleanStart).append("s")
      }
    val embedUrl =
      "https://www.youtube.com/embed/${ref.videoId}?enablejsapi=1&playsinline=1&autoplay=1&rel=0&fs=1&controls=1&iv_load_policy=3$startParam$listParam&origin=https%3A%2F%2Fwww.youtube.com"
    val mobileWatchUrl =
      buildString {
        append("https://m.youtube.com/watch?v=").append(ref.videoId)
        if (cleanStart > 0L) append("&t=").append(cleanStart).append("s")
      }
    return ref.copy(
      startSeconds = cleanStart,
      canonicalWatchUrl = canonicalWatchUrl,
      embedUrl = embedUrl,
      mobileWatchUrl = mobileWatchUrl,
    )
  }

  fun buildIFramePlayerHtml(ref: YouTubeVideoRef): String {
    val startAttr = if (ref.startSeconds > 0L) ref.startSeconds else 0L
    return """
      <!DOCTYPE html>
      <html>
      <head>
        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
        <style>
          html, body {
            margin: 0;
            padding: 0;
            width: 100%;
            height: 100%;
            background-color: #000000;
            overflow: hidden;
          }
          #player-frame {
            position: absolute;
            top: 0;
            left: 0;
            width: 100%;
            height: 100%;
            border: 0;
          }
        </style>
      </head>
      <body>
        <iframe
          id="player-frame"
          type="text/html"
          src="${ref.embedUrl}"
          frameborder="0"
          allow="autoplay; encrypted-media; picture-in-picture; fullscreen"
          allowfullscreen
          referrerpolicy="strict-origin-when-cross-origin">
        </iframe>
        <script src="https://www.youtube.com/iframe_api"></script>
        <script>
          var ytPlayer = null;
          var pollTimer = null;
          var initialSeekDone = false;

          function notifyState(stateCode) {
            if (window.AuraYouTubeBridge) {
              window.AuraYouTubeBridge.onPlayerState(stateCode);
            }
          }

          function pushProgress() {
            if (!ytPlayer || !window.AuraYouTubeBridge) return;
            try {
              var pos = typeof ytPlayer.getCurrentTime === 'function' ? ytPlayer.getCurrentTime() : 0;
              var dur = typeof ytPlayer.getDuration === 'function' ? ytPlayer.getDuration() : 0;
              var data = typeof ytPlayer.getVideoData === 'function' ? ytPlayer.getVideoData() : null;
              var title = (data && data.title) ? data.title : '';
              window.AuraYouTubeBridge.onProgress(Math.round((pos || 0) * 1000), Math.round((dur || 0) * 1000), title);
            } catch (e) {}
          }

          function onYouTubeIframeAPIReady() {
            try {
              ytPlayer = new YT.Player('player-frame', {
                events: {
                  'onReady': function(event) {
                    if (window.AuraYouTubeBridge) {
                      window.AuraYouTubeBridge.onReady();
                    }
                    try {
                      if ($startAttr > 0 && !initialSeekDone) {
                        initialSeekDone = true;
                        event.target.seekTo($startAttr, true);
                      }
                      event.target.playVideo();
                    } catch (e) {}
                    pushProgress();
                    if (!pollTimer) {
                      pollTimer = setInterval(pushProgress, 1000);
                    }
                  },
                  'onStateChange': function(event) {
                    notifyState(event.data);
                    pushProgress();
                  },
                  'onError': function(event) {
                    if (window.AuraYouTubeBridge) {
                      window.AuraYouTubeBridge.onError(event.data);
                    }
                  }
                }
              });
            } catch (e) {
              if (window.AuraYouTubeBridge) {
                window.AuraYouTubeBridge.onError(-1);
              }
            }
          }
        </script>
      </body>
      </html>
    """.trimIndent()
  }

  suspend fun fetchOEmbedMetadata(ref: YouTubeVideoRef): YouTubeOEmbedMetadata? =
    withContext(Dispatchers.IO) {
      runCatching {
        val target = URLEncoder.encode("https://www.youtube.com/watch?v=${ref.videoId}", "UTF-8")
        val request =
          Request.Builder()
            .url("https://www.youtube.com/oembed?url=$target&format=json")
            .get()
            .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
            .build()
        oEmbedClient.newCall(request).execute().use { response ->
          if (!response.isSuccessful) return@runCatching null
          val body = response.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
          val json = JSONObject(body)
          val title = json.optString("title").trim().takeIf { it.isNotBlank() } ?: return@runCatching null
          val author = json.optString("author_name").trim().takeIf { it.isNotBlank() }
          val thumb = json.optString("thumbnail_url").trim().takeIf { it.isNotBlank() }
          YouTubeOEmbedMetadata(title = title, authorName = author, thumbnailUrl = thumb)
        }
      }.getOrNull()
    }

  private fun parseQueryParams(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    val map = LinkedHashMap<String, String>()
    rawQuery.split('&').forEach { pair ->
      val idx = pair.indexOf('=')
      if (idx > 0) {
        val key = pair.substring(0, idx).lowercase()
        val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
        map[key] = value
      }
    }
    return map
  }

  private fun parseFragmentTime(rawFragment: String?): String? {
    if (rawFragment.isNullOrBlank()) return null
    val match = Regex("""t=([^&]+)""", RegexOption.IGNORE_CASE).find(rawFragment)
    return match?.groupValues?.getOrNull(1)
  }

  internal fun parseTimeSeconds(raw: String?): Long {
    val value = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return 0L
    value.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
    val cleanDigitsOnly = value.removeSuffix("s").toLongOrNull()
    if (cleanDigitsOnly != null && !value.contains('h') && !value.contains('m')) {
      return cleanDigitsOnly.coerceAtLeast(0L)
    }
    var total = 0L
    val h = Regex("""(\d+)h""").find(value)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
    val m = Regex("""(\d+)m""").find(value)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
    val s = Regex("""(\d+)s""").find(value)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
    total = h * 3600L + m * 60L + s
    return total.coerceAtLeast(0L)
  }
}
