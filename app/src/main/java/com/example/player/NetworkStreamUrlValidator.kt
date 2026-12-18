package com.example.player

import androidx.media3.common.MimeTypes
import java.net.URI

enum class StreamProtocol(
  val badge: String,
  val media3MimeType: String?,
  val supportsAdaptiveBitrate: Boolean,
) {
  YOUTUBE("YouTube", null, supportsAdaptiveBitrate = true),
  FACEBOOK("Facebook", null, supportsAdaptiveBitrate = false),
  HLS("HLS", MimeTypes.APPLICATION_M3U8, supportsAdaptiveBitrate = true),
  DASH("DASH", MimeTypes.APPLICATION_MPD, supportsAdaptiveBitrate = true),
  HTTPS_PROGRESSIVE("HTTPS", null, supportsAdaptiveBitrate = false),
  HTTP_PROGRESSIVE("HTTP", null, supportsAdaptiveBitrate = false),
}

sealed interface StreamUrlValidationResult {
  data class Valid(
    val normalizedUrl: String,
    val host: String,
    val protocol: StreamProtocol,
    val isCleartextHttp: Boolean,
    val suggestedTitle: String,
    val inferredContainerMime: String,
  ) : StreamUrlValidationResult

  data class Invalid(val reason: String) : StreamUrlValidationResult
}

object NetworkStreamUrlValidator {

  private val unsupportedSchemes = setOf("rtmp", "rtmps", "ftp", "ftps", "mms", "magnet", "javascript", "file", "content")

  private val ipHostRegex = Regex("""^\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?:/.*)?$""")

  private val embeddedHttpUrlRegex =
    Regex("""https?://[^\s<>]+""", setOf(RegexOption.IGNORE_CASE))

