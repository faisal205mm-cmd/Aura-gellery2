package com.example.ui.player

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.AudioTrackOption
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.SubtitleTrackOption
import com.example.domain.model.VideoQualityOption
import com.example.player.TrackInspector
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TrackSelectionSheet(
  audioTracks: List<AudioTrackOption>,
  subtitleTracks: List<SubtitleTrackOption>,
  videoQualities: List<VideoQualityOption>,
  subtitlesEnabled: Boolean,
  subtitleDelayMs: Long,
  hasManualAudioOverride: Boolean,
  hasManualVideoQualityOverride: Boolean,
  activeVideoBitrateKbps: Int,
  settings: PlaybackSettings,
  initialTab: Int = 0,
  onSelectAudioTrack: (AudioTrackOption) -> Unit,
  onResetAudioAuto: () -> Unit,
  onSelectVideoQuality: (VideoQualityOption) -> Unit,
  onResetVideoQualityToAuto: () -> Unit,
  onSetSubtitlesEnabled: (Boolean) -> Unit,
  onSelectSubtitleTrack: (SubtitleTrackOption) -> Unit,
  onPickExternalSubtitle: () -> Unit,
  onAdjustSubtitleDelayMs: (Long) -> Unit,
  onResetSubtitleDelay: () -> Unit,
  onSetSubtitleFontSize: (SubtitleFontSize) -> Unit,
  onSetSubtitleTextColor: (SubtitleTextColor) -> Unit,
  onSetSubtitleBackgroundStyle: (SubtitleBackgroundStyle) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .navigationBarsPadding()
          .padding(bottom = 16.dp)
          .testTag("track_selection_sheet")
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Tracks & Stream Quality",
          style = MaterialTheme.typography.titleLarge,
        )
        IconButton(
          onClick = onDismiss,
          modifier = Modifier.testTag("track_sheet_close_button"),
        ) {
          Icon(Icons.Rounded.Close, contentDescription = "Close track panel")
        }
      }

      Spacer(modifier = Modifier.height(8.dp))

      SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
      ) {
        SegmentedButton(
          selected = selectedTab == 0,
          onClick = { selectedTab = 0 },
          shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
          icon = {
            Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp))
          },
          modifier = Modifier.testTag("tracks_tab_subtitles"),
        ) {
          val subCount = subtitleTracks.count { it.isSupported }
          Text("Subs ($subCount)", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SegmentedButton(
          selected = selectedTab == 1,
          onClick = { selectedTab = 1 },
          shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
          icon = {
            Icon(Icons.Rounded.Audiotrack, contentDescription = null, modifier = Modifier.size(16.dp))
          },
          modifier = Modifier.testTag("tracks_tab_audio"),
        ) {
          val audioCount = audioTracks.count { it.isSupported }
          Text("Audio ($audioCount)", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SegmentedButton(
          selected = selectedTab == 2,
          onClick = { selectedTab = 2 },
          shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
          icon = {
            Icon(Icons.Rounded.HighQuality, contentDescription = null, modifier = Modifier.size(16.dp))
          },
          modifier = Modifier.testTag("tracks_tab_quality"),
        ) {
          val qualityCount = videoQualities.count { it.isSupported }
          Text("Quality ($qualityCount)", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }

      Spacer(modifier = Modifier.height(12.dp))

      LazyColumn(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (selectedTab == 0) {
          item(key = "sub_controls") {
            Surface(
              shape = MaterialTheme.shapes.large,
              tonalElevation = 2.dp,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(modifier = Modifier.fillMaxWidth()) {
                ListItem(
                  headlineContent = { Text("Enable Subtitles") },
                  supportingContent = {
                    Text(
                      if (subtitlesEnabled) "Captions are active when a track is selected"
                      else "All subtitle overlays hidden"
                    )
                  },
                  leadingContent = {
                    Icon(
                      if (subtitlesEnabled) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
                      contentDescription = null,
                    )
                  },
                  trailingContent = {
                    Switch(
                      checked = subtitlesEnabled,
                      onCheckedChange = onSetSubtitlesEnabled,
                      modifier = Modifier.testTag("sheet_subtitles_switch"),
                    )
                  },
                  colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text("External Subtitle File", style = MaterialTheme.typography.titleSmall)
                    Text(
                      text = "Supports SRT, WebVTT (.vtt), ASS/SSA, TTML via Storage Access Framework",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Spacer(modifier = Modifier.width(12.dp))
                  FilledTonalButton(
                    onClick = onPickExternalSubtitle,
                    modifier = Modifier.testTag("sheet_load_saf_subtitle_button"),
                  ) {
                    Icon(
                      Icons.Rounded.FileOpen,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Load File")
                  }
                }
              }
            }
          }

          item(key = "sub_tracks_header") {
            Text(
              text = "Detected Subtitle Tracks",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
          }

          item(key = "sub_off_option") {
            val isOff = !subtitlesEnabled
            TrackOptionCard(
              title = "Off (Disable Subtitles)",
              subtitle = "Turn off embedded and external text tracks",
              badge = null,
              isSelected = isOff,
              isSupported = true,
              onClick = { onSetSubtitlesEnabled(false) },
              tag = "subtitle_track_off",
            )
          }

          if (subtitleTracks.isEmpty()) {
            item(key = "sub_empty") {
              Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = "No embedded or matching folder subtitles detected. Use Load File to pick an .srt or .vtt subtitle.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(14.dp),
                )
              }
            }
          } else {
            items(
              count = subtitleTracks.size,
              key = { idx -> "sub_${subtitleTracks[idx].id}_$idx" },
            ) { idx ->
              val track = subtitleTracks[idx]
              val isSelected = subtitlesEnabled && track.isSelected
              val meta =
                buildList {
                  add(track.languageDisplay)
                  add(track.formatLabel)
                  add(track.origin.badgeLabel)
                  if (!track.isSupported) add("Unsupported format")
                }.joinToString(" • ")

              TrackOptionCard(
                title = track.title,
                subtitle = meta,
                badge = track.origin.badgeLabel,
                isSelected = isSelected,
                isSupported = track.isSupported,
                onClick = { onSelectSubtitleTrack(track) },
                tag = "subtitle_track_item_$idx",
              )
            }
          }

          item(key = "sub_sync_section") {
            val activeSub = subtitleTracks.firstOrNull { it.isSelected }
            val formattedDelay = formatDelaySeconds(subtitleDelayMs)
            Surface(
              shape = MaterialTheme.shapes.large,
              tonalElevation = 2.dp,
              modifier = Modifier.fillMaxWidth().testTag("subtitle_sync_card"),
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                      Icons.Rounded.Sync,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Subtitle Synchronization", style = MaterialTheme.typography.titleSmall)
                  }
                  Text(
                    text = formattedDelay,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.testTag("subtitle_delay_value"),
                  )
                }

                Text(
                  text =
                    when {
                      activeSub == null -> "Select or enable a subtitle track to adjust timing sync."
                      activeSub.supportsNegativeDelay ->
                        "Real-time ±10.0s sync active for external ${activeSub.formatLabel}."
                      else ->
                        "Positive delay (0.0s to +10.0s) supported for ${activeSub.formatLabel}. Load an external SRT/VTT file for negative advance."
                    },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedButton(
                    onClick = { onAdjustSubtitleDelayMs(-500L) },
                    enabled = subtitlesEnabled && (activeSub?.supportsNegativeDelay == true || subtitleDelayMs > 0L),
                    modifier = Modifier.testTag("subtitle_delay_minus_half"),
                  ) {
                    Text("-0.5s")
                  }
                  OutlinedButton(
                    onClick = { onAdjustSubtitleDelayMs(-100L) },
                    enabled = subtitlesEnabled && (activeSub?.supportsNegativeDelay == true || subtitleDelayMs > 0L),
                    modifier = Modifier.testTag("subtitle_delay_minus_tenth"),
                  ) {
                    Text("-0.1s")
                  }
                  FilledTonalButton(
                    onClick = onResetSubtitleDelay,
                    enabled = subtitleDelayMs != 0L,
                    modifier = Modifier.testTag("subtitle_delay_reset"),
                  ) {
                    Text("Reset")
                  }
                  OutlinedButton(
                    onClick = { onAdjustSubtitleDelayMs(100L) },
                    enabled = subtitlesEnabled,
                    modifier = Modifier.testTag("subtitle_delay_plus_tenth"),
                  ) {
                    Text("+0.1s")
                  }
                  OutlinedButton(
                    onClick = { onAdjustSubtitleDelayMs(500L) },
                    enabled = subtitlesEnabled,
                    modifier = Modifier.testTag("subtitle_delay_plus_half"),
                  ) {
                    Text("+0.5s")
                  }
                }
              }
            }
          }

          item(key = "sub_appearance_section") {
            Surface(
              shape = MaterialTheme.shapes.large,
              tonalElevation = 2.dp,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Text("Caption Style", style = MaterialTheme.typography.titleSmall)

                Text(
                  text = "Font Size",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SubtitleFontSize.entries.forEach { size ->
                    FilterChip(
                      selected = settings.subtitleFontSize == size,
                      onClick = { onSetSubtitleFontSize(size) },
                      label = { Text(size.label) },
                    )
                  }
                }

                Text(
                  text = "Text Color",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SubtitleTextColor.entries.forEach { colorOption ->
                    FilterChip(
                      selected = settings.subtitleTextColor == colorOption,
                      onClick = { onSetSubtitleTextColor(colorOption) },
                      leadingIcon = {
                        Box(
                          modifier =
                            Modifier.size(12.dp)
                              .clip(CircleShape)
                              .background(Color(colorOption.argb))
                        )
                      },
                      label = { Text(colorOption.label) },
                    )
                  }
                }

                Text(
                  text = "Background",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SubtitleBackgroundStyle.entries.forEach { bgStyle ->
                    FilterChip(
                      selected = settings.subtitleBackgroundStyle == bgStyle,
                      onClick = { onSetSubtitleBackgroundStyle(bgStyle) },
                      label = { Text(bgStyle.label) },
                    )
                  }
                }
              }
            }
          }
        } else if (selectedTab == 1) {
          if (hasManualAudioOverride && audioTracks.isNotEmpty()) {
            item(key = "audio_auto_reset") {
              OutlinedButton(
                onClick = onResetAudioAuto,
                modifier = Modifier.fillMaxWidth().testTag("audio_reset_auto_button"),
              ) {
                Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Reset to Preferred / Default Audio Track")
              }
            }
          }

          if (audioTracks.isEmpty()) {
            item(key = "audio_empty") {
              Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = "No playable audio tracks reported by Media3 for this video.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp),
                )
              }
            }
          } else {
            items(
              count = audioTracks.size,
              key = { idx -> "audio_${audioTracks[idx].id}" },
            ) { idx ->
              val track = audioTracks[idx]
              val details =
                buildList {
                  add(track.languageDisplay)
                  add(track.codecLabel)
                  if (track.channelLabel.isNotBlank()) add(track.channelLabel)
                  if (track.bitrateBps > 0) add("${track.bitrateBps / 1000} kbps")
                  if (!track.isSupported) add("Unsupported codec")
                }.joinToString(" • ")

              TrackOptionCard(
                title = track.title,
                subtitle = details,
                badge = track.codecLabel,
                isSelected = track.isSelected,
                isSupported = track.isSupported,
                onClick = { onSelectAudioTrack(track) },
                tag = "audio_track_item_$idx",
              )
            }
          }
        } else {
          item(key = "quality_auto_abr") {
            val activeQuality = videoQualities.firstOrNull { it.isSelected }
            val activeSummary =
              buildList {
                if (activeQuality != null && activeQuality.height > 0) add("${activeQuality.height}p")
                if (activeVideoBitrateKbps > 0) {
                  add(TrackInspector.formatBitrate(activeVideoBitrateKbps * 1000))
                }
              }.joinToString(" • ")
            val autoSubtitle =
              if (videoQualities.size > 1) {
                if (activeSummary.isNotBlank()) {
                  "Adaptive Bitrate (ABR) active • Playing $activeSummary"
                } else {
                  "Adaptive Bitrate automatically adjusts resolution to your connection speed"
                }
              } else {
                "Uses the stream's default video rendition automatically"
              }

            TrackOptionCard(
              title = "Auto (Adaptive Bitrate)",
              subtitle = autoSubtitle,
              badge = if (videoQualities.size > 1) "ABR" else null,
              isSelected = !hasManualVideoQualityOverride,
              isSupported = true,
              onClick = onResetVideoQualityToAuto,
              tag = "video_quality_auto",
            )
          }

          if (videoQualities.isEmpty()) {
            item(key = "quality_empty") {
              Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = "Video stream renditions will appear once the media manifest or container loads.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(16.dp),
                )
              }
            }
          } else {
            if (videoQualities.size == 1) {
              item(key = "quality_single_note") {
                Surface(
                  shape = MaterialTheme.shapes.medium,
                  color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.AutoAwesome,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.secondary,
                      modifier = Modifier.size(18.dp),
                    )
                    Text(
                      text = "This video offers a single fixed quality track. Multi-bitrate switching is available for adaptive HLS and DASH streams.",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }

            items(
              count = videoQualities.size,
              key = { idx -> "quality_${videoQualities[idx].id}" },
            ) { idx ->
              val quality = videoQualities[idx]
              val subtitleText =
                if (!quality.isSupported) "Unsupported on this device's hardware/software decoders"
                else quality.qualityLabel
              val badge =
                if (quality.bitrateBps > 0) TrackInspector.formatBitrate(quality.bitrateBps)
                else quality.codecLabel

              TrackOptionCard(
                title =
                  if (quality.height > 0) "${quality.height}p${if (quality.height >= 2160) " 4K" else if (quality.height >= 720) " HD" else ""}"
                  else quality.qualityLabel,
                subtitle = subtitleText,
                badge = badge.takeIf { it.isNotBlank() },
                isSelected = hasManualVideoQualityOverride && quality.isSelected,
                isSupported = quality.isSupported,
                onClick = { onSelectVideoQuality(quality) },
                tag = "video_quality_item_$idx",
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TrackOptionCard(
  title: String,
  subtitle: String,
  badge: String?,
  isSelected: Boolean,
  isSupported: Boolean,
  onClick: () -> Unit,
  tag: String,
) {
  val containerColor =
    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
  val border =
    if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
    else null

  Surface(
    shape = MaterialTheme.shapes.medium,
    color = containerColor,
    border = border,
    modifier =
      Modifier.fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .clickable(enabled = isSupported, onClick = onClick)
        .testTag(tag),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(
              fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color =
              if (isSupported) MaterialTheme.colorScheme.onSurface
              else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (!badge.isNullOrBlank()) {
            Surface(
              shape = CircleShape,
              color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
              Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
              )
            }
          }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color =
            if (isSupported) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }

      if (isSelected) {
        Icon(
          imageVector = Icons.Rounded.CheckCircle,
          contentDescription = "Selected track",
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(22.dp),
        )
      }
    }
  }
}

private fun formatDelaySeconds(delayMs: Long): String {
  if (delayMs == 0L) return "0.0s (Synced)"
  val seconds = delayMs / 1000.0
  val formatted = String.format(Locale.US, "%.1fs", seconds)
  return if (delayMs > 0L) "+$formatted" else formatted
}
