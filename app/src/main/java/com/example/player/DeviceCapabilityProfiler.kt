package com.example.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

enum class ResolutionTier(
  val label: String,
  val width: Int,
  val height: Int,
) {
  SD_480P("480p", 854, 480),
  HD_720P("720p", 1280, 720),
  FHD_1080P("1080p", 1920, 1080),
  UHD_4K("4K", 3840, 2160),
}

enum class ResolutionSupportStatus(val shortLabel: String) {
  SUPPORTED_HARDWARE("HW"),
  SUPPORTED_SOFTWARE("SW"),
  UNSUPPORTED("Unsupported"),
}

data class ResolutionTestOutcome(
  val tier: ResolutionTier,
  val status: ResolutionSupportStatus,
  val decoderName: String? = null,
  val detail: String = "",
) {
  val isSupported: Boolean
    get() = status != ResolutionSupportStatus.UNSUPPORTED
}

data class CodecDecoderCapability(
  val name: String,
  val mimeType: String,
  val isHardwareAccelerated: Boolean,
  val isSoftwareOnly: Boolean,
  val maxWidth: Int,
  val maxHeight: Int,
  val supportsFrameRate30AtMax: Boolean = true,
) {
  fun supportsSize(width: Int, height: Int): Boolean {
    return width <= maxWidth && height <= maxHeight
  }
}

