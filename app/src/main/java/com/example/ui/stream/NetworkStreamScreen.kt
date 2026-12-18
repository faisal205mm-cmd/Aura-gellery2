package com.example.ui.stream

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.VideoItem
import com.example.player.DeviceMemoryProfile
import com.example.player.NetworkStreamUrlValidator
import com.example.player.StreamUrlValidationResult
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.ConfirmDeleteDialog
import com.example.utils.Formatters

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NetworkStreamScreen(
  onNavigateBack: () -> Unit,
  onPlayStream: (videoId: String, useSoftwareDecoder: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  onOpenChannelOnHome: (channelId: String, firstVideoId: String?) -> Unit = { _, _ -> },
  viewModel: NetworkStreamViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var streamToDelete by remember { mutableStateOf<VideoItem?>(null) }
  val context = LocalContext.current
  val bufferLimitMb =
    remember(context) {
      DeviceMemoryProfile.fromContext(context).playerTargetBufferBytes / (1024 * 1024)
    }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Network Streaming",
              style = MaterialTheme.typography.headlineSmall,
            )
            Text(
              text = "YouTube, Facebook, HTTP, HTTPS, HLS & DASH",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier =
              Modifier.minimumInteractiveComponentSize().testTag("network_stream_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = "Navigate back",
            )
          }
        },
        colors =
          TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
          ),
      )
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
          Modifier.fillMaxSize()
            .widthIn(max = 760.dp)
            .testTag("network_recent_streams_list"),
      ) {
        item(key = "stream_url_input_card") {
          Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(18.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Text(
                text = "Open Stream URL",
                style = MaterialTheme.typography.titleMedium,
              )

              OutlinedTextField(
                value = uiState.urlInput,
                onValueChange = viewModel::onUrlChanged,
                label = { Text("Stream URL") },
                placeholder = { Text("https://youtube.com/@channel, website channel, or video URL") },
                leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                trailingIcon = {
                  if (uiState.urlInput.isNotEmpty()) {
                    IconButton(onClick = viewModel::clearUrl) {
                      Icon(Icons.Rounded.Clear, contentDescription = "Clear URL")
                    }
                  }
                },
                isError = uiState.inlineError != null,
                supportingText = {
                  val err = uiState.inlineError
                  if (err != null) {
                    Text(
                      text = err,
                      color = MaterialTheme.colorScheme.error,
                      modifier = Modifier.testTag("network_url_error"),
                    )
                  } else {
                    Text("Supports YouTube, Facebook videos/reels, website channels, MP4, MKV, HLS (.m3u8) & DASH (.mpd)")
                  }
                },
                singleLine = true,
                keyboardOptions =
                  KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                  ),
                modifier = Modifier.fillMaxWidth().testTag("network_url_input"),
              )

              when (val valid = uiState.validation) {
                is StreamUrlValidationResult.Valid -> {
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.testTag("network_protocol_badge_row"),
                  ) {
                    AssistChip(
                      onClick = {},
                      label = {
                        val abrNote =
                          if (valid.protocol.supportsAdaptiveBitrate) " • Adaptive Bitrate"
                          else " • Progressive"
                        Text("${valid.protocol.badge}$abrNote")
                      },
                      leadingIcon = {
                        Icon(
                          imageVector =
                            when {
                              valid.protocol.supportsAdaptiveBitrate -> Icons.Rounded.Tune
                              valid.isCleartextHttp -> Icons.Rounded.Http
                              else -> Icons.Rounded.Lock
                            },
                          contentDescription = null,
                          modifier = Modifier.size(16.dp),
                        )
                      },
                    )
                    if (valid.isCleartextHttp) {
                      AssistChip(
                        onClick = {},
                        label = { Text("Cleartext HTTP • ${valid.host}") },
                      )
                    } else {
                      AssistChip(
                        onClick = {},
                        label = { Text("TLS Secure • ${valid.host}") },
                      )
                    }
                  }
                }
                is StreamUrlValidationResult.Invalid,
                null -> Unit
              }

              OutlinedTextField(
                value = uiState.titleInput,
                onValueChange = viewModel::onTitleChanged,
                label = { Text("Display Title (optional)") },
                placeholder = { Text("Uses stream filename or host if blank") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions =
                  KeyboardActions(
                    onDone = {
                      val preferSw = uiState.useSoftwareDecoder
                      var firstVideoId: String? = null
                      viewModel.submitUrl(
                        onStreamReady = { videoId -> onPlayStream(videoId, preferSw) },
                        onChannelReady = { channelId -> onOpenChannelOnHome(channelId, firstVideoId) },
                        onChannelFirstVideoReady = { id -> firstVideoId = id },
                      )
                    }
                  ),
                modifier = Modifier.fillMaxWidth().testTag("network_title_input"),
              )

              Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .clickable {
                        viewModel.onUseSoftwareDecoderChanged(!uiState.useSoftwareDecoder)
                      }
                      .padding(horizontal = 14.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = "Software Decoder (SW)",
                      style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                      text = "FFmpeg + SW codecs for all video links",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                  Switch(
                    checked = uiState.useSoftwareDecoder,
                    onCheckedChange = viewModel::onUseSoftwareDecoderChanged,
                    modifier = Modifier.testTag("network_sw_decoder_switch"),
                  )
                }
              }

              Button(
                onClick = {
                  val preferSw = uiState.useSoftwareDecoder
                  var firstVideoId: String? = null
                  viewModel.submitUrl(
                    onStreamReady = { videoId -> onPlayStream(videoId, preferSw) },
                    onChannelReady = { channelId -> onOpenChannelOnHome(channelId, firstVideoId) },
                    onChannelFirstVideoReady = { id -> firstVideoId = id },
                  )
                },
                enabled = uiState.urlInput.isNotBlank() && !uiState.isSubmitting,
                modifier =
                  Modifier.fillMaxWidth().height(50.dp).testTag("network_play_now_button"),
              ) {
                if (uiState.isSubmitting) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("Preparing Stream…")
                } else {
                  Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    if (uiState.useSoftwareDecoder) "Play Stream (SW Decoder)"
                    else "Play Stream"
                  )
                }
              }
            }
          }
        }

        item(key = "stream_capabilities_strip") {
          Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "Media3 Streaming Engine Capabilities",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                ProtocolCapabilityBadge("YouTube Videos")
                ProtocolCapabilityBadge("Facebook Videos & Reels")
                ProtocolCapabilityBadge("Channels & Playlists")
                ProtocolCapabilityBadge("FFmpeg SW Decoder")
                ProtocolCapabilityBadge("HTTPS / TLS")
                ProtocolCapabilityBadge("HTTP")
                ProtocolCapabilityBadge("HLS (.m3u8)")
                ProtocolCapabilityBadge("DASH (.mpd)")
                ProtocolCapabilityBadge("ABR Auto Quality")
                ProtocolCapabilityBadge("Bounded ${bufferLimitMb}MB Buffer")
              }
            }
          }
        }

        item(key = "recent_streams_header") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Recently Played Network Streams",
              style = MaterialTheme.typography.titleMedium,
            )
            if (uiState.recentStreams.isNotEmpty()) {
              Text(
                text = "${uiState.recentStreams.size}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.secondary,
              )
            }
          }
        }

        if (uiState.recentStreams.isEmpty()) {
          item(key = "recent_streams_empty") {
            AuraEmptyState(
              icon = Icons.Rounded.RssFeed,
              title = "No Recent Network Streams",
              subtitle =
                "Paste a YouTube, Facebook, HTTP, HTTPS, HLS (.m3u8), or DASH (.mpd) link above to stream it directly with SW decoder.",
              modifier = Modifier.testTag("network_streams_empty_state"),
            )
          }
        } else {
          items(uiState.recentStreams, key = { it.id }) { stream ->
            RecentStreamCard(
              stream = stream,
              onPlay = { onPlayStream(stream.id, uiState.useSoftwareDecoder) },
              onRemove = { streamToDelete = stream },
            )
          }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
      }
    }
  }

  streamToDelete?.let { target ->
    ConfirmDeleteDialog(
      title = "Remove Saved Stream?",
      message = "Remove \"${target.title}\" and its saved playback progress from recent streams?",
      confirmLabel = "Remove",
      onDismiss = { streamToDelete = null },
      onConfirm = { viewModel.removeStream(target.id) },
    )
  }
}

