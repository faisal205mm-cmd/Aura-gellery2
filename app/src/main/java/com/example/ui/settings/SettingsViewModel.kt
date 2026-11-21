package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.FolderPreferenceRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.player.ResolutionSupportReport
import com.example.utils.AppResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel
@Inject
constructor(
  private val settingsRepository: SettingsRepository,
  private val videoRepository: VideoRepository,
  private val folderPreferenceRepository: FolderPreferenceRepository,
  val capabilityReport: ResolutionSupportReport,
) : ViewModel() {

  val settings: StateFlow<PlaybackSettings> =
    settingsRepository.settings.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = PlaybackSettings(),
    )

  private val _historyClearedBanner = MutableStateFlow(false)
  val historyClearedBanner: StateFlow<Boolean> = _historyClearedBanner.asStateFlow()

  private val _settingsResetBanner = MutableStateFlow(false)
  val settingsResetBanner: StateFlow<Boolean> = _settingsResetBanner.asStateFlow()

  fun setThemeMode(mode: ThemeMode) {
    viewModelScope.launch { settingsRepository.setThemeMode(mode) }
  }

  fun setDynamicColor(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
  }

  fun setResumePlayback(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setResumePlayback(enabled) }
  }

  fun setAutoPlayNext(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setAutoPlayNext(enabled) }
  }

  fun setBackgroundAudioPlayback(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setBackgroundAudioPlayback(enabled) }
  }

  fun setAutoEnterPipOnHome(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setAutoEnterPipOnHome(enabled) }
  }

  fun setDefaultPlaybackSpeed(speed: Float) {
    viewModelScope.launch { settingsRepository.setDefaultPlaybackSpeed(speed) }
  }

  fun setDefaultAspectMode(mode: AspectResizeMode) {
    viewModelScope.launch { settingsRepository.setDefaultAspectMode(mode) }
  }

  fun setDoubleTapSeekSeconds(seconds: Int) {
    viewModelScope.launch { settingsRepository.setDoubleTapSeekSeconds(seconds) }
  }

  fun setControlsAutoHideSeconds(seconds: Int) {
    viewModelScope.launch { settingsRepository.setControlsAutoHideSeconds(seconds) }
  }

  fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
    viewModelScope.launch { settingsRepository.setLibraryLayoutMode(mode) }
  }

  fun setDefaultSortOption(option: VideoSortOption) {
    viewModelScope.launch { settingsRepository.setDefaultSortOption(option) }
  }

  fun setGestureControlsEnabled(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setGestureControlsEnabled(enabled) }
  }

  fun setGestureSensitivity(sensitivity: GestureSensitivity) {
    viewModelScope.launch { settingsRepository.setGestureSensitivity(sensitivity) }
  }

  fun setLongPressSpeed(speed: Float) {
    viewModelScope.launch { settingsRepository.setLongPressSpeed(speed) }
  }

  fun setRememberBrightness(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setRememberBrightness(enabled) }
  }

  fun resetPreferredBrightness() {
    viewModelScope.launch { settingsRepository.setPreferredBrightness(-1f) }
  }

  fun setSubtitlesEnabled(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setSubtitlesEnabled(enabled) }
  }

  fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    viewModelScope.launch { settingsRepository.setSubtitleFontSize(fontSize) }
  }

  fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    viewModelScope.launch { settingsRepository.setSubtitleTextColor(textColor) }
  }

  fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    viewModelScope.launch { settingsRepository.setSubtitleBackgroundStyle(style) }
  }

  fun setPreferredAudioLanguage(languageCode: String?) {
    viewModelScope.launch { settingsRepository.setPreferredAudioLanguage(languageCode) }
  }

  fun setPreferSoftwareDecoder(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setPreferSoftwareDecoder(enabled) }
  }

  fun clearWatchHistory() {
    viewModelScope.launch {
      if (videoRepository.clearWatchHistory() is AppResult.Success) {
        _historyClearedBanner.value = true
      }
    }
  }

  fun resetAllSettingsToDefaults() {
    viewModelScope.launch {
      settingsRepository.resetToDefaults()
      folderPreferenceRepository.clearAllPreferences()
      _settingsResetBanner.value = true
    }
  }

  fun dismissHistoryClearedBanner() {
    _historyClearedBanner.value = false
  }
}
