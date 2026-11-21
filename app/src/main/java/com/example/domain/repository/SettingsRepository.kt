package com.example.domain.repository

import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
  val settings: Flow<PlaybackSettings>

  suspend fun setThemeMode(mode: ThemeMode)

  suspend fun setDynamicColor(enabled: Boolean)

  suspend fun setDefaultPlaybackSpeed(speed: Float)

  suspend fun setResumePlayback(enabled: Boolean)

  suspend fun setAutoPlayNext(enabled: Boolean)

  suspend fun setBackgroundAudioPlayback(enabled: Boolean)

  suspend fun setAutoEnterPipOnHome(enabled: Boolean)

  suspend fun setDefaultAspectMode(mode: AspectResizeMode)

  suspend fun setDoubleTapSeekSeconds(seconds: Int)

  suspend fun setControlsAutoHideSeconds(seconds: Int)

  suspend fun setLibraryLayoutMode(mode: LibraryLayoutMode)

  suspend fun setDefaultSortOption(option: VideoSortOption)

  suspend fun setGestureControlsEnabled(enabled: Boolean)

  suspend fun setGestureSensitivity(sensitivity: GestureSensitivity)

  suspend fun setLongPressSpeed(speed: Float)

  suspend fun setRememberBrightness(enabled: Boolean)

  suspend fun setPreferredBrightness(brightness: Float)

  suspend fun setSubtitlesEnabled(enabled: Boolean)

  suspend fun setSubtitleFontSize(fontSize: SubtitleFontSize)

  suspend fun setSubtitleTextColor(textColor: SubtitleTextColor)

  suspend fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle)

  suspend fun setPreferredAudioLanguage(languageCode: String?)

  suspend fun setPreferSoftwareDecoder(enabled: Boolean)

  suspend fun resetToDefaults()
}