@Composable
private fun ProtocolCapabilityBadge(label: String) {
  Surface(
    shape = CircleShape,
    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSecondaryContainer,
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
    )
  }
}

@Composable
private fun RecentStreamCard(
  stream: VideoItem,
  onPlay: () -> Unit,
  onRemove: () -> Unit,
) {
  val protocolBadge = NetworkStreamUrlValidator.detectProtocolBadge(stream.uri, stream.mimeType)
  Surface(
    shape = MaterialTheme.shapes.medium,
    tonalElevation = 1.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
    modifier =
      Modifier.fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onPlay)
        .testTag("network_stream_item_${stream.id}"),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.primaryContainer,
          modifier = Modifier.size(44.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = "Play ${stream.title}",
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
          }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = stream.title,
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            Surface(
              shape = CircleShape,
              color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
              Text(
                text = protocolBadge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
              )
            }
          }

          Text(
            text = stream.uri,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )

          val meta =
            buildList {
              stream.lastPlayedAtMs?.let { add("Played ${Formatters.formatRelativeTime(it)}") }
                ?: add("Saved")
              if (stream.durationMs > 0L) {
                add(Formatters.formatDuration(stream.durationMs))
              }
              if (stream.lastPlayedPositionMs > 1_500L && stream.durationMs > 0L) {
                add("Resume ${Formatters.formatDuration(stream.lastPlayedPositionMs)}")
              }
            }.joinToString(" • ")

          Text(
            text = meta,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
          )
        }

        IconButton(
          onClick = onRemove,
          modifier =
            Modifier.minimumInteractiveComponentSize()
              .testTag("network_stream_remove_${stream.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = "Remove saved stream",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      if (stream.progressFraction > 0.01f) {
        LinearProgressIndicator(
          progress = { stream.progressFraction },
          modifier = Modifier.fillMaxWidth().height(3.dp),
          color = MaterialTheme.colorScheme.secondary,
          trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
      }
    }
  }
}
