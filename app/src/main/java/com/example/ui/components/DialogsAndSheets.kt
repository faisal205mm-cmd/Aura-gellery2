package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.player.PlaybackErrorClassifier
import com.example.player.VideoRenderDiagnostics
import com.example.player.VideoSurfaceMode
import com.example.utils.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSourceSheet(
  onDismiss: () -> Unit,
  onPickFromGallery: () -> Unit,
  onBrowseFiles: () -> Unit,
  onAddStreamUrl: () -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
      Text(
        text = "Add Videos to Aura Gellery",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
      )
      ListItem(
        headlineContent = { Text("Pick from Device Gallery") },
        supportingContent = { Text("Uses zero-permission Android Photo Picker") },
        leadingContent = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
        modifier =
          Modifier.clickable {
              onDismiss()
              onPickFromGallery()
            }
            .testTag("sheet_pick_gallery"),
      )
      ListItem(
        headlineContent = { Text("Browse Folders & Files") },
        supportingContent = { Text("Open MP4, MKV, WebM, MOV via Storage Access Framework") },
        leadingContent = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
        modifier =
          Modifier.clickable {
              onDismiss()
              onBrowseFiles()
            }
            .testTag("sheet_browse_files"),
      )
      ListItem(
        headlineContent = { Text("Add Network Stream URL") },
        supportingContent = { Text("Play HTTPS, MP4, or HLS (.m3u8) streams") },
        leadingContent = { Icon(Icons.Rounded.Link, contentDescription = null) },
        modifier =
          Modifier.clickable {
              onDismiss()
              onAddStreamUrl()
            }
            .testTag("sheet_add_stream"),
      )
    }
  }
}

