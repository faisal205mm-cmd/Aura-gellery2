package com.example.domain.model

enum class ThemeMode(val label: String) {
  SYSTEM("System Default"),
  LIGHT("Alabaster Light"),
  DARK("Obsidian Dark"),
}

enum class AspectResizeMode(val label: String) {
  FIT("Fit"),
  FILL("Crop to Fill"),
  ZOOM("Stretch"),
  RATIO_16_9("16:9"),
  RATIO_4_3("4:3"),
}

enum class LibraryLayoutMode {
  GRID,
  LIST,
}

enum class GestureSensitivity(val label: String, val multiplier: Float) {
  LOW("Low", 0.65f),
  MEDIUM("Medium", 1.0f),
  HIGH("High", 1.45f),
}

enum class SubtitleFontSize(val label: String, val sp: Float) {
  SMALL("Small", 14f),
  MEDIUM("Medium", 18f),
  LARGE("Large", 22f),
  EXTRA_LARGE("XL", 28f),
}

enum class SubtitleTextColor(val label: String, val argb: Int) {
  WHITE("White", 0xFFFFFFFF.toInt()),
  YELLOW("Yellow", 0xFFFFEB3B.toInt()),
  CYAN("Cyan", 0xFF80DEEA.toInt()),
  GREEN("Green", 0xFFA5D6A7.toInt()),
}

enum class SubtitleBackgroundStyle(val label: String) {
  NONE("None"),
  TRANSLUCENT("Translucent"),
  SOLID_BLACK("Black Box"),
  DROP_SHADOW("Outline"),
}

data class PlaybackSettings(
  val themeMode: ThemeMode = ThemeMode.DARK,
  val dynamicColor: Boolean = false,
  val defaultPlaybackSpeed: Float = 1.0f,
  val resumePlayback: Boolean = true,
  val autoPlayNext: Boolean = true,
  val backgroundAudioPlayback: Boolean = false,
  val autoEnterPipOnHome: Boolean = true,
  val defaultAspectMode: AspectResizeMode = AspectResizeMode.FIT,
  val doubleTapSeekSeconds: Int = 10,
  val controlsAutoHideSeconds: Int = 4,
  val libraryLayoutMode: LibraryLayoutMode = LibraryLayoutMode.GRID,
  val defaultSortOption: VideoSortOption = VideoSortOption.DATE_ADDED_DESC,
  val gestureControlsEnabled: Boolean = true,
  val gestureSensitivity: GestureSensitivity = GestureSensitivity.MEDIUM,
  val longPressSpeed: Float = 2.0f,
  val rememberBrightness: Boolean = true,
  val preferredBrightness: Float = -1f,
  val subtitlesEnabled: Boolean = true,
  val subtitleFontSize: SubtitleFontSize = SubtitleFontSize.MEDIUM,
  val subtitleTextColor: SubtitleTextColor = SubtitleTextColor.WHITE,
  val subtitleBackgroundStyle: SubtitleBackgroundStyle = SubtitleBackgroundStyle.TRANSLUCENT,
  val preferredAudioLanguage: String? = null,
  val preferSoftwareDecoder: Boolean = true,
)
