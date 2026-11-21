package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

@OptIn(UnstableApi::class)
class AuraMediaCodecSelector : MediaCodecSelector {

  @Volatile var preferSoftwareOnly: Boolean = false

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
    val prioritizedSoftware = software.sortedByDescending { isDav1dDecoderName(it.name) }
    return if (preferSoftwareOnly) {
      prioritizedSoftware.toMutableList()
    } else {
      // Strictly prefer hardware-accelerated decoders first, keeping software codecs (dav1d first) as fallback.
      ArrayList<MediaCodecInfo>(resolvedDecoders.size).apply {
        addAll(hardware)
        addAll(prioritizedSoftware)
      }
    }
  }

  fun hasSoftwareDecoder(mimeType: String?, codecs: String? = null): Boolean {
    val candidates = resolveDecoderLookupMimeTypes(mimeType, codecs)
    if (candidates.isEmpty()) return false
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
    return candidates.any { candidate ->
      runCatching { MediaCodecUtil.getDecoderInfos(candidate, false, false).isNotEmpty() }
        .getOrDefault(false)
    }
  }

  companion object {
    fun resolveDecoderLookupMimeTypes(mimeType: String?, codecs: String? = null): List<String> {
      val mappedFromCodecString = resolveCodecStringToMimeType(codecs)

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
        "video/av1",
        "video/x-av1" -> listOf(lower, MimeTypes.VIDEO_AV1)
        MimeTypes.VIDEO_AV1 -> listOf(MimeTypes.VIDEO_AV1)
        "video/mp4v-es" -> listOf(lower)
        else -> {
          val fromCodecString = resolveCodecStringToMimeType(codecs)
          if (
            fromCodecString != null &&
              fromCodecString != lower &&
              !AviContainerInspector.isContainerMimeType(fromCodecString)
          ) {
            listOf(lower, fromCodecString)
          } else {
            listOf(lower)
          }
        }
      }
    }

    fun isAv1Codec(mimeType: String?, codecs: String? = null): Boolean {
      val lowerMime = mimeType?.trim()?.lowercase()
      if (lowerMime == MimeTypes.VIDEO_AV1 || lowerMime == "video/av1" || lowerMime == "video/x-av1") {
        return true
      }
      val cleanCodec = codecs?.trim()?.lowercase() ?: return false
      return cleanCodec == "av01" || cleanCodec == "av1" || cleanCodec.startsWith("av01.")
    }

    fun isDav1dDecoderName(decoderName: String?): Boolean {
      if (decoderName.isNullOrBlank()) return false
      return decoderName.lowercase().contains("dav1d")
    }

    private fun resolveCodecStringToMimeType(codecs: String?): String? {
      val clean = codecs?.trim()?.takeIf { it.isNotBlank() } ?: return null
      val lower = clean.lowercase()
      if (lower == "av01" || lower == "av1" || lower.startsWith("av01.")) {
        return MimeTypes.VIDEO_AV1
      }
      return AviContainerInspector.describeVideoFourCc(clean)
        .takeIf { it.category == AviCodecSupportCategory.ANDROID_STANDARD }
        ?.sampleMimeType
    }

    fun isSoftwareCodec(codecInfo: MediaCodecInfo): Boolean {
      if (codecInfo.softwareOnly) return true
      if (codecInfo.hardwareAccelerated) return false
      val name = codecInfo.name.lowercase()
      return name.startsWith("omx.google.") ||
        name.startsWith("c2.android.") ||
        name.contains(".sw.")
    }

    fun isHardwareDecoderName(decoderName: String?): Boolean {
      if (decoderName.isNullOrBlank()) return true
      val lower = decoderName.lowercase()
      return !(lower.startsWith("omx.google.") ||
        lower.startsWith("c2.android.") ||
        lower.contains(".sw."))
    }
  }
}
