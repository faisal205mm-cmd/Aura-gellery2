package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.example.utils.AppError

data class PlaybackErrorDiagnostics(
  val appError: AppError.Playback,
  val title: String,
  val canRetryWithSoftwareDecoder: Boolean,
  val isUnsupportedCodec: Boolean,
)

object PlaybackErrorClassifier {

  @OptIn(UnstableApi::class)
  fun classify(
    error: PlaybackException,
    videoMimeType: String?,
    usingSoftwareFallback: Boolean,
    softwareDecoderAvailable: Boolean,
    videoCodecs: String? = null,
    containerMimeType: String? = null,
    isYouTubeStream: Boolean = false,
    strictSoftwareMode: Boolean = false,
  ): PlaybackErrorDiagnostics {
    val codecLabel = formatCodecLabel(videoMimeType, videoCodecs)
    val containerLabel =
      AviContainerInspector.formatContainerLabel(
        containerMimeType =
          containerMimeType
            ?: videoMimeType?.takeIf { AviContainerInspector.isContainerMimeType(it) },
      )

    return when (error.errorCode) {
      PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
      PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
      PlaybackException.ERROR_CODE_DECODING_FAILED -> {
        if (!usingSoftwareFallback && softwareDecoderAvailable && !strictSoftwareMode) {
          val msg =
            "Hardware decoder failed for $codecLabel on this device. Retry playback using the software decoder."
          PlaybackErrorDiagnostics(
            appError = AppError.Playback(msg, error.errorCode, error, isRetryable = true),
            title = "Hardware Decoder Error",
            canRetryWithSoftwareDecoder = true,
            isUnsupportedCodec = false,
          )
        } else {
          val containerSuffix = containerLabel?.let { " inside $it" }.orEmpty()
          val msg =
            if (strictSoftwareMode) {
              "Software decoder could not initialize or decode $codecLabel$containerSuffix in strict SW mode."
            } else {
              "No compatible hardware or software decoder is available on this device for $codecLabel$containerSuffix."
            }
          PlaybackErrorDiagnostics(
            appError = AppError.Playback(msg, error.errorCode, error, isRetryable = false),
            title = if (strictSoftwareMode) "Software Decoder Error" else "Unsupported Video Codec",
            canRetryWithSoftwareDecoder = false,
            isUnsupportedCodec = true,
          )
        }
      }

      PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
      PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> {
        val isFormatUnsupportedOnly =
          error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        if (
          isFormatUnsupportedOnly &&
            !usingSoftwareFallback &&
            softwareDecoderAvailable &&
            !strictSoftwareMode
        ) {
          val msg =
            "Hardware decoder could not decode $codecLabel. Retry playback using the device software decoder."
          PlaybackErrorDiagnostics(
            appError = AppError.Playback(msg, error.errorCode, error, isRetryable = true),
            title = "Software Decoder Required",
            canRetryWithSoftwareDecoder = true,
            isUnsupportedCodec = false,
          )
        } else {
          val containerSuffix = containerLabel?.let { " in $it" }.orEmpty()
          val msg =
            if (strictSoftwareMode) {
              "$codecLabel$containerSuffix is not supported by the active software decoder."
            } else {
              "$codecLabel$containerSuffix is not supported by this device's media decoders or exceeds hardware capabilities."
            }
          PlaybackErrorDiagnostics(
            appError = AppError.Playback(msg, error.errorCode, error, isRetryable = false),
            title = if (strictSoftwareMode) "Unsupported Format for Software Decoder" else "Unsupported Codec or Profile",
            canRetryWithSoftwareDecoder = false,
            isUnsupportedCodec = true,
          )
        }
      }

      PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
      PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> {
        val containerName = containerLabel ?: "media"
        val msg =
          "Unable to parse this $containerName container. The file header or index may be corrupted or use an unsupported stream layout."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback(msg, error.errorCode, error, isRetryable = false),
          title = "Unsupported or Corrupted Container",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
      PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> {
        val msg =
          "Unable to parse this stream manifest ($codecLabel). Verify the URL is a direct media stream or valid HLS/DASH manifest."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback(msg, error.errorCode, error, isRetryable = false),
          title = "Unsupported Stream Manifest",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
      PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
      PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
      PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
      PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
      PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED,
      PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED -> {
        val msg =
          "This stream is protected by DRM or access controls that Aura Gellery cannot bypass."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback(msg, error.errorCode, error, isRetryable = false),
          title = "DRM / Access Restricted",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
      PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
      PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> {
        val msg =
          "This video source could not be read. The file or stream endpoint may be unavailable or require re-granting access."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback(msg, error.errorCode, error, isRetryable = true),
          title = "Media Unavailable",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
        val invalidResponse = findCause<HttpDataSource.InvalidResponseCodeException>(error)
        val statusCode = invalidResponse?.responseCode
        val isYouTubeAccessDenied = isYouTubeStream && statusCode in listOf(401, 403, 410)
        val msg =
          when {
            isYouTubeAccessDenied ->
              "YouTube stream link expired or was rejected (HTTP $statusCode). Tap Retry Playback to fetch a fresh stream source."
            statusCode == 401 || statusCode == 403 ->
              "Server denied access to this stream (HTTP $statusCode)."
            statusCode == 404 -> "Stream not found on server (HTTP 404). Check that the URL is active."
            statusCode == 410 -> "This stream link has expired (HTTP 410)."
            statusCode in 500..599 -> "The streaming server encountered an error (HTTP $statusCode). Retry shortly."
            statusCode == null -> "The remote server rejected the stream request."
            else -> "Server returned HTTP $statusCode while loading this stream."
          }
        PlaybackErrorDiagnostics(
          appError =
            AppError.Playback(
              msg,
              error.errorCode,
              error,
              isRetryable = isYouTubeAccessDenied || statusCode !in listOf(401, 403, 404, 410),
            ),
          title = if (statusCode != null) "HTTP $statusCode Error" else "Stream Request Failed",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> {
        PlaybackErrorDiagnostics(
          appError =
            AppError.Playback(
              "Cleartext HTTP playback is restricted for this host. Use https:// if supported.",
              error.errorCode,
              error,
              isRetryable = false,
            ),
          title = "HTTPS Required",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> {
        PlaybackErrorDiagnostics(
          appError =
            AppError.Playback(
              "Unable to reach streaming server. Check your Wi-Fi or mobile data connection and retry.",
              error.errorCode,
              error,
              isRetryable = true,
            ),
          title = "Connection Failed",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> {
        PlaybackErrorDiagnostics(
          appError =
            AppError.Playback(
              "Stream connection timed out. The server took too long to respond.",
              error.errorCode,
              error,
              isRetryable = true,
            ),
          title = "Connection Timed Out",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> {
        val detail =
          error.cause?.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "Check your network connection and stream URL."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback("Stream playback error: $detail", error.errorCode, error, isRetryable = true),
          title = "Network Stream Error",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }

      else -> {
        val fallbackMsg =
          error.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "Playback failed (${error.errorCodeName})."
        PlaybackErrorDiagnostics(
          appError = AppError.Playback(fallbackMsg, error.errorCode, error, isRetryable = true),
          title = "Playback Interrupted",
          canRetryWithSoftwareDecoder = false,
          isUnsupportedCodec = false,
        )
      }
    }
  }

  /**
   * Inspects resolved container tracks to detect silent codec incompatibility
   * (e.g., an AVI/MKV file whose audio opens while video is FORMAT_UNSUPPORTED_SUBTYPE/TYPE).
   * Always reports the underlying sample video codec & FourCC — never the container ("AVI").
   */
  @OptIn(UnstableApi::class)
  fun findUnsupportedVideoTrackMessage(
    tracks: Tracks,
    fallbackVideoFourCc: String? = null,
    fallbackContainerMime: String? = null,
  ): String? {
    val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    if (videoGroups.isEmpty()) return null
    val hasAnySupportedVideo = videoGroups.any { it.isSupported }
    if (hasAnySupportedVideo) return null

    var unsupportedMime: String? = null
    var unsupportedCodecs: String? = null
    var containerMime: String? = null
    var exceedsCapabilities = false
    for (group in videoGroups) {
      for (i in 0 until group.length) {
        val format = group.getTrackFormat(i)
        if (unsupportedMime == null && !format.sampleMimeType.isNullOrBlank()) {
          unsupportedMime = format.sampleMimeType
        }
        if (unsupportedCodecs == null && !format.codecs.isNullOrBlank()) {
          unsupportedCodecs = format.codecs
        }
        if (containerMime == null && !format.containerMimeType.isNullOrBlank()) {
          containerMime = format.containerMimeType
        }
        val support = group.getTrackSupport(i)
        if (support == C.FORMAT_EXCEEDS_CAPABILITIES) {
          exceedsCapabilities = true
        }
      }
    }

    val codecLabel = formatCodecLabel(unsupportedMime, unsupportedCodecs ?: fallbackVideoFourCc)
    val containerLabel =
      AviContainerInspector.formatContainerLabel(containerMime ?: fallbackContainerMime)
    val inContainer = containerLabel?.let { " in $it" }.orEmpty()
    return if (exceedsCapabilities) {
      "Video stream ($codecLabel)$inContainer exceeds this device's hardware decoder limits."
    } else {
      "Video codec ($codecLabel)$inContainer is not supported on this device."
    }
  }

  fun formatCodecLabel(mimeType: String?, codecs: String? = null): String {
    val cleanFourCc = codecs?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedMime = mimeType?.trim()?.lowercase()

    // Never mislabel a container MIME (such as video/x-msvideo / AVI) as a video codec
    if (
      normalizedMime == null ||
        normalizedMime == MimeTypes.VIDEO_AVI ||
        normalizedMime == "video/avi" ||
        normalizedMime == "video/msvideo" ||
        normalizedMime == "video/*" ||
        normalizedMime == "video/x-avi-codec"
    ) {
      return if (cleanFourCc != null) {
        AviContainerInspector.describeVideoFourCc(cleanFourCc).displayLabel
      } else {
        "Unidentified Video Stream"
      }
    }

    return when (normalizedMime) {
      "video/avc", "video/h264" -> "H.264 (AVC)"
      "video/hevc", "video/h265" -> "H.265 (HEVC)"
      "video/x-vnd.on2.vp8" -> "VP8"
      "video/x-vnd.on2.vp9" -> "VP9"
      "video/av01" -> "AV1"
      "video/mp4v-es", "video/mpeg4" -> {
        when (cleanFourCc?.uppercase()) {
          "XVID" -> "Xvid (MPEG-4 Part 2)"
          "DIVX", "DX50", "DIV5", "DIV6" -> "DivX (MPEG-4 Part 2)"
          else -> "MPEG-4 Visual"
        }
      }
      "video/divx", "video/x-divx" -> "DivX"
      "video/x-xvid" -> "Xvid"
      "video/mp42" -> "MS-MPEG4 v2"
      "video/mp43" -> "DivX 3 / MS-MPEG4 v3"
      "video/mp4v-ms" -> "MS-MPEG4 v1"
      "video/mjpeg" -> "Motion JPEG"
      "video/3gpp", "video/3gp" -> "H.263"
      "video/mpeg2" -> "MPEG-2 Video"
      "video/x-ms-wmv" ->
        if (cleanFourCc != null) "Windows Media Video ($cleanFourCc)" else "Windows Media Video (WMV)"
      "video/raw" ->
        if (cleanFourCc != null) "Uncompressed Video ($cleanFourCc)" else "Uncompressed Raw Video"
      "application/x-mpegurl" -> "HLS (.m3u8)"
      "application/dash+xml" -> "DASH (.mpd)"
      "video/x-matroska" -> "Matroska Container Stream"
      "video/mp4" -> "MP4 Container Stream"
      "video/webm" -> "WebM Container Stream"
      "video/quicktime" -> "QuickTime Container Stream"
      else -> if (cleanFourCc != null) "$mimeType ($cleanFourCc)" else mimeType
    }
  }

  private inline fun <reified T : Throwable> findCause(error: Throwable): T? {
    var cursor: Throwable? = error
    while (cursor != null) {
      if (cursor is T) return cursor
      cursor = cursor.cause
    }
    return null
  }
}
