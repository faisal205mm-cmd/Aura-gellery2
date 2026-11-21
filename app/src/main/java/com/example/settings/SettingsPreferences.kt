package com.example.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

val Context.auraSettingsDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "aura_gallery_settings")

object SettingsKeys {
  val THEME_MODE = stringPreferencesKey("theme_mode")
  val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
  val DEFAULT_PLAYBACK_SPEED = floatPreferencesKey("default_playback_speed")
  val RESUME_PLAYBACK = booleanPreferencesKey("resume_playback")
  val AUTO_PLAY_NEXT = booleanPreferencesKey("auto_play_next")
  val BACKGROUND_AUDIO_PLAYBACK = booleanPreferencesKey("background_audio_playback")
  val AUTO_ENTER_PIP_ON_HOME = booleanPreferencesKey("auto_enter_pip_on_home")
  val DEFAULT_ASPECT_MODE = stringPreferencesKey("default_aspect_mode")
  val DOUBLE_TAP_SEEK_SECONDS = intPreferencesKey("double_tap_seek_seconds")
  val CONTROLS_AUTO_HIDE_SECONDS = intPreferencesKey("controls_auto_hide_seconds")
  val LIBRARY_LAYOUT_MODE = stringPreferencesKey("library_layout_mode")
  val DEFAULT_SORT_OPTION = stringPreferencesKey("default_sort_option")
  val GESTURE_CONTROLS_ENABLED = booleanPreferencesKey("gesture_controls_enabled")
  val GESTURE_SENSITIVITY = stringPreferencesKey("gesture_sensitivity")
  val LONG_PRESS_SPEED = floatPreferencesKey("long_press_speed")
  val REMEMBER_BRIGHTNESS = booleanPreferencesKey("remember_brightness")
  val PREFERRED_BRIGHTNESS = floatPreferencesKey("preferred_brightness")
  val SUBTITLES_ENABLED = booleanPreferencesKey("subtitles_enabled")
  val SUBTITLE_FONT_SIZE = stringPreferencesKey("subtitle_font_size")
  val SUBTITLE_TEXT_COLOR = stringPreferencesKey("subtitle_text_color")
  val SUBTITLE_BACKGROUND_STYLE = stringPreferencesKey("subtitle_background_style")
  val PREFERRED_AUDIO_LANGUAGE = stringPreferencesKey("preferred_audio_language")
  val PREFER_SOFTWARE_DECODER = booleanPreferencesKey("prefer_software_decoder")
}