@Composable
fun AddStreamUrlDialog(
  onDismiss: () -> Unit,
  onConfirm: (url: String, title: String?) -> Unit,
) {
  var url by remember { mutableStateOf("") }
  var title by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add Video Stream") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text("Stream URL (https:// or .m3u8)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("stream_url_input"),
        )
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text("Display Title (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("stream_title_input"),
        )
      }
    },
    confirmButton = {
      TextButton(
        onClick = { onConfirm(url, title.takeIf { it.isNotBlank() }) },
        enabled = url.isNotBlank(),
        modifier = Modifier.testTag("confirm_stream_button"),
      ) {
        Text("Add Stream")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
fun RenameVideoDialog(
  initialTitle: String,
  onDismiss: () -> Unit,
  onConfirm: (String) -> Unit,
) {
  var title by remember(initialTitle) { mutableStateOf(initialTitle) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Rename Video") },
    text = {
      OutlinedTextField(
        value = title,
        onValueChange = { title = it },
        label = { Text("Video Title") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("rename_video_input"),
      )
    },
    confirmButton = {
      TextButton(
        onClick = { onConfirm(title) },
        enabled = title.isNotBlank(),
        modifier = Modifier.testTag("confirm_rename_button"),
      ) {
        Text("Save")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoInfoSheet(
  video: VideoItem,
  onDismiss: () -> Unit,
  activeDecoderName: String? = null,
  isHardwareDecoder: Boolean = true,
  videoCodecMime: String? = null,
  videoCodecFourCc: String? = null,
  droppedFramesCount: Int = 0,
  firstFrameLatencyMs: Long = 0L,
  videoDiagnostics: VideoRenderDiagnostics? = null,
  onSwitchSurfaceMode: ((VideoSurfaceMode) -> Unit)? = null,
  preferSoftwareDecoder: Boolean = true,
  onToggleSoftwareDecoder: ((Boolean) -> Unit)? = null,
) {
  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(text = video.title, style = MaterialTheme.typography.titleLarge)
      HorizontalDivider()
      InfoRow("Source", video.folderName)
      InfoRow("Resolution", Formatters.formatResolutionDetail(video.width, video.height))
      InfoRow("Duration", Formatters.formatDuration(video.durationMs))
      InfoRow("File Size", Formatters.formatFileSize(video.sizeBytes))
      InfoRow("MIME Type", video.mimeType)
      if (!videoCodecMime.isNullOrBlank()) {
        InfoRow("Video Codec", PlaybackErrorClassifier.formatCodecLabel(videoCodecMime, videoCodecFourCc))
      }
      if (!activeDecoderName.isNullOrBlank()) {
        val mode =
          when {
            isHardwareDecoder -> "Hardware"
            com.example.player.AuraMediaCodecSelector.isFfmpegDecoderName(activeDecoderName) ->
              "Software (FFmpeg)"
            else -> "Software Fallback"
          }
        InfoRow("Decoder", "$mode ($activeDecoderName)")
      }
      if (videoDiagnostics != null) {
        val surfaceDims =
          if (videoDiagnostics.surfaceWidth > 0 && videoDiagnostics.surfaceHeight > 0) {
            " (${videoDiagnostics.surfaceWidth}×${videoDiagnostics.surfaceHeight})"
          } else {
            ""
          }
        InfoRow("Render Surface", "${videoDiagnostics.surfaceMode.label}$surfaceDims")
        InfoRow("Render Health", "${videoDiagnostics.diagnosis.code}: ${videoDiagnostics.diagnosis.summary}")
      }
      if (firstFrameLatencyMs > 0L) {
        InfoRow("Startup Latency", "${firstFrameLatencyMs} ms")
      }
      if (droppedFramesCount > 0) {
        InfoRow("Dropped Frames", "$droppedFramesCount frames")
      }
      InfoRow("Location", video.uri)
      if (onToggleSoftwareDecoder != null) {
        OutlinedButton(
          onClick = { onToggleSoftwareDecoder(!preferSoftwareDecoder) },
          modifier = Modifier.fillMaxWidth().testTag("switch_decoder_mode_button"),
        ) {
          Text(
            if (preferSoftwareDecoder) "Switch Decoder to Hardware Preferred (HW)"
            else "Switch Decoder to Software (FFmpeg SW)"
          )
        }
      }
      if (videoDiagnostics != null && onSwitchSurfaceMode != null) {
        val altMode =
          if (videoDiagnostics.surfaceMode == VideoSurfaceMode.SURFACE_VIEW) {
            VideoSurfaceMode.TEXTURE_VIEW
          } else {
            VideoSurfaceMode.SURFACE_VIEW
          }
        OutlinedButton(
          onClick = { onSwitchSurfaceMode(altMode) },
          modifier = Modifier.fillMaxWidth().testTag("switch_surface_mode_button"),
        ) {
          Text("Switch Video Surface to ${altMode.label}")
        }
      }
    }
  }
}

@Composable
private fun InfoRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.Top,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.weight(0.35f),
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.weight(0.65f),
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
  playlists: List<VideoPlaylist>,
  onDismiss: () -> Unit,
  onSelectPlaylist: (Long) -> Unit,
  onCreateAndAdd: (String) -> Unit,
) {
  var newPlaylistName by remember { mutableStateOf("") }

  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)
    ) {
      Text(
        text = "Add to Playlist",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 4.dp),
      )
      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = newPlaylistName,
          onValueChange = { newPlaylistName = it },
          label = { Text("New playlist name") },
          singleLine = true,
          modifier = Modifier.weight(1f),
        )
        TextButton(
          onClick = {
            if (newPlaylistName.isNotBlank()) {
              onCreateAndAdd(newPlaylistName)
              onDismiss()
            }
          },
          enabled = newPlaylistName.isNotBlank(),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Text("Create")
        }
      }

      Spacer(modifier = Modifier.height(12.dp))
      if (playlists.isNotEmpty()) {
        HorizontalDivider()
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
          items(playlists, key = { it.id }) { playlist ->
            ListItem(
              headlineContent = { Text(playlist.name) },
              supportingContent = { Text("${playlist.videoCount} videos") },
              leadingContent = {
                Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = null)
              },
              modifier =
                Modifier.clickable {
                  onSelectPlaylist(playlist.id)
                  onDismiss()
                },
            )
          }
        }
      }
    }
  }
}

@Composable
fun ConfirmDeleteDialog(
  title: String,
  message: String,
  confirmLabel: String = "Delete",
  onDismiss: () -> Unit,
  onConfirm: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(message) },
    confirmButton = {
      TextButton(
        onClick = {
          onConfirm()
          onDismiss()
        },
        modifier = Modifier.testTag("confirm_delete_dialog_button"),
      ) {
        Text(
          text = confirmLabel,
          color = MaterialTheme.colorScheme.error,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("cancel_delete_dialog_button"),
      ) {
        Text("Cancel")
      }
    },
  )
}

