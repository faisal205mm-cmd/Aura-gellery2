package com.example.player

import androidx.media3.common.MimeTypes
import java.net.URI

enum class StreamProtocol(
  val badge: String,
  val media3MimeType: String?,
  val supportsAdaptiveBitrate: Boolean,
) {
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

  fun validate(rawUrl: String): StreamUrlValidationResult {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) {
      return StreamUrlValidationResult.Invalid("Enter an HTTP, HTTPS, HLS (.m3u8), or DASH (.mpd) stream URL.")
    }
    if (trimmed.any { it.isWhitespace() }) {
      return StreamUrlValidationResult.Invalid("Stream URL cannot contain spaces.")
    }

    val uri =
      try {
        URI(trimmed)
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

    // Reject obviously non-media document/image URLs
    val rejectedExtensions = listOf(".html", ".htm", ".php", ".pdf", ".jpg", ".jpeg", ".png", ".gif", ".txt", ".zip")
    if (rejectedExtensions.any { pathLower.endsWith(it) }) {
      return StreamUrlValidationResult.Invalid(
        "This URL points to a webpage or document rather than a direct media stream or playlist (.m3u8 / .mpd / .mp4)."
      )
    }

    val protocol =
      when {
        pathLower.endsWith(".m3u8") || fullLower.contains(".m3u8?") || fullLower.contains(".m3u8#") ->
          StreamProtocol.HLS
        pathLower.endsWith(".mpd") || fullLower.contains(".mpd?") || fullLower.contains(".mpd#") ->
          StreamProtocol.DASH
        scheme == "http" -> StreamProtocol.HTTP_PROGRESSIVE
        else -> StreamProtocol.HTTPS_PROGRESSIVE
      }

    val containerMime =
      when {
        protocol == StreamProtocol.HLS -> MimeTypes.APPLICATION_M3U8
        protocol == StreamProtocol.DASH -> MimeTypes.APPLICATION_MPD
        pathLower.endsWith(".mkv") -> "video/x-matroska"
        pathLower.endsWith(".webm") -> "video/webm"
        pathLower.endsWith(".mov") -> "video/quicktime"
        pathLower.endsWith(".ts") -> "video/mp2t"
        else -> "video/mp4"
      }

    val rawSegment = uri.path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
    val suggestedTitle =
      when {
        rawSegment != null && !rawSegment.equals("master", true) && !rawSegment.equals("playlist", true) && !rawSegment.equals("manifest", true) ->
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

  fun detectProtocolBadge(url: String, mimeType: String? = null): String {
    val lower = url.lowercase()
    return when {
      mimeType == MimeTypes.APPLICATION_M3U8 || mimeType == "application/x-mpegURL" || lower.contains(".m3u8") -> "HLS"
      mimeType == MimeTypes.APPLICATION_MPD || mimeType == "application/dash+xml" || lower.contains(".mpd") -> "DASH"
      lower.startsWith("http://") -> "HTTP"
      lower.startsWith("https://") -> "HTTPS"
      else -> "STREAM"
    }
  }
}
