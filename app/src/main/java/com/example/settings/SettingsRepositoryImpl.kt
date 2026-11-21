package com.example.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.SettingsRepository
import com.example.utils.AppError
import com.example.utils.ErrorHandler
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

@Singleton
class SettingsRepositoryImpl
@Inject
constructor(
  private val dataStore: DataStore<Preferences>,
  private val errorHandler: ErrorHandler,
) : SettingsRepository {

  override val settings: Flow<PlaybackSettings> =
    dataStore.data
      .catch { exception ->
        if (exception is IOException) {
          errorHandler.report(
            AppError.Unexpected("Unable to read saved settings; using defaults.", exception)
          )
          emit(emptyPreferences())
        } else {
          throw exception
        }
      }
      .map { prefs ->
        PlaybackSettings(
          themeMode =
            prefs[SettingsKeys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
              ?: ThemeMode.DARK,
          dynamicColor = prefs[SettingsKeys.DYNAMIC_COLOR] ?: false,
          defaultPlaybackSpeed = prefs[SettingsKeys.DEFAULT_PLAYBACK_SPEED] ?: 1.0f,
          resumePlayback = prefs[SettingsKeys.RESUME_PLAYBACK] ?: true,
          autoPlayNext = prefs[SettingsKeys.AUTO_PLAY_NEXT] ?: true,
          backgroundAudioPlayback = prefs[SettingsKeys.BACKGROUND_AUDIO_PLAYBACK] ?: false,
          autoEnterPipOnHome = prefs[SettingsKeys.AUTO_ENTER_PIP_ON_HOME] ?: true,
          defaultAspectMode =
            prefs[SettingsKeys.DEFAULT_ASPECT_MODE]?.let {
              runCatching { AspectResizeMode.valueOf(it) }.getOrNull()
            } ?: AspectResizeMode.FIT,
          doubleTapSeekSeconds = prefs[SettingsKeys.DOUBLE_TAP_SEEK_SECONDS] ?: 10,
          controlsAutoHideSeconds =
            (prefs[SettingsKeys.CONTROLS_AUTO_HIDE_SECONDS] ?: 4).coerceIn(2, 12),
          libraryLayoutMode =
            prefs[SettingsKeys.LIBRARY_LAYOUT_MODE]?.let {
              runCatching { LibraryLayoutMode.valueOf(it) }.getOrNull()
            } ?: LibraryLayoutMode.GRID,
          defaultSortOption =
            prefs[SettingsKeys.DEFAULT_SORT_OPTION]?.let {
              runCatching { VideoSortOption.valueOf(it) }.getOrNull()
            } ?: VideoSortOption.DATE_ADDED_DESC,
          gestureControlsEnabled = prefs[SettingsKeys.GESTURE_CONTROLS_ENABLED] ?: true,
          gestureSensitivity =
            prefs[SettingsKeys.GESTURE_SENSITIVITY]?.let {
              runCatching { GestureSensitivity.valueOf(it) }.getOrNull()
            } ?: GestureSensitivity.MEDIUM,
          longPressSpeed = prefs[SettingsKeys.LONG_PRESS_SPEED] ?: 2.0f,
          rememberBrightness = prefs[SettingsKeys.REMEMBER_BRIGHTNESS] ?: true,
          preferredBrightness = prefs[SettingsKeys.PREFERRED_BRIGHTNESS] ?: -1f,
          subtitlesEnabled = prefs[SettingsKeys.SUBTITLES_ENABLED] ?: true,
          subtitleFontSize =
            prefs[SettingsKeys.SUBTITLE_FONT_SIZE]?.let {
              runCatching { SubtitleFontSize.valueOf(it) }.getOrNull()
            } ?: SubtitleFontSize.MEDIUM,
          subtitleTextColor =
            prefs[SettingsKeys.SUBTITLE_TEXT_COLOR]?.let {
              runCatching { SubtitleTextColor.valueOf(it) }.getOrNull()
            } ?: SubtitleTextColor.WHITE,
          subtitleBackgroundStyle =
            prefs[SettingsKeys.SUBTITLE_BACKGROUND_STYLE]?.let {
              runCatching { SubtitleBackgroundStyle.valueOf(it) }.getOrNull()
            } ?: SubtitleBackgroundStyle.TRANSLUCENT,
          preferredAudioLanguage =
            prefs[SettingsKeys.PREFERRED_AUDIO_LANGUAGE]?.takeIf { it.isNotBlank() },
          preferSoftwareDecoder = prefs[SettingsKeys.PREFER_SOFTWARE_DECODER] ?: true,
        )
      }

  override suspend fun setThemeMode(mode: ThemeMode) {
    updatePreference { it[SettingsKeys.THEME_MODE] = mode.name }
  }

  override suspend fun setDynamicColor(enabled: Boolean) {
    updatePreference { it[SettingsKeys.DYNAMIC_COLOR] = enabled }
  }

  override suspend fun setDefaultPlaybackSpeed(speed: Float) {
    updatePreference { it[SettingsKeys.DEFAULT_PLAYBACK_SPEED] = speed.coerceIn(0.25f, 3.0f) }
  }

  override suspend fun setResumePlayback(enabled: Boolean) {
    updatePreference { it[SettingsKeys.RESUME_PLAYBACK] = enabled }
  }

  override suspend fun setAutoPlayNext(enabled: Boolean) {
    updatePreference { it[SettingsKeys.AUTO_PLAY_NEXT] = enabled }
  }

  override suspend fun setBackgroundAudioPlayback(enabled: Boolean) {
    updatePreference { it[SettingsKeys.BACKGROUND_AUDIO_PLAYBACK] = enabled }
  }

  override suspend fun setAutoEnterPipOnHome(enabled: Boolean) {
    updatePreference { it[SettingsKeys.AUTO_ENTER_PIP_ON_HOME] = enabled }
  }

  override suspend fun setDefaultAspectMode(mode: AspectResizeMode) {
    updatePreference { it[SettingsKeys.DEFAULT_ASPECT_MODE] = mode.name }
  }

  override suspend fun setDoubleTapSeekSeconds(seconds: Int) {
    updatePreference { it[SettingsKeys.DOUBLE_TAP_SEEK_SECONDS] = seconds.coerceIn(5, 30) }
  }

  override suspend fun setControlsAutoHideSeconds(seconds: Int) {
    updatePreference { it[SettingsKeys.CONTROLS_AUTO_HIDE_SECONDS] = seconds.coerceIn(2, 12) }
  }

  override suspend fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
    updatePreference { it[SettingsKeys.LIBRARY_LAYOUT_MODE] = mode.name }
  }

  override suspend fun setDefaultSortOption(option: VideoSortOption) {
    updatePreference { it[SettingsKeys.DEFAULT_SORT_OPTION] = option.name }
  }

  override suspend fun setGestureControlsEnabled(enabled: Boolean) {
    updatePreference { it[SettingsKeys.GESTURE_CONTROLS_ENABLED] = enabled }
  }

  override suspend fun setGestureSensitivity(sensitivity: GestureSensitivity) {
    updatePreference { it[SettingsKeys.GESTURE_SENSITIVITY] = sensitivity.name }
  }

  override suspend fun setLongPressSpeed(speed: Float) {
    updatePreference { it[SettingsKeys.LONG_PRESS_SPEED] = speed.coerceIn(1.25f, 3.0f) }
  }

  override suspend fun setRememberBrightness(enabled: Boolean) {
    updatePreference { prefs ->
      prefs[SettingsKeys.REMEMBER_BRIGHTNESS] = enabled
      if (!enabled) {
        prefs.remove(SettingsKeys.PREFERRED_BRIGHTNESS)
      }
    }
  }

  override suspend fun setPreferredBrightness(brightness: Float) {
    updatePreference { prefs ->
      if (brightness < 0f) {
        prefs.remove(SettingsKeys.PREFERRED_BRIGHTNESS)
      } else {
        prefs[SettingsKeys.PREFERRED_BRIGHTNESS] = brightness.coerceIn(0.01f, 1.0f)
      }
    }
  }

  override suspend fun setSubtitlesEnabled(enabled: Boolean) {
    updatePreference { it[SettingsKeys.SUBTITLES_ENABLED] = enabled }
  }

  override suspend fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    updatePreference { it[SettingsKeys.SUBTITLE_FONT_SIZE] = fontSize.name }
  }

  override suspend fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    updatePreference { it[SettingsKeys.SUBTITLE_TEXT_COLOR] = textColor.name }
  }

  override suspend fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    updatePreference { it[SettingsKeys.SUBTITLE_BACKGROUND_STYLE] = style.name }
  }

  override suspend fun setPreferredAudioLanguage(languageCode: String?) {
    updatePreference { prefs ->
      if (languageCode.isNullOrBlank()) {
        prefs.remove(SettingsKeys.PREFERRED_AUDIO_LANGUAGE)
      } else {
        prefs[SettingsKeys.PREFERRED_AUDIO_LANGUAGE] = languageCode.lowercase()
      }
    }
  }

  override suspend fun setPreferSoftwareDecoder(enabled: Boolean) {
    updatePreference { it[SettingsKeys.PREFER_SOFTWARE_DECODER] = enabled }
  }

  override suspend fun resetToDefaults() {
    updatePreference { it.clear() }
  }

  private suspend fun updatePreference(
    transform: (androidx.datastore.preferences.core.MutablePreferences) -> Unit
  ) {
    try {
      dataStore.edit(transform)
    } catch (e: IOException) {
      errorHandler.report(AppError.Unexpected("Failed to save preference.", e))
    }
  }
}
