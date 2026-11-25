package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary

@OptIn(UnstableApi::class)
class AuraMediaCodecSelector : MediaCodecSelector {

  @Volatile var preferSoftwareOnly: Boolean = true
  @Volatile var strictSoftwareOnly: Boolean = false

  override fun getDecoderInfos(
    mimeType: String,
    requiresSecureDecoder: Boolean,
    requiresTunnelingDecoder: Boolean,
  ): MutableList<MediaCodecInfo> {
    val candidates = expandCompatibleMimeTypes(mimeType, codecs = null)
    var resolvedDecoders: MutableList<MediaCodecInfo> = ArrayList()
    for (candidateMime in candidates) {
      val decoders =
        runCatching {
            MediaCodecSelector.DEFAULT.getDecoderInfos(
              candidateMime,
              requiresSecureDecoder,
              requiresTunnelingDecoder,
            )
          }
          .getOrNull()
          .orEmpty()
      if (decoders.isNotEmpty()) {
        resolvedDecoders = decoders.toMutableList()
        break
      }
    }

    if (resolvedDecoders.isEmpty()) return resolvedDecoders

    val (software, hardware) = resolvedDecoders.partition { isSoftwareCodec(it) }
    return when {
      preferSoftwareOnly && strictSoftwareOnly -> software.toMutableList()
      preferSoftwareOnly -> {
        // Put OS software decoders first and retain hardware codecs only as safety fallback
        ArrayList<MediaCodecInfo>(resolvedDecoders.size).apply {
          addAll(software)
          addAll(hardware)
        }
      }
      else -> {
        // Prefer hardware-accelerated decoders first, keeping OS software codecs as fallback.
        ArrayList<MediaCodecInfo>(resolvedDecoders.size).apply {
          addAll(hardware)
          addAll(software)
        }
      }
    }
  }

  fun hasSoftwareDecoder(mimeType: String?, codecs: String? = null): Boolean {
    val candidates = resolveDecoderLookupMimeTypes(mimeType, codecs)
    if (candidates.isEmpty()) return false
    if (candidates.any { hasBundledFfmpegDecoder(it) }) return true
    return candidates.any { candidate ->
      runCatching {
          MediaCodecUtil.getDecoderInfos(candidate, false, false).any { isSoftwareCodec(it) }
        }
        .getOrDefault(false)
    }
  }

  fun hasAnyDecoder(mimeType: String?, codecs: String? = null): Boolean {
    val candidates = resolveDecoderLookupMimeTypes(mimeType, codecs)
    if (candidates.isEmpty()) return false
    if (candidates.any { hasBundledFfmpegDecoder(it) }) return true
    return candidates.any { candidate ->
      runCatching { MediaCodecUtil.getDecoderInfos(candidate, false, false).isNotEmpty() }
        .getOrDefault(false)
    }
  }

  companion object {
    fun resolveDecoderLookupMimeTypes(mimeType: String?, codecs: String? = null): List<String> {
      val mappedFromCodecString =
        codecs
          ?.trim()
          ?.takeIf { it.isNotBlank() }
          ?.let { AviContainerInspector.describeVideoFourCc(it) }
          ?.takeIf { it.category == AviCodecSupportCategory.ANDROID_STANDARD }
          ?.sampleMimeType

      val normalizedPrimary = mimeType?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
      val result = LinkedHashSet<String>()
      if (normalizedPrimary != null && !AviContainerInspector.isContainerMimeType(normalizedPrimary)) {
        result.addAll(expandCompatibleMimeTypes(normalizedPrimary, codecs))
      }
      if (mappedFromCodecString != null) {
        result.addAll(expandCompatibleMimeTypes(mappedFromCodecString, codecs))
      }
      return result.toList()
    }

    fun expandCompatibleMimeTypes(mimeType: String, codecs: String? = null): List<String> {
      val lower = mimeType.trim().lowercase()
      return when (lower) {
        "video/x-xvid",
        "video/xvid",
        "video/divx",
        "video/x-divx",
        "video/mpeg4" -> listOf(lower, MimeTypes.VIDEO_MP4V)
        "video/h264" -> listOf(lower, MimeTypes.VIDEO_H264)
        "video/h265" -> listOf(lower, MimeTypes.VIDEO_H265)
        "video/3gp" -> listOf(lower, MimeTypes.VIDEO_H263)
        "video/mp4v-es" -> listOf(lower)
        else -> {
          val fromCodecString =
            codecs
              ?.trim()
              ?.takeIf { it.isNotBlank() }
              ?.let { AviContainerInspector.describeVideoFourCc(it) }
              ?.takeIf { it.category == AviCodecSupportCategory.ANDROID_STANDARD }
              ?.sampleMimeType
          if (fromCodecString != null && fromCodecString != lower) {
            listOf(lower, fromCodecString)
          } else {
            listOf(lower)
          }
        }
      }
    }

    fun isBundledFfmpegAvailable(): Boolean =
      runCatching { FfmpegLibrary.isAvailable() }.getOrDefault(false)

    fun hasBundledFfmpegDecoder(mimeType: String): Boolean =
      runCatching { FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType) }
        .getOrDefault(false)

    fun bundledFfmpegVersion(): String? =
      runCatching { FfmpegLibrary.getVersion() }.getOrNull()

    fun bundledSoftwareDecoderSummary(): String {
      val version = bundledFfmpegVersion()
      return if (isBundledFfmpegAvailable()) {
        val verLabel = version?.let { "FFmpeg $it" } ?: "FFmpeg native"
        "$verLabel active • Universal SW decoding (H.264, HEVC, VP8/VP9, MPEG-2, AC-3, E-AC-3, DTS, TrueHD, AAC, FLAC, Opus)"
      } else {
        "NextLib FFmpeg SW Extension ready • Universal SW video & audio decoding across supported formats"
      }
    }

    fun isFfmpegDecoderName(decoderName: String?): Boolean {
      if (decoderName.isNullOrBlank()) return false
      return decoderName.lowercase().startsWith("ffmpeg")
    }

    fun isSoftwareCodec(codecInfo: MediaCodecInfo): Boolean {
      if (codecInfo.softwareOnly) return true
      if (codecInfo.hardwareAccelerated) return false
      val name = codecInfo.name.lowercase()
      return name.startsWith("omx.google.") ||
        name.startsWith("c2.android.") ||
        name.startsWith("c2.google.") ||
        name.contains(".sw.") ||
        name.contains(".software.") ||
        name.contains("ffmpeg") ||
        name.contains("dav1d")
    }

    fun isHardwareDecoderName(decoderName: String?): Boolean {
      if (decoderName.isNullOrBlank()) return true
      val lower = decoderName.lowercase()
      return !(lower.startsWith("omx.google.") ||
        lower.startsWith("c2.android.") ||
        lower.startsWith("c2.google.") ||
        lower.contains(".sw.") ||
        lower.contains(".software.") ||
        lower.contains("ffmpeg") ||
        lower.contains("dav1d"))
    }
  }
}