  fun validate(rawUrl: String): StreamUrlValidationResult {
    val trimmedInput = rawUrl.trim()
    if (trimmedInput.isEmpty()) {
      return StreamUrlValidationResult.Invalid("Enter an HTTP, HTTPS, HLS (.m3u8), or DASH (.mpd) stream URL.")
    }
    val candidateInput =
      if (
        !trimmedInput.startsWith("http://", ignoreCase = true) &&
          !trimmedInput.startsWith("https://", ignoreCase = true) &&
          trimmedInput.any { it.isWhitespace() }
      ) {
        val extracted =
          embeddedHttpUrlRegex.find(trimmedInput)?.value?.trimEnd('.', ',', ')', ']', '>', ';', '"', '\'')
        if (extracted != null && !extracted.any { it.isWhitespace() }) extracted else trimmedInput
      } else {
        trimmedInput
      }
    if (candidateInput.any { it.isWhitespace() }) {
      return StreamUrlValidationResult.Invalid("Stream URL cannot contain spaces.")
    }

    val trimmed =
      if (!candidateInput.contains("://") && looksLikeHostOrIpUrl(candidateInput)) {
        val defaultScheme =
          if (
            candidateInput.startsWith("localhost", ignoreCase = true) ||
              ipHostRegex.matches(candidateInput)
          ) {
            "http://"
          } else {
            "https://"
          }
        "$defaultScheme$candidateInput"
      } else {
        candidateInput
      }

    val uriInput =
      trimmed
        .replace("|", "%7C")
        .replace("[", "%5B")
        .replace("]", "%5D")
        .replace("{", "%7B")
        .replace("}", "%7D")
    val uri =
      try {
        URI(uriInput)
      } catch (_: Exception) {
        return StreamUrlValidationResult.Invalid("Invalid URL syntax. Example: https://example.com/stream.m3u8")
      }

    val scheme = uri.scheme?.lowercase()
    if (scheme.isNullOrBlank()) {
      return StreamUrlValidationResult.Invalid("Include http:// or https:// at the start of the URL.")
    }
    if (scheme in unsupportedSchemes || (scheme != "http" && scheme != "https")) {
      return StreamUrlValidationResult.Invalid(
        "Unsupported protocol \"$scheme://\". Aura Gellery supports http:// and https:// (Progressive, HLS, DASH) streams."
      )
    }

    val host = uri.host?.takeIf { it.isNotBlank() }
      ?: uri.authority?.substringBefore(':')?.takeIf { it.isNotBlank() }
      ?: return StreamUrlValidationResult.Invalid("Stream URL is missing a valid server host.")

    if (uri.port > 65535) {
      return StreamUrlValidationResult.Invalid("Invalid port number in stream URL.")
    }

    val pathLower = uri.path.orEmpty().lowercase()
    val fullLower = trimmed.lowercase()

    // Reject obviously non-media static document/image/asset URLs (note: .html/.htm/.php/.asp may host HTML5 video players)
    val rejectedExtensions =
      listOf(".pdf", ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico", ".txt", ".zip", ".css", ".js")
    if (rejectedExtensions.any { pathLower.endsWith(it) }) {
      return StreamUrlValidationResult.Invalid(
        "This URL points to a static document, image, or asset rather than a playable video stream or webpage."
      )
    }

    val ytRef = YouTubeUrlParser.parse(trimmed)
    val fbRef = if (ytRef == null) FacebookStreamResolver.parseVideoRef(trimmed) else null
    val isFacebook = ytRef == null && FacebookStreamResolver.isFacebookUrl(trimmed)

    val protocol =
      when {
        ytRef != null -> StreamProtocol.YOUTUBE
        isFacebook -> StreamProtocol.FACEBOOK
        pathLower.endsWith(".m3u8") ||
          fullLower.contains(".m3u8?") ||
          fullLower.contains(".m3u8#") ||
          fullLower.contains(".m3u8&") ||
          fullLower.contains("format=m3u8") ||
          fullLower.contains("type=m3u8") ->
          StreamProtocol.HLS
        pathLower.endsWith(".mpd") ||
          fullLower.contains(".mpd?") ||
          fullLower.contains(".mpd#") ||
          fullLower.contains(".mpd&") ||
          fullLower.contains("format=mpd") ||
          fullLower.contains("type=mpd") ->
          StreamProtocol.DASH
        scheme == "http" -> StreamProtocol.HTTP_PROGRESSIVE
        else -> StreamProtocol.HTTPS_PROGRESSIVE
      }

    val containerMime =
      when {
        protocol == StreamProtocol.YOUTUBE -> "video/youtube"
        protocol == StreamProtocol.FACEBOOK -> "video/mp4"
        protocol == StreamProtocol.HLS -> MimeTypes.APPLICATION_M3U8
        protocol == StreamProtocol.DASH -> MimeTypes.APPLICATION_MPD
        pathLower.endsWith(".mkv") -> "video/x-matroska"
        pathLower.endsWith(".webm") -> "video/webm"
        pathLower.endsWith(".mov") -> "video/quicktime"
        pathLower.endsWith(".ts") || pathLower.endsWith(".mts") || pathLower.endsWith(".m2ts") ->
          "video/mp2t"
        pathLower.endsWith(".avi") -> "video/x-msvideo"
        pathLower.endsWith(".flv") -> "video/x-flv"
        pathLower.endsWith(".wmv") -> "video/x-ms-wmv"
        pathLower.endsWith(".3gp") -> "video/3gpp"
        pathLower.endsWith(".mpg") || pathLower.endsWith(".mpeg") -> "video/mpeg"
        pathLower.endsWith(".ogv") || pathLower.endsWith(".ogg") -> "video/ogg"
        else -> "video/mp4"
      }

    val rawSegment = uri.path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
    val suggestedTitle =
      when {
        ytRef != null -> "YouTube (${ytRef.videoId})"
        fbRef != null ->
          when (fbRef.kind) {
            FacebookVideoKind.REEL -> "Facebook Reel (${fbRef.videoId})"
            else -> "Facebook Video (${fbRef.videoId})"
          }
        isFacebook -> "Facebook Video"
        rawSegment != null &&
          !rawSegment.equals("master", true) &&
          !rawSegment.equals("playlist", true) &&
          !rawSegment.equals("manifest", true) &&
          !rawSegment.equals("stream", true) ->
          rawSegment
        rawSegment != null -> "$host ($rawSegment)"
        else -> host
      }

    return StreamUrlValidationResult.Valid(
      normalizedUrl = trimmed,
      host = host,
      protocol = protocol,
      isCleartextHttp = scheme == "http",
      suggestedTitle = suggestedTitle,
      inferredContainerMime = containerMime,
    )
  }

  private fun looksLikeHostOrIpUrl(input: String): Boolean {
    val hostPart = input.substringBefore('/')
    return hostPart.contains('.') || hostPart.startsWith("localhost", ignoreCase = true)
  }

  fun detectProtocolBadge(url: String, mimeType: String? = null): String {
    val lower = url.lowercase()
    return when {
      mimeType == "video/youtube" || YouTubeUrlParser.isYouTubeUrl(url) -> "YouTube"
      FacebookStreamResolver.isFacebookUrl(url) -> "Facebook"
      mimeType == MimeTypes.APPLICATION_M3U8 ||
        mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
        lower.contains(".m3u8") -> "HLS"
      mimeType == MimeTypes.APPLICATION_MPD ||
        mimeType.equals("application/dash+xml", ignoreCase = true) ||
        lower.contains(".mpd") -> "DASH"
      lower.startsWith("http://") -> "HTTP"
      lower.startsWith("https://") -> "HTTPS"
      else -> "STREAM"
    }
  }
}