data class DeviceMemoryProfile(
  val totalRamMb: Long,
  val memoryClassMb: Int,
  val isLowRamDevice: Boolean,
  val isLowRamTier: Boolean,
  val thumbnailCachePercent: Double,
  val thumbnailDiskCacheBytes: Long,
  val thumbnailMaxParallelism: Int,
  val thumbnailMaxWidthPx: Int,
  val thumbnailMaxHeightPx: Int,
  val preferRgb565Thumbnails: Boolean,
  val playerTargetBufferBytes: Int,
  val playerMinBufferMs: Int,
  val playerMaxBufferMs: Int,
  val playerBufferForPlaybackMs: Int,
  val playerBufferForPlaybackAfterRebufferMs: Int,
  val playerBackBufferDurationMs: Int,
) {
  val tierLabel: String
    get() =
      if (isLowRamTier) {
        "Low-RAM Profile (${totalRamMb} MB • ${playerTargetBufferBytes / (1024 * 1024)} MB buffer)"
      } else {
        "Standard Profile (${totalRamMb} MB • ${playerTargetBufferBytes / (1024 * 1024)} MB buffer)"
      }

  companion object {
    const val LOW_RAM_THRESHOLD_MB = 2_300L
    const val FOUR_K_MIN_RAM_MB = 3_072L

    fun fromContext(context: Context): DeviceMemoryProfile {
      val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
      val isLowRam = activityManager?.isLowRamDevice == true
      val memoryClassMb = activityManager?.memoryClass?.coerceAtLeast(64) ?: 192
      val memInfo = ActivityManager.MemoryInfo()
      val totalRamMb =
        if (activityManager != null) {
          runCatching {
            activityManager.getMemoryInfo(memInfo)
            (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(512L)
          }
            .getOrDefault(2_048L)
        } else {
          2_048L
        }
      return fromSpecs(
        totalRamMb = totalRamMb,
        memoryClassMb = memoryClassMb,
        isLowRamDevice = isLowRam,
      )
    }

    fun fromSpecs(
      totalRamMb: Long,
      memoryClassMb: Int,
      isLowRamDevice: Boolean,
    ): DeviceMemoryProfile {
      // Samsung Galaxy Tab A (SM-T295, 2 GB RAM, 192 MB memoryClass) enters the lean tier
      val lowRamTier = isLowRamDevice || totalRamMb <= LOW_RAM_THRESHOLD_MB || memoryClassMb <= 192
      return if (lowRamTier) {
        DeviceMemoryProfile(
          totalRamMb = totalRamMb,
          memoryClassMb = memoryClassMb,
          isLowRamDevice = isLowRamDevice,
          isLowRamTier = true,
          thumbnailCachePercent = 0.12,
          thumbnailDiskCacheBytes = 75L * 1024L * 1024L,
          thumbnailMaxParallelism = 2,
          thumbnailMaxWidthPx = 320,
          thumbnailMaxHeightPx = 180,
          preferRgb565Thumbnails = true,
          playerTargetBufferBytes = 12 * 1024 * 1024,
          playerMinBufferMs = 8_000,
          playerMaxBufferMs = 25_000,
          playerBufferForPlaybackMs = 750,
          playerBufferForPlaybackAfterRebufferMs = 2_000,
          playerBackBufferDurationMs = 2_000,
        )
      } else {
        DeviceMemoryProfile(
          totalRamMb = totalRamMb,
          memoryClassMb = memoryClassMb,
          isLowRamDevice = isLowRamDevice,
          isLowRamTier = false,
          thumbnailCachePercent = 0.18,
          thumbnailDiskCacheBytes = 150L * 1024L * 1024L,
          thumbnailMaxParallelism = 3,
          thumbnailMaxWidthPx = 360,
          thumbnailMaxHeightPx = 225,
          preferRgb565Thumbnails = true,
          playerTargetBufferBytes = 24 * 1024 * 1024,
          playerMinBufferMs = 12_000,
          playerMaxBufferMs = 40_000,
          playerBufferForPlaybackMs = 1_000,
          playerBufferForPlaybackAfterRebufferMs = 3_000,
          playerBackBufferDurationMs = 3_000,
        )
      }
    }
  }
}

enum class Av1DecoderTier(val label: String) {
  HARDWARE("HW AV1"),
  SOFTWARE_DAV1D("SW AV1 (dav1d)"),
  SOFTWARE_PLATFORM("SW AV1 (Platform)"),
  UNSUPPORTED("Unsupported"),
}

data class Av1CodecStatus(
  val tier: Av1DecoderTier = Av1DecoderTier.UNSUPPORTED,
  val decoderName: String? = null,
  val maxWidth: Int = 0,
  val maxHeight: Int = 0,
  val detail: String = "No hardware or platform AV1 decoder reported on this device",
) {
  val isSupported: Boolean
    get() = tier != Av1DecoderTier.UNSUPPORTED

  val isHardware: Boolean
    get() = tier == Av1DecoderTier.HARDWARE
}

data class ResolutionSupportReport(
  val memoryProfile: DeviceMemoryProfile,
  val tier480p: ResolutionTestOutcome,
  val tier720p: ResolutionTestOutcome,
  val tier1080p: ResolutionTestOutcome,
  val tier4k: ResolutionTestOutcome,
  val preferredAdaptiveMaxWidth: Int,
  val preferredAdaptiveMaxHeight: Int,
  val fourKReason: String,
  val av1Support: Av1CodecStatus = Av1CodecStatus(),
) {
  val supports480p: Boolean
    get() = tier480p.isSupported

  val supports720p: Boolean
    get() = tier720p.isSupported

  val supports1080p: Boolean
    get() = tier1080p.isSupported

  val supports4k: Boolean
    get() = tier4k.isSupported

  val outcomes: List<ResolutionTestOutcome>
    get() = listOf(tier480p, tier720p, tier1080p, tier4k)

  val compactSummary: String
    get() =
      buildString {
        append("480p ")
        append(if (supports480p) "✓" else "✕")
        append(" • 720p ")
        append(if (supports720p) "✓" else "✕")
        append(" • 1080p ")
        append(if (supports1080p) "✓" else "✕")
        append(" • 4K ")
        append(if (supports4k) "✓" else "Unsupported")
      }
}

data class VideoCapabilityAssessment(
  val isSupported: Boolean,
  val exceedsHardwareLimits: Boolean,
  val warningMessage: String?,
)

object MediaCodecCapabilityInspector {

  private val primaryVideoMimeTypes =
    setOf("video/avc", "video/hevc", "video/x-vnd.on2.vp9", "video/av01")

  private val av1MimeTypes =
    setOf("video/av01", "video/av1", "video/x-av1")

  fun inspectDeviceCapabilities(
    memoryProfile: DeviceMemoryProfile,
    mimeType: String? = null,
  ): ResolutionSupportReport {
    val codecs = querySystemVideoDecoders()
    return evaluateResolutionSupport(
      codecs = codecs,
      memoryProfile = memoryProfile,
      mimeType = mimeType,
    )
  }

  fun inspectAv1Support(): Av1CodecStatus = evaluateAv1Support(querySystemVideoDecoders())

  fun evaluateAv1Support(codecs: List<CodecDecoderCapability>): Av1CodecStatus {
    val av1Decoders = codecs.filter { it.mimeType.lowercase() in av1MimeTypes }
    if (av1Decoders.isEmpty()) {
      return Av1CodecStatus(
        tier = Av1DecoderTier.UNSUPPORTED,
        detail = "No AV1 decoder reported (requires Android 10+ platform AV1 codec or hardware AV1 decoder)",
      )
    }

    val hw =
      av1Decoders
        .filter { it.isHardwareAccelerated && !it.isSoftwareOnly }
        .maxByOrNull { it.maxWidth.toLong() * it.maxHeight.toLong() }
    if (hw != null) {
      return Av1CodecStatus(
        tier = Av1DecoderTier.HARDWARE,
        decoderName = hw.name,
        maxWidth = hw.maxWidth,
        maxHeight = hw.maxHeight,
        detail = "Hardware AV1 (${hw.name}) up to ${hw.maxWidth}×${hw.maxHeight}",
      )
    }

    val dav1d =
      av1Decoders
        .filter { it.name.contains("dav1d", ignoreCase = true) }
        .maxByOrNull { it.maxWidth.toLong() * it.maxHeight.toLong() }
    if (dav1d != null) {
      return Av1CodecStatus(
        tier = Av1DecoderTier.SOFTWARE_DAV1D,
        decoderName = dav1d.name,
        maxWidth = dav1d.maxWidth,
        maxHeight = dav1d.maxHeight,
        detail = "Platform dav1d AV1 (${dav1d.name}) up to ${dav1d.maxWidth}×${dav1d.maxHeight}",
      )
    }

    val sw =
      av1Decoders.maxByOrNull { it.maxWidth.toLong() * it.maxHeight.toLong() }
    if (sw != null) {
      return Av1CodecStatus(
        tier = Av1DecoderTier.SOFTWARE_PLATFORM,
        decoderName = sw.name,
        maxWidth = sw.maxWidth,
        maxHeight = sw.maxHeight,
        detail = "Platform software AV1 (${sw.name}) up to ${sw.maxWidth}×${sw.maxHeight}",
      )
    }

    return Av1CodecStatus()
  }

  fun evaluateResolutionSupport(
    codecs: List<CodecDecoderCapability>,
    memoryProfile: DeviceMemoryProfile,
    mimeType: String? = null,
  ): ResolutionSupportReport {
    val targetCodecs =
      if (!mimeType.isNullOrBlank()) {
        codecs.filter { it.mimeType.equals(mimeType, ignoreCase = true) }
      } else {
        codecs.filter { it.mimeType.lowercase() in primaryVideoMimeTypes }
          .ifEmpty { codecs }
      }

    val tier480p = evaluateTier(ResolutionTier.SD_480P, targetCodecs, allowSoftware = true)
    val tier720p = evaluateTier(ResolutionTier.HD_720P, targetCodecs, allowSoftware = true)
    val tier1080p = evaluateTier(ResolutionTier.FHD_1080P, targetCodecs, allowSoftware = true)

    // CRITICAL: Never promise 4K playback unless hardware codec actually decodes 3840x2160
    // AND the device has sufficient memory (> low-RAM tier & >= 3 GB RAM).
    val hardware4kDecoder =
      targetCodecs.firstOrNull {
        it.isHardwareAccelerated &&
          !it.isSoftwareOnly &&
          it.supportsSize(ResolutionTier.UHD_4K.width, ResolutionTier.UHD_4K.height)
      }

    val (tier4k, fourKReason) =
      when {
        memoryProfile.isLowRamTier ||
          memoryProfile.totalRamMb < DeviceMemoryProfile.FOUR_K_MIN_RAM_MB -> {
          ResolutionTestOutcome(
            tier = ResolutionTier.UHD_4K,
            status = ResolutionSupportStatus.UNSUPPORTED,
            decoderName = hardware4kDecoder?.name,
            detail = "Not promised on ${memoryProfile.totalRamMb} MB memory tier (capped at 1080p)",
          ) to
            "4K playback is not promised on this ${memoryProfile.totalRamMb} MB device tier; streams and decoder caps target up to 1080p."
        }
        hardware4kDecoder == null -> {
          ResolutionTestOutcome(
            tier = ResolutionTier.UHD_4K,
            status = ResolutionSupportStatus.UNSUPPORTED,
            decoderName = null,
            detail = "No hardware 4K video decoder reported by device MediaCodecList",
          ) to "4K hardware decoding is unsupported by this device's media codecs."
        }
        else -> {
          ResolutionTestOutcome(
            tier = ResolutionTier.UHD_4K,
            status = ResolutionSupportStatus.SUPPORTED_HARDWARE,
            decoderName = hardware4kDecoder.name,
            detail = "Hardware 4K decoder (${hardware4kDecoder.name})",
          ) to "4K supported via hardware decoder ${hardware4kDecoder.name}."
        }
      }

    val (maxW, maxH) =
      when {
        tier4k.isSupported -> ResolutionTier.UHD_4K.width to ResolutionTier.UHD_4K.height
        tier1080p.isSupported -> ResolutionTier.FHD_1080P.width to ResolutionTier.FHD_1080P.height
        tier720p.isSupported -> ResolutionTier.HD_720P.width to ResolutionTier.HD_720P.height
        else -> ResolutionTier.SD_480P.width to ResolutionTier.SD_480P.height
      }

    return ResolutionSupportReport(
      memoryProfile = memoryProfile,
      tier480p = tier480p,
      tier720p = tier720p,
      tier1080p = tier1080p,
      tier4k = tier4k,
      preferredAdaptiveMaxWidth = maxW,
      preferredAdaptiveMaxHeight = maxH,
      fourKReason = fourKReason,
      av1Support = evaluateAv1Support(codecs),
    )
  }

  fun assessVideoPlayback(
    width: Int,
    height: Int,
    mimeType: String?,
    report: ResolutionSupportReport,
    codecs: List<CodecDecoderCapability> = emptyList(),
  ): VideoCapabilityAssessment {
    if (width <= 0 || height <= 0) {
      return VideoCapabilityAssessment(
        isSupported = true,
        exceedsHardwareLimits = false,
        warningMessage = null,
      )
    }

    val is4kOrHigher = maxOf(width, height) >= 3840 || minOf(width, height) >= 2160
    if (is4kOrHigher && !report.supports4k) {
      return VideoCapabilityAssessment(
        isSupported = false,
        exceedsHardwareLimits = true,
        warningMessage =
          "4K video (${width}×${height}) exceeds this device's verified capability (${report.preferredAdaptiveMaxHeight}p max). Frame drops or decoder errors may occur.",
      )
    }

    if (!mimeType.isNullOrBlank() && !AviContainerInspector.isContainerMimeType(mimeType) && codecs.isNotEmpty()) {
      val lookupMimes = AuraMediaCodecSelector.expandCompatibleMimeTypes(mimeType)
      val matching = codecs.filter { it.mimeType.lowercase() in lookupMimes }
      if (matching.isNotEmpty() && matching.none { it.supportsSize(width, height) }) {
        val label = PlaybackErrorClassifier.formatCodecLabel(mimeType)
        return VideoCapabilityAssessment(
          isSupported = false,
          exceedsHardwareLimits = true,
          warningMessage =
            "$label at ${width}×${height} exceeds reported decoder resolution limits on this device.",
        )
      }
    }

    return VideoCapabilityAssessment(
      isSupported = true,
      exceedsHardwareLimits = false,
      warningMessage = null,
    )
  }

  private fun evaluateTier(
    tier: ResolutionTier,
    codecs: List<CodecDecoderCapability>,
    allowSoftware: Boolean,
  ): ResolutionTestOutcome {
    val hw =
      codecs.firstOrNull {
        it.isHardwareAccelerated && !it.isSoftwareOnly && it.supportsSize(tier.width, tier.height)
      }
    if (hw != null) {
      return ResolutionTestOutcome(
        tier = tier,
        status = ResolutionSupportStatus.SUPPORTED_HARDWARE,
        decoderName = hw.name,
        detail = "Hardware (${hw.name})",
      )
    }
    if (allowSoftware) {
      val sw = codecs.firstOrNull { it.supportsSize(tier.width, tier.height) }
      if (sw != null) {
        return ResolutionTestOutcome(
          tier = tier,
          status = ResolutionSupportStatus.SUPPORTED_SOFTWARE,
          decoderName = sw.name,
          detail = "Software fallback (${sw.name})",
        )
      }
    }
    return ResolutionTestOutcome(
      tier = tier,
      status = ResolutionSupportStatus.UNSUPPORTED,
      decoderName = null,
      detail = "No compatible decoder for ${tier.width}×${tier.height}",
    )
  }

  private fun querySystemVideoDecoders(): List<CodecDecoderCapability> {
    val codecInfos =
      runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }
        .getOrDefault(emptyArray())
    if (codecInfos.isEmpty()) return emptyList()

    val result = ArrayList<CodecDecoderCapability>()
    for (info in codecInfos) {
      if (info.isEncoder) continue
      val isHw = isHardwareCodec(info)
      val isSw = isSoftwareCodec(info)
      for (type in info.supportedTypes) {
        if (!type.startsWith("video/", ignoreCase = true)) continue
        val videoCaps =
          runCatching { info.getCapabilitiesForType(type)?.videoCapabilities }.getOrNull()
            ?: continue
        val maxW = videoCaps.supportedWidths.upper
        val maxH = videoCaps.supportedHeights.upper
        val supportsRate30 =
          runCatching { videoCaps.areSizeAndRateSupported(maxW, maxH, 30.0) }.getOrDefault(false)
        result.add(
          CodecDecoderCapability(
            name = info.name,
            mimeType = type.lowercase(),
            isHardwareAccelerated = isHw,
            isSoftwareOnly = isSw,
            maxWidth = maxW,
            maxHeight = maxH,
            supportsFrameRate30AtMax = supportsRate30,
          )
        )
      }
    }
    return result
  }

  private fun isHardwareCodec(info: MediaCodecInfo): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      return info.isHardwareAccelerated
    }
    return !isSoftwareCodec(info)
  }

  private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      if (info.isSoftwareOnly) return true
    }
    val lower = info.name.lowercase()
    return lower.startsWith("omx.google.") ||
      lower.startsWith("c2.android.") ||
      lower.contains(".sw.")
  }
}
