package com.example.player

import androidx.annotation.OptIn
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
    val allDecoders =
      MediaCodecSelector.DEFAULT.getDecoderInfos(
        mimeType,
        requiresSecureDecoder,
        requiresTunnelingDecoder,
      )
    if (allDecoders.isEmpty()) return allDecoders

    val (software, hardware) = allDecoders.partition { isSoftwareCodec(it) }
    return if (preferSoftwareOnly) {
      software.toMutableList()
    } else {
      // Strictly prefer hardware-accelerated decoders first, keeping software codecs as fallback.
      ArrayList<MediaCodecInfo>(allDecoders.size).apply {
        addAll(hardware)
        addAll(software)
      }
    }
  }

  fun hasSoftwareDecoder(mimeType: String?): Boolean {
    if (mimeType.isNullOrBlank()) return false
    return runCatching {
        MediaCodecUtil.getDecoderInfos(mimeType, false, false).any { isSoftwareCodec(it) }
      }
      .getOrDefault(false)
  }

  companion object {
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
