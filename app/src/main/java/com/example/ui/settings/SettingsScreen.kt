package com.example.ui.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import com.example.media.MediaPermissionHelper
import com.example.player.PipController
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  onOpenFavorites: () -> Unit = {},
  onOpenHistory: () -> Unit = {},
  onOpenPlaylists: () -> Unit = {},
  modifier: Modifier = Modifier,
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val aiConfigState by viewModel.aiConfigState.collectAsStateWithLifecycle()
  val aiFeedbackMessage by viewModel.aiFeedbackMessage.collectAsStateWithLifecycle()
  val aiFeedbackIsError by viewModel.aiFeedbackIsError.collectAsStateWithLifecycle()
  val ollamaModels by viewModel.ollamaModels.collectAsStateWithLifecycle()
  val isFetchingOllamaModels by viewModel.isFetchingOllamaModels.collectAsStateWithLifecycle()
  val isTestingAiConnection by viewModel.isTestingAiConnection.collectAsStateWithLifecycle()
  val historyCleared by viewModel.historyClearedBanner.collectAsStateWithLifecycle()
  val settingsReset by viewModel.settingsResetBanner.collectAsStateWithLifecycle()
  var showClearHistoryConfirm by remember { mutableStateOf(false) }
  var showResetSettingsConfirm by remember { mutableStateOf(false) }
  val context = LocalContext.current
  val pipSupported = remember(context) { PipController.isPipSupported(context) }
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = stringResource(R.string.nav_settings),
            style = MaterialTheme.typography.headlineSmall,
          )
        },
        colors =
          TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
          ),
      )
    },
  ) { innerPadding ->
    LazyColumn(
      contentPadding =
        PaddingValues(
          start = 16.dp,
          end = 16.dp,
          top = innerPadding.calculateTopPadding() + 8.dp,
          bottom = 96.dp,
        ),
      verticalArrangement = Arrangement.spacedBy(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.fillMaxSize().testTag("settings_list"),
    ) {
      item(key = "ai_api_keys_section") {
        AiApiSettingsSection(
          aiState = aiConfigState,
          feedbackMessage = aiFeedbackMessage,
          feedbackIsError = aiFeedbackIsError,
          ollamaModels = ollamaModels,
          isFetchingOllamaModels = isFetchingOllamaModels,
          isTestingConnection = isTestingAiConnection,
          onSelectActiveProvider = viewModel::selectActiveAiProvider,
          onSaveProviderConfig = viewModel::saveAiProviderConfig,
          onClearProviderKey = viewModel::clearAiProviderKey,
          onFetchOllamaModels = viewModel::fetchOllamaModels,
          onTestConnection = viewModel::testAiConnection,
          onDismissFeedback = viewModel::dismissAiFeedback,
        )
      }

      item(key = "appearance_section") {
        SettingsSectionCard(title = "Appearance & Theme") {
          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(
                imageVector = Icons.Outlined.Palette,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Theme Mode", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(modifier = Modifier.height(10.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
              ThemeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                  selected = settings.themeMode == mode,
                  onClick = { viewModel.setThemeMode(mode) },
                  shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                  modifier = Modifier.testTag("theme_mode_${mode.name}"),
                ) {
                  Text(
                    text =
                      when (mode) {
                        ThemeMode.SYSTEM -> "Auto"
                        ThemeMode.LIGHT -> "Light"
                        ThemeMode.DARK -> "Dark"
                      },
                    maxLines = 1,
                  )
                }
              }
            }
          }

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            ListItem(
              headlineContent = { Text("Material You Dynamic Color") },
              supportingContent = { Text("Adapt cinema accents to your wallpaper") },
              leadingContent = { Icon(Icons.Outlined.ColorLens, contentDescription = null) },
              trailingContent = {
                Switch(
                  checked = settings.dynamicColor,
                  onCheckedChange = viewModel::setDynamicColor,
                  modifier = Modifier.testTag("dynamic_color_switch"),
                )
              },
            )
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.ViewModule, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Library Layout", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
              LibraryLayoutMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                  selected = settings.libraryLayoutMode == mode,
                  onClick = { viewModel.setLibraryLayoutMode(mode) },
                  shape =
                    SegmentedButtonDefaults.itemShape(
                      index = index,
                      count = LibraryLayoutMode.entries.size,
                    ),
                  modifier = Modifier.testTag("library_layout_${mode.name}"),
                ) {
                  Text(if (mode == LibraryLayoutMode.GRID) "Grid View" else "List View")
                }
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Default Sort Order", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              VideoSortOption.entries.forEach { option ->
                FilterChip(
                  selected = settings.defaultSortOption == option,
                  onClick = { viewModel.setDefaultSortOption(option) },
                  label = { Text(option.label) },
                  modifier = Modifier.testTag("default_sort_${option.name}"),
                )
              }
            }
          }
        }
      }

      item(key = "playback_section") {
        SettingsSectionCard(title = "Media3 Playback") {
          ListItem(
            headlineContent = { Text("Resume Playback") },
            supportingContent = { Text("Continue videos from your last watched position") },
            leadingContent = { Icon(Icons.Outlined.Replay, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.resumePlayback,
                onCheckedChange = viewModel::setResumePlayback,
                modifier = Modifier.testTag("resume_playback_switch"),
              )
            },
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Auto-Play Next") },
            supportingContent = { Text("Queue subsequent library videos automatically") },
            leadingContent = { Icon(Icons.Outlined.PlayCircleOutline, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.autoPlayNext,
                onCheckedChange = viewModel::setAutoPlayNext,
                modifier = Modifier.testTag("autoplay_next_switch"),
              )
            },
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Background Audio") },
            supportingContent = { Text("Keep MediaSession audio and notification controls active") },
            leadingContent = { Icon(Icons.Outlined.Headphones, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.backgroundAudioPlayback,
                onCheckedChange = { enabled ->
                  if (
                    enabled &&
                      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                      !MediaPermissionHelper.hasNotificationPermission(context)
                  ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                  }
                  viewModel.setBackgroundAudioPlayback(enabled)
                },
                modifier = Modifier.testTag("background_audio_switch"),
              )
            },
          )
          if (pipSupported) {
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            ListItem(
              headlineContent = { Text("Auto Picture-in-Picture") },
              supportingContent = { Text("Minimize active video to a floating window when leaving player") },
              leadingContent = { Icon(Icons.Outlined.PictureInPictureAlt, contentDescription = null) },
              trailingContent = {
                Switch(
                  checked = settings.autoEnterPipOnHome,
                  onCheckedChange = viewModel::setAutoEnterPipOnHome,
                  modifier = Modifier.testTag("auto_pip_switch"),
                )
              },
            )
          }
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Use Software Decoder (FFmpeg)") },
            supportingContent = {
              Text("Decode video and audio with the bundled FFmpeg software decoder for maximum compatibility")
            },
            leadingContent = { Icon(Icons.Outlined.Tune, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.preferSoftwareDecoder,
                onCheckedChange = viewModel::setPreferSoftwareDecoder,
                modifier = Modifier.testTag("prefer_software_decoder_switch"),
              )
            },
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.Speed, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Default Playback Speed", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                FilterChip(
                  selected = settings.defaultPlaybackSpeed == speed,
                  onClick = { viewModel.setDefaultPlaybackSpeed(speed) },
                  label = { Text("${speed}x") },
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.AspectRatio, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Default Aspect Mode", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              AspectResizeMode.entries.forEach { mode ->
                FilterChip(
                  selected = settings.defaultAspectMode == mode,
                  onClick = { viewModel.setDefaultAspectMode(mode) },
                  label = { Text(mode.label) },
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.FastForward, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Double-Tap Seek Interval", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf(5, 10, 15, 30).forEach { seconds ->
                FilterChip(
                  selected = settings.doubleTapSeekSeconds == seconds,
                  onClick = { viewModel.setDoubleTapSeekSeconds(seconds) },
                  label = { Text("${seconds}s") },
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.Timer, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Player Controls Auto-Hide", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf(3, 4, 6, 8).forEach { seconds ->
                FilterChip(
                  selected = settings.controlsAutoHideSeconds == seconds,
                  onClick = { viewModel.setControlsAutoHideSeconds(seconds) },
                  label = { Text("${seconds}s") },
                  modifier = Modifier.testTag("controls_autohide_$seconds"),
                )
              }
            }
          }
        }
      }

      item(key = "gesture_section") {
        SettingsSectionCard(title = "Gesture Controls") {
          ListItem(
            headlineContent = { Text("Touch Gestures") },
            supportingContent = {
              Text("Left swipe: Brightness • Right swipe: Volume • Horizontal: Seek • Hold: Boost")
            },
            leadingContent = { Icon(Icons.Outlined.TouchApp, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.gestureControlsEnabled,
                onCheckedChange = viewModel::setGestureControlsEnabled,
                modifier = Modifier.testTag("gesture_controls_switch"),
              )
            },
          )

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.Tune, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Gesture Sensitivity", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
              GestureSensitivity.entries.forEachIndexed { index, sensitivity ->
                SegmentedButton(
                  selected = settings.gestureSensitivity == sensitivity,
                  onClick = { viewModel.setGestureSensitivity(sensitivity) },
                  enabled = settings.gestureControlsEnabled,
                  shape =
                    SegmentedButtonDefaults.itemShape(
                      index = index,
                      count = GestureSensitivity.entries.size,
                    ),
                  modifier = Modifier.testTag("gesture_sensitivity_${sensitivity.name}"),
                ) {
                  Text(text = sensitivity.label, maxLines = 1)
                }
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.FastForward, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Long-Press Boost Speed", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf(1.5f, 2.0f, 2.5f, 3.0f).forEach { speed ->
                FilterChip(
                  selected = settings.longPressSpeed == speed,
                  onClick = { viewModel.setLongPressSpeed(speed) },
                  enabled = settings.gestureControlsEnabled,
                  label = { Text("${speed}x") },
                  modifier = Modifier.testTag("long_press_speed_$speed"),
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          ListItem(
            headlineContent = { Text("Remember Player Brightness") },
            supportingContent = {
              val bText =
                if (settings.rememberBrightness && settings.preferredBrightness > 0f) {
                  "Saved level: ${(settings.preferredBrightness * 100f).roundToInt()}%"
                } else {
                  "Reuse your last vertical-swipe screen brightness in player"
                }
              Text(bText)
            },
            leadingContent = { Icon(Icons.Outlined.BrightnessMedium, contentDescription = null) },
            trailingContent = {
              Row(verticalAlignment = Alignment.CenterVertically) {
                if (settings.preferredBrightness > 0f) {
                  TextButton(onClick = viewModel::resetPreferredBrightness) {
                    Text("Auto")
                  }
                }
                Switch(
                  checked = settings.rememberBrightness,
                  onCheckedChange = viewModel::setRememberBrightness,
                  modifier = Modifier.testTag("remember_brightness_switch"),
                )
              }
            },
          )
        }
      }

      item(key = "subtitle_audio_section") {
        SettingsSectionCard(title = "Subtitles & Audio") {
          ListItem(
            headlineContent = { Text("Enable Subtitles") },
            supportingContent = { Text("Display embedded and external captions by default") },
            leadingContent = { Icon(Icons.Outlined.Subtitles, contentDescription = null) },
            trailingContent = {
              Switch(
                checked = settings.subtitlesEnabled,
                onCheckedChange = viewModel::setSubtitlesEnabled,
                modifier = Modifier.testTag("subtitles_enabled_switch"),
              )
            },
          )

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          // Live subtitle preview card
          Box(
            modifier =
              Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(Color(0xFF101218))
                .padding(vertical = 18.dp, horizontal = 12.dp),
            contentAlignment = Alignment.Center,
          ) {
            val previewBg =
              when (settings.subtitleBackgroundStyle) {
                SubtitleBackgroundStyle.NONE -> Color.Transparent
                SubtitleBackgroundStyle.TRANSLUCENT -> Color(0x99000000)
                SubtitleBackgroundStyle.SOLID_BLACK -> Color(0xE6000000)
                SubtitleBackgroundStyle.DROP_SHADOW -> Color.Transparent
              }
            val previewShadow =
              if (settings.subtitleBackgroundStyle == SubtitleBackgroundStyle.DROP_SHADOW) {
                Shadow(color = Color.Black, blurRadius = 6f)
              } else {
                null
              }
            Text(
              text = "Aura Gellery subtitle preview",
              color = Color(settings.subtitleTextColor.argb),
              fontSize = settings.subtitleFontSize.sp.sp,
              textAlign = TextAlign.Center,
              style = MaterialTheme.typography.bodyMedium.copy(shadow = previewShadow),
              modifier =
                Modifier.clip(MaterialTheme.shapes.small)
                  .background(previewBg)
                  .padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.FormatSize, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Subtitle Font Size", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SubtitleFontSize.entries.forEach { size ->
                FilterChip(
                  selected = settings.subtitleFontSize == size,
                  onClick = { viewModel.setSubtitleFontSize(size) },
                  label = { Text("${size.label} (${size.sp.toInt()}sp)") },
                  modifier = Modifier.testTag("subtitle_font_size_${size.name}"),
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.ColorLens, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Subtitle Color", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SubtitleTextColor.entries.forEach { colorOption ->
                FilterChip(
                  selected = settings.subtitleTextColor == colorOption,
                  onClick = { viewModel.setSubtitleTextColor(colorOption) },
                  label = { Text(colorOption.label) },
                  modifier = Modifier.testTag("subtitle_color_${colorOption.name}"),
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.Palette, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Subtitle Background", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SubtitleBackgroundStyle.entries.forEach { bgStyle ->
                FilterChip(
                  selected = settings.subtitleBackgroundStyle == bgStyle,
                  onClick = { viewModel.setSubtitleBackgroundStyle(bgStyle) },
                  label = { Text(bgStyle.label) },
                  modifier = Modifier.testTag("subtitle_bg_${bgStyle.name}"),
                )
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

          Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Outlined.Audiotrack, contentDescription = null)
              Spacer(modifier = Modifier.padding(6.dp))
              Text("Preferred Audio Language", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
            val langOptions =
              listOf(
                null to "Device Default",
                "en" to "English",
                "es" to "Spanish",
                "fr" to "French",
                "ja" to "Japanese",
                "hi" to "Hindi",
              )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              langOptions.forEach { (code, label) ->
                FilterChip(
                  selected = settings.preferredAudioLanguage == code,
                  onClick = { viewModel.setPreferredAudioLanguage(code) },
                  label = { Text(label) },
                  modifier = Modifier.testTag("preferred_audio_${code ?: "auto"}"),
                )
              }
            }
          }
        }
      }

      item(key = "collections_section") {
        SettingsSectionCard(title = "Library & Activity") {
          ListItem(
            headlineContent = { Text("Favorites") },
            supportingContent = { Text("View pinned and favorite videos") },
            leadingContent = { Icon(Icons.Outlined.FavoriteBorder, contentDescription = null) },
            trailingContent = {
              Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenFavorites).testTag("settings_favorites_row"),
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Watch History") },
            supportingContent = { Text("Browse recently played videos & progress") },
            leadingContent = { Icon(Icons.Outlined.History, contentDescription = null) },
            trailingContent = {
              Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenHistory).testTag("settings_history_row"),
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Playlists") },
            supportingContent = { Text("Manage custom video collections") },
            leadingContent = {
              Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = null)
            },
            trailingContent = {
              Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            },
            modifier = Modifier.clickable(onClick = onOpenPlaylists).testTag("settings_playlists_row"),
          )
        }
      }

      item(key = "performance_section") {
        val report = viewModel.capabilityReport
        SettingsSectionCard(title = "Hardware & Performance") {
          ListItem(
            headlineContent = { Text("Adaptive Memory Tuning") },
            supportingContent = { Text(report.memoryProfile.tierLabel) },
            leadingContent = { Icon(Icons.Outlined.Memory, contentDescription = null) },
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Verified Playback Resolutions") },
            supportingContent = {
              Text("${report.compactSummary}\n${report.fourKReason}")
            },
            leadingContent = { Icon(Icons.Outlined.Speed, contentDescription = null) },
            modifier = Modifier.testTag("settings_codec_capability_row"),
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          val swSummary = remember {
            com.example.player.AuraMediaCodecSelector.bundledSoftwareDecoderSummary()
          }
          ListItem(
            headlineContent = { Text("Bundled Software Decoder (FFmpeg)") },
            supportingContent = { Text(swSummary) },
            leadingContent = { Icon(Icons.Outlined.Tune, contentDescription = null) },
            modifier = Modifier.testTag("settings_sw_decoder_row"),
          )
        }
      }

      item(key = "storage_section") {
        SettingsSectionCard(title = "Library & Privacy") {
          ListItem(
            headlineContent = { Text("Clear Watch History") },
            supportingContent = {
              Text(
                if (historyCleared) "Watch progress reset across all videos"
                else "Reset saved resume positions and watch timestamps"
              )
            },
            leadingContent = { Icon(Icons.Outlined.History, contentDescription = null) },
            trailingContent = {
              TextButton(
                onClick = { showClearHistoryConfirm = true },
                modifier = Modifier.testTag("clear_history_button"),
              ) {
                Text("Reset")
              }
            },
          )
          HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
          ListItem(
            headlineContent = { Text("Reset Preferences & Folder Options") },
            supportingContent = {
              Text(
                if (settingsReset) "All settings restored to factory defaults"
                else "Restore theme, gesture, subtitle, brightness, and folder preferences"
              )
            },
            leadingContent = { Icon(Icons.Outlined.Restore, contentDescription = null) },
            trailingContent = {
              TextButton(
                onClick = { showResetSettingsConfirm = true },
                modifier = Modifier.testTag("reset_settings_button"),
              ) {
                Text("Restore")
              }
            },
          )
        }
      }
    }
  }

  if (showClearHistoryConfirm) {
    AlertDialog(
      onDismissRequest = { showClearHistoryConfirm = false },
      title = { Text("Reset Watch History?") },
      text = {
        Text("All saved playback resume timestamps will be cleared. Your imported videos and playlists will remain untouched.")
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.clearWatchHistory()
            showClearHistoryConfirm = false
          }
        ) {
          Text("Reset")
        }
      },
      dismissButton = {
        TextButton(onClick = { showClearHistoryConfirm = false }) { Text("Cancel") }
      },
    )
  }

  if (showResetSettingsConfirm) {
    AlertDialog(
      onDismissRequest = { showResetSettingsConfirm = false },
      title = { Text("Restore Default Preferences?") },
      text = {
        Text("This resets theme, layout, sorting, gesture, brightness, subtitle, audio, and folder preferences to defaults. Your videos and playlists remain intact.")
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.resetAllSettingsToDefaults()
            showResetSettingsConfirm = false
          }
        ) {
          Text("Restore")
        }
      },
      dismissButton = {
        TextButton(onClick = { showResetSettingsConfirm = false }) { Text("Cancel") }
      },
    )
  }
}

@Composable
private fun SettingsSectionCard(
  title: String,
  content: @Composable () -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp)) {
    Text(
      text = title,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
    )
    Surface(
      shape = MaterialTheme.shapes.large,
      tonalElevation = 2.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) { content() }
    }
  }
}
