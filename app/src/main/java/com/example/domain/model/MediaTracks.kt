package com.example.domain.model

data class AudioTrackOption(
  val id: String,
  val groupIndex: Int,
  val trackIndex: Int,
  val title: String,
  val languageCode: String?,
  val languageDisplay: String,
  val mimeType: String?,
  val codecLabel: String,
  val channelCount: Int,
  val channelLabel: String,
  val bitrateBps: Int,
  val isSupported: Boolean,
  val isSelected: Boolean,
)

enum class SubtitleTrackOrigin(val badgeLabel: String) {
  EMBEDDED("Embedded"),
  EXTERNAL_AUTO("Auto-Detected"),
  EXTERNAL_SAF("Loaded"),
}

data class SubtitleTrackOption(
  val id: String,
  val groupIndex: Int?,
  val trackIndex: Int?,
  val externalUri: String? = null,
  val title: String,
  val languageCode: String?,
  val languageDisplay: String,
  val mimeType: String?,
  val formatLabel: String,
  val origin: SubtitleTrackOrigin,
  val isSupported: Boolean,
  val isSelected: Boolean,
  val supportsNegativeDelay: Boolean = false,
)

data class ExternalSubtitleAttachment(
  val videoId: String,
  val subtitleUri: String,
  val displayName: String,
  val mimeType: String,
  val language: String? = null,
  val delayMs: Long = 0L,
  val isAutoDiscovered: Boolean = false,
)

data class VideoQualityOption(
  val id: String,
  val groupIndex: Int,
  val trackIndex: Int,
  val width: Int,
  val height: Int,
  val bitrateBps: Int,
  val frameRate: Float,
  val codecLabel: String,
  val qualityLabel: String,
  val isSupported: Boolean,
  val isSelected: Boolean,
)
