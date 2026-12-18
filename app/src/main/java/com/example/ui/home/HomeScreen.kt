package com.example.ui.home

import android.graphics.Color as AndroidColor
import android.util.TypedValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import coil.compose.AsyncImage
import com.example.R
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.VideoSourceType
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel
import com.example.media.StreamDownloadStatus
import com.example.player.AuraPlayerManager
import com.example.player.ChannelFeed
import com.example.player.ChannelVideoItem
import com.example.player.DecoderMode
import com.example.player.PlaybackErrorClassifier
import com.example.player.VideoSurfaceMode
import com.example.player.YouTubeUrlParser
import com.example.ui.HomePlaybackRequest
import com.example.ui.player.AuraVideoPlayerSurface
import com.example.ui.player.AuraYouTubePlayerView
import com.example.ui.player.openExternalYouTubeUrl
import com.example.ui.theme.CinemaHudScrim
import com.example.ui.theme.CinemaPlayerBackdrop
import com.example.utils.Formatters
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun HomeScreen(
  playbackRequest: HomePlaybackRequest?,
  playerManager: AuraPlayerManager,
  onClearPlaybackRequest: () -> Unit,
  onOpenFolders: () -> Unit,
  onOpenFullscreen: (videoId: String, playlistId: Long?) -> Unit,
  onMediaPermissionGranted: () -> Unit,
  onOpenSettings: () -> Unit = {},
  modifier: Modifier = Modifier,
  viewModel: HomeViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val activePlayer by playerManager.playerFlow.collectAsStateWithLifecycle()
  val subtitleCues by viewModel.subtitleCues.collectAsStateWithLifecycle()
  val playback = uiState.playback
  val ytState = uiState.youTubePlayback
  val isYouTubeMode = ytState != null
  val context = LocalContext.current

  var controlsVisible by remember { mutableStateOf(true) }

  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
      viewModel.onPermissionsUpdated()
      onMediaPermissionGranted()
    }

  LaunchedEffect(playbackRequest?.requestId) {
    val request = playbackRequest ?: return@LaunchedEffect
    controlsVisible = true
    viewModel.loadVideoForHome(request)
    onClearPlaybackRequest()
  }

  LifecycleEventEffect(Lifecycle.Event.ON_START) {
    viewModel.onHomeForegrounded()
  }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    viewModel.onHomePausedOrHidden()
  }

  LaunchedEffect(controlsVisible, playback.isPlaying, uiState.activeVideo?.id) {
    if (controlsVisible && playback.isPlaying && uiState.activeVideo != null) {
      delay(3_500L)
      controlsVisible = false
    }
  }

  LaunchedEffect(uiState.subtitleFeedbackMessage) {
    if (uiState.subtitleFeedbackMessage != null) {
      delay(3_200L)
      viewModel.dismissSubtitleFeedback()
    }
  }

  // Controlled SurfaceView -> TextureView -> compatible SW fallback if audio advances with black screen
  LaunchedEffect(
    playback.currentVideo?.id,
    playback.isPlaying,
    playback.surfaceMode,
    playback.videoDiagnostics.firstFrameRendered,
    playback.videoDiagnostics.totalVideoTrackCount,
    playback.videoDiagnostics.surfaceAttached,
    playback.playerError,
  ) {
    if (
      uiState.activeVideo != null &&
        playback.playerError == null &&
        playback.isPlaying &&
        !playback.videoDiagnostics.firstFrameRendered &&
        playback.videoDiagnostics.totalVideoTrackCount > 0 &&
        playback.videoDiagnostics.surfaceAttached
    ) {
      if (playback.surfaceMode == VideoSurfaceMode.SURFACE_VIEW) {
        delay(1_800L)
        viewModel.switchToTextureViewFallback(
          "No first frame rendered on SurfaceView after 1.8s of active playback"
        )
      } else if (
        playback.surfaceMode == VideoSurfaceMode.TEXTURE_VIEW &&
          playback.isHardwareDecoder &&
          playback.videoDiagnostics.decoderInitialized
      ) {
        delay(2_200L)
        val snapshot = playerManager.state.value
        if (
          snapshot.isPlaying &&
            !snapshot.videoDiagnostics.firstFrameRendered &&
            snapshot.isHardwareDecoder &&
            snapshot.playerError == null
        ) {
          viewModel.tryAutoSoftwareFallbackOnBlackFrames()
        }
      }
    }
  }

  val activeVideo = uiState.activeVideo
  val channelFeed = uiState.channelFeed
  if (activeVideo == null) {
    if (channelFeed != null) {
      HomeChannelBrowserScreen(
        feed = channelFeed,
        isSyncing = uiState.isSyncingMediaStore,
        onPlayVideo = { channelVideo ->
          controlsVisible = true
          viewModel.playChannelVideo(channelVideo)
        },
        onCloseChannel = viewModel::clearChannelFeed,
        modifier = modifier,
      )
    } else {
      ClearedHomeEmptyState(
        permissionLevel = uiState.permissionLevel,
        isSyncing = uiState.isSyncingMediaStore,
        onRequestPermission = {
          permissionLauncher.launch(MediaPermissionHelper.requiredPermissions())
        },
        onOpenFolders = onOpenFolders,
        modifier = modifier,
      )
    }
    return
  }

  val resizeMode =
    when (playback.aspectMode) {
      AspectResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
      AspectResizeMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
      AspectResizeMode.ZOOM,
      AspectResizeMode.RATIO_16_9,
      AspectResizeMode.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }

  BoxWithConstraints(
    modifier =
      modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .statusBarsPadding()
        .testTag("home_watch_root")
  ) {
    val maxPlayerHeight = (maxHeight * 0.42f).coerceIn(190.dp, 340.dp)

    Column(modifier = Modifier.fillMaxSize()) {
      if (uiState.isSyncingMediaStore) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
      }

      // Inline YouTube-style Video Player Area
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .heightIn(min = 180.dp, max = maxPlayerHeight)
            .aspectRatio(16f / 9f, matchHeightConstraintsFirst = false)
            .background(CinemaPlayerBackdrop)
            .then(
              if (!isYouTubeMode) {
                Modifier.clickable(
                  interactionSource = remember { MutableInteractionSource() },
                  indication = null,
                ) {
                  controlsVisible = !controlsVisible
                }
              } else {
                Modifier
              }
            )
            .testTag("home_video_container"),
        contentAlignment = Alignment.Center,
      ) {
        if (ytState != null) {
          AuraYouTubePlayerView(
            videoRef = ytState.videoRef,
            fallbackToMobileWeb = ytState.fallbackToMobileWeb,
            reloadToken = ytState.reloadToken,
            modifier = Modifier.fillMaxSize(),
            onReady = viewModel::onYouTubeReady,
            onStateChanged = viewModel::onYouTubeStateChanged,
            onProgress = viewModel::onYouTubeProgress,
            onEmbedError = viewModel::onYouTubeEmbedError,
            onWebError = viewModel::onYouTubeWebError,
          )
        } else {
          AuraVideoPlayerSurface(
            player = activePlayer,
            surfaceMode = playback.surfaceMode,
            resizeMode = resizeMode,
            modifier = Modifier.fillMaxSize(),
            onSurfaceStateChanged = { attached, width, height, mode, reason ->
              viewModel.reportVideoSurfaceState(
                attached = attached,
                width = width,
                height = height,
                mode = mode,
                reason = reason,
              )
            },
          )
        }

        if (!isYouTubeMode && playback.subtitlesEnabled) {
          val captionStyle = remember(uiState.settings) { toHomeCaptionStyleCompat(uiState.settings) }
          val fontSizeSp = (uiState.settings.subtitleFontSize.sp * 0.85f).coerceAtLeast(12f)
          AndroidView(
            factory = { ctx ->
              SubtitleView(ctx).apply {
                isClickable = false
                isFocusable = false
                setApplyEmbeddedStyles(false)
                setApplyEmbeddedFontSizes(false)
              }
            },
            update = { subtitleView ->
              subtitleView.setStyle(captionStyle)
              subtitleView.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
              subtitleView.setBottomPaddingFraction(if (controlsVisible) 0.16f else 0.06f)
              subtitleView.setCues(subtitleCues)
            },
            modifier = Modifier.fillMaxSize().testTag("home_player_subtitle_view"),
          )
        }

        val isBufferingNow =
          if (ytState != null) ytState.isBuffering && !ytState.isReady && ytState.errorMessage == null
          else uiState.isLoadingSource || (playback.isBuffering && playback.playerError == null)
        if (isBufferingNow) {
          CircularProgressIndicator(
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(32.dp),
          )
        }

        if (ytState != null && ytState.errorMessage != null) {
          Surface(
            modifier = Modifier.padding(12.dp).testTag("home_player_error_card"),
            shape = MaterialTheme.shapes.medium,
            color = Color(0xEC151520),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "YouTube Playback Notice",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
              )
              Text(
                text = ytState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                  onClick = viewModel::switchYouTubeToMobileWeb,
                  modifier = Modifier.heightIn(min = 48.dp),
                ) {
                  Text(if (ytState.fallbackToMobileWeb) "IFrame" else "Web Mode")
                }
                Button(
                  onClick = viewModel::retryYouTubePlayback,
                  modifier = Modifier.heightIn(min = 48.dp),
                ) {
                  Text("Retry")
                }
                FilledTonalButton(
                  onClick = { openExternalYouTubeUrl(context, ytState.videoRef.canonicalWatchUrl) },
                  modifier = Modifier.heightIn(min = 48.dp),
                ) {
                  Text("YouTube")
                }
              }
            }
          }
        }

        if (ytState != null) {
          Row(
            modifier =
              Modifier.align(Alignment.TopEnd)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.56f), shape = CircleShape)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            IconButton(
              onClick = viewModel::switchYouTubeToMobileWeb,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_youtube_web_mode_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = "Toggle Web Mode",
                tint = if (ytState.fallbackToMobileWeb) MaterialTheme.colorScheme.secondary else Color.White,
              )
            }
            IconButton(
              onClick = { openExternalYouTubeUrl(context, ytState.videoRef.canonicalWatchUrl) },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_youtube_external_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = "Open in YouTube",
                tint = Color.White,
              )
            }
            IconButton(
              onClick = {
                val targetId = activeVideo.id
                viewModel.closeActiveVideo()
                onOpenFullscreen(targetId, null)
              },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_player_fullscreen_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Fullscreen,
                contentDescription = stringResource(R.string.action_fullscreen),
                tint = Color.White,
              )
            }
            IconButton(
              onClick = viewModel::closeActiveVideo,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_player_close_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.action_close_player),
                tint = Color.White,
              )
            }
          }
        }

        val playerError = playback.playerError
        if (!isYouTubeMode && !uiState.isLoadingSource && playerError != null) {
          Surface(
            modifier = Modifier.padding(12.dp).testTag("home_player_error_card"),
            shape = MaterialTheme.shapes.medium,
            color = Color(0xEC151520),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ErrorOutline,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.error,
                )
                Text(
                  text = playback.errorTitle ?: "Playback Error",
                  style = MaterialTheme.typography.titleSmall,
                  color = Color.White,
                )
              }
              Text(
                text = playerError.message,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playback.canRetryWithSoftwareDecoder) {
                  FilledTonalButton(
                    onClick = viewModel::retryWithSoftwareDecoder,
                    modifier = Modifier.heightIn(min = 48.dp),
                  ) {
                    Text("SW Decoder")
                  }
                }
                Button(
                  onClick = viewModel::retry,
                  modifier = Modifier.heightIn(min = 48.dp),
                ) {
                  Text("Retry")
                }
                FilledTonalButton(
                  onClick = viewModel::closeActiveVideo,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_player_error_close_button"),
                ) {
                  Text("Close")
                }
              }
              if (YouTubeUrlParser.isYouTubeUrl(activeVideo.uri)) {
                FilledTonalButton(
                  onClick = viewModel::openYouTubeWebFallback,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_youtube_web_fallback_button"),
                ) {
                  Text("Web Fallback")
                }
              }
            }
          }
        }

        // Compact inline player HUD
        androidx.compose.animation.AnimatedVisibility(
          visible = !isYouTubeMode && controlsVisible && playback.playerError == null,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.fillMaxSize(),
        ) {
          Box(
            modifier =
              Modifier.fillMaxSize()
                .background(
                  Brush.verticalGradient(
                    colors =
                      listOf(
                        Color.Black.copy(alpha = 0.68f),
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.78f),
                      )
                  )
                )
                .padding(horizontal = 8.dp, vertical = 4.dp)
          ) {
            Row(
              modifier = Modifier.align(Alignment.TopEnd),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              IconButton(
                onClick = { onOpenFullscreen(activeVideo.id, playback.currentVideo?.let { null }) },
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("home_player_fullscreen_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Fullscreen,
                  contentDescription = stringResource(R.string.action_fullscreen),
                  tint = Color.White,
                )
              }
              IconButton(
                onClick = viewModel::closeActiveVideo,
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("home_player_close_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.action_close_player),
                  tint = Color.White,
                )
              }
            }

            Row(
              modifier = Modifier.align(Alignment.Center),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
              IconButton(
                onClick = viewModel::seekBackward,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("home_player_rewind"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Replay10,
                  contentDescription = "Rewind 10 seconds",
                  tint = Color.White,
                  modifier = Modifier.size(30.dp),
                )
              }
              Surface(
                shape = CircleShape,
                color = CinemaHudScrim,
                modifier = Modifier.size(52.dp),
              ) {
                IconButton(
                  onClick = viewModel::togglePlayPause,
                  modifier = Modifier.fillMaxSize().testTag("home_player_play_pause"),
                ) {
                  Icon(
                    imageVector =
                      if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playback.isPlaying) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp),
                  )
                }
              }
              IconButton(
                onClick = viewModel::seekForward,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("home_player_forward"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Forward10,
                  contentDescription = "Forward 10 seconds",
                  tint = Color.White,
                  modifier = Modifier.size(30.dp),
                )
              }
            }

            Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
              var draggingFraction by remember { mutableFloatStateOf(0f) }
              var isDragging by remember { mutableStateOf(false) }
              val totalMs = playback.durationMs.coerceAtLeast(0L)
              val progress =
                if (totalMs > 0L) (playback.currentPositionMs.toFloat() / totalMs).coerceIn(0f, 1f)
                else 0f
              val sliderValue = if (isDragging) draggingFraction else progress
              val displayPosMs =
                if (isDragging && totalMs > 0L) (draggingFraction * totalMs).toLong()
                else playback.currentPositionMs

              Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = Formatters.formatDuration(displayPosMs),
                  style = MaterialTheme.typography.labelSmall,
                  color = Color.White,
                )
                Text(
                  text =
                    if (totalMs > 0L) Formatters.formatDuration(totalMs)
                    else if (playback.isCurrentItemLive) "LIVE" else "--:--",
                  style = MaterialTheme.typography.labelSmall,
                  color = Color.White.copy(alpha = 0.85f),
                )
              }

              Slider(
                value = sliderValue,
                enabled = totalMs > 0L,
                onValueChange = { fraction ->
                  isDragging = true
                  draggingFraction = fraction
                },
                onValueChangeFinished = {
                  if (totalMs > 0L) {
                    viewModel.seekTo((draggingFraction * totalMs).toLong())
                  }
                  isDragging = false
                },
                colors =
                  SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                  ),
                modifier = Modifier.fillMaxWidth().height(28.dp).testTag("home_player_slider"),
              )
            }
          }
        }
      }

      // Details + Ask Gemini + Gallery Download + Mini Gemini Chat + Channel Video Queue
      val detailsListState = rememberLazyListState()
      LaunchedEffect(uiState.isGeminiOpen, uiState.geminiMessages.size, uiState.geminiError) {
        if (uiState.isGeminiOpen) {
          detailsListState.animateScrollToItem(1)
        }
      }

      LazyColumn(
        state = detailsListState,
        modifier = Modifier.fillMaxWidth().weight(1f).imePadding().testTag("home_inline_channel_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item(key = "video_details") {
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = ytState?.resolvedTitle ?: activeVideo.title,
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
              color = MaterialTheme.colorScheme.onBackground,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("home_active_video_title"),
            )

            val resBadge =
              if (isYouTubeMode) null
              else Formatters.formatResolutionBadge(playback.videoWidth, playback.videoHeight)
            val codecBadge =
              if (isYouTubeMode) null
              else playback.videoCodecMime?.let {
                PlaybackErrorClassifier.formatCodecLabel(it, playback.videoCodecFourCc)
              }
            val decoderBadge =
              if (isYouTubeMode) {
                if (ytState?.fallbackToMobileWeb == true) "YouTube Web" else "YouTube IFrame"
              } else if (playback.activeDecoderName != null) {
                if (playback.decoderMode == DecoderMode.SOFTWARE_FALLBACK) "SW Decoder" else "HW Decoder"
              } else null
            val metaLine =
              listOfNotNull(
                activeVideo.folderName,
                resBadge,
                codecBadge,
                decoderBadge,
              ).joinToString(" • ")
            if (metaLine.isNotEmpty()) {
              Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }

        item(key = "actions_and_gemini") {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val geminiButtonContainer =
              if (uiState.isGeminiOpen) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.primaryContainer
            val geminiButtonContent =
              if (uiState.isGeminiOpen) MaterialTheme.colorScheme.onPrimary
              else MaterialTheme.colorScheme.onPrimaryContainer

            Row(
              modifier = Modifier.fillMaxWidth().testTag("home_player_actions_row"),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              FilledTonalButton(
                onClick = viewModel::toggleGeminiBar,
                colors =
                  ButtonDefaults.filledTonalButtonColors(
                    containerColor = geminiButtonContainer,
                    contentColor = geminiButtonContent,
                  ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("home_gemini_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.AutoAwesome,
                  contentDescription = stringResource(R.string.action_ask_gemini),
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.action_ask_gemini),
                  style = MaterialTheme.typography.labelLarge,
                )
              }

              if (activeVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
                val dl = uiState.downloadState
                val isDownloading = dl.status == StreamDownloadStatus.DOWNLOADING
                val isCompleted = dl.status == StreamDownloadStatus.COMPLETED
                val dlLabel =
                  when {
                    isDownloading && dl.progressPercent != null ->
                      "${stringResource(R.string.action_downloading_video)} ${dl.progressPercent}%"
                    isDownloading -> stringResource(R.string.action_downloading_video)
                    isCompleted -> stringResource(R.string.action_downloaded_video)
                    else -> stringResource(R.string.action_download_video)
                  }
                val dlContainer =
                  if (isCompleted) MaterialTheme.colorScheme.tertiaryContainer
                  else MaterialTheme.colorScheme.secondaryContainer
                val dlContent =
                  if (isCompleted) MaterialTheme.colorScheme.onTertiaryContainer
                  else MaterialTheme.colorScheme.onSecondaryContainer

                FilledTonalButton(
                  onClick = viewModel::downloadActiveStreamToGallery,
                  enabled = !isDownloading,
                  colors =
                    ButtonDefaults.filledTonalButtonColors(
                      containerColor = dlContainer,
                      contentColor = dlContent,
                    ),
                  contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_download_button"),
                ) {
                  if (isDownloading) {
                    CircularProgressIndicator(
                      modifier = Modifier.size(18.dp),
                      strokeWidth = 2.dp,
                      color = dlContent,
                    )
                  } else {
                    Icon(
                      imageVector =
                        if (isCompleted) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                      contentDescription = stringResource(R.string.action_download_video),
                      modifier = Modifier.size(18.dp),
                    )
                  }
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = dlLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }

            val dlMessage = uiState.downloadState.statusMessage
            if (activeVideo.sourceType == VideoSourceType.NETWORK_STREAM && !dlMessage.isNullOrBlank()) {
              val isError = uiState.downloadState.status == StreamDownloadStatus.FAILED
              val bannerContainer =
                if (isError) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
              val bannerContent =
                if (isError) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSecondaryContainer
              Surface(
                color = bannerContainer,
                contentColor = bannerContent,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().testTag("home_download_status_banner"),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = dlMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = bannerContent,
                    modifier = Modifier.weight(1f),
                  )
                  if (uiState.downloadState.status != StreamDownloadStatus.DOWNLOADING) {
                    IconButton(
                      onClick = viewModel::dismissDownloadFeedback,
                      modifier = Modifier.minimumInteractiveComponentSize().size(36.dp),
                    ) {
                      Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_dismiss),
                        modifier = Modifier.size(16.dp),
                      )
                    }
                  }
                }
              }
            }

            AnimatedVisibility(
              visible = uiState.isGeminiOpen,
              enter = expandVertically() + fadeIn(),
              exit = shrinkVertically() + fadeOut(),
            ) {
              GeminiMiniChatPanel(
                messages = uiState.geminiMessages,
                isStreaming = uiState.isGeminiStreaming,
                errorMessage = uiState.geminiError,
                currentPositionMs = ytState?.currentPositionMs ?: playback.currentPositionMs,
                hasVideoContext = true,
                activeProvider = uiState.activeAiProvider,
                activeProviderLabel = uiState.activeAiLabel,
                configuredProviders = uiState.configuredAiProviders,
                canRetry = uiState.canRetryGemini,
                onSelectProvider = viewModel::selectAiProvider,
                onUseBuiltInGemini = viewModel::switchToBuiltInGeminiAndRetry,
                onRetryLastQuestion = viewModel::retryLastGeminiQuestion,
                onDismissError = viewModel::dismissGeminiError,
                onOpenApiSettings = onOpenSettings,
                onSendQuestion = viewModel::sendGeminiQuestion,
                onClearChat = viewModel::clearGeminiChat,
                onClose = viewModel::closeGeminiBar,
              )
            }
          }
        }

        if (channelFeed != null) {
          val remainingVideos =
            channelFeed.videos.filterNot { candidate ->
              isChannelVideoCurrentlyPlaying(activeVideo.uri, candidate.streamOrPageUrl)
            }
          val displayVideos = remainingVideos.ifEmpty { channelFeed.videos }
          item(key = "channel_section_header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
              HomeInlineChannelHeader(
                feed = channelFeed,
                remainingCount = remainingVideos.size,
                onCloseChannel = viewModel::clearChannelFeed,
              )
            }
          }
          items(
            items = displayVideos,
            key = { channelVideo -> "inline_channel_${channelVideo.id}" },
          ) { channelVideo ->
            ChannelVideoCard(
              video = channelVideo,
              isPlayingNow =
                isChannelVideoCurrentlyPlaying(activeVideo.uri, channelVideo.streamOrPageUrl),
              onClick = {
                controlsVisible = true
                viewModel.playChannelVideo(channelVideo)
              },
              modifier = Modifier.testTag("home_channel_video_${channelVideo.id}"),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun HomeChannelBrowserScreen(
  feed: ChannelFeed,
  isSyncing: Boolean,
  onPlayVideo: (ChannelVideoItem) -> Unit,
  onCloseChannel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val countLabel =
    if (feed.videos.size == 1) stringResource(R.string.channel_video_count_single)
    else stringResource(R.string.channel_video_count_plural, feed.videos.size)

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .statusBarsPadding()
        .testTag("home_channel_browser_root")
  ) {
    if (isSyncing) {
      LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    LazyColumn(
      modifier = Modifier.fillMaxSize().testTag("home_channel_browser_list"),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item(key = "channel_header") {
        ElevatedCard(
          shape = MaterialTheme.shapes.large,
          colors =
            CardDefaults.elevatedCardColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
          modifier = Modifier.fillMaxWidth().testTag("home_channel_header"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Surface(
              shape = MaterialTheme.shapes.medium,
              color = MaterialTheme.colorScheme.primaryContainer,
              contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(46.dp),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = Icons.Rounded.VideoLibrary,
                  contentDescription = null,
                )
              }
            }
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = feed.channelTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = listOf(feed.sourceBadge, feed.sourceHost, countLabel).joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            IconButton(
              onClick = onCloseChannel,
              modifier =
                Modifier.minimumInteractiveComponentSize().testTag("home_channel_close_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.action_clear_channel),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }

      item(key = "channel_section_title") {
        Text(
          text = stringResource(R.string.channel_videos_section),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(top = 4.dp),
        )
      }

      items(
        items = feed.videos,
        key = { video -> video.id },
      ) { channelVideo ->
        ChannelVideoCard(
          video = channelVideo,
          isPlayingNow = false,
          onClick = { onPlayVideo(channelVideo) },
          modifier = Modifier.testTag("home_channel_video_${channelVideo.id}"),
        )
      }
    }
  }
}

@Composable
private fun HomeInlineChannelHeader(
  feed: ChannelFeed,
  remainingCount: Int,
  onCloseChannel: () -> Unit,
) {
  val countLabel =
    when {
      remainingCount == 1 -> stringResource(R.string.channel_remaining_single)
      remainingCount > 1 -> stringResource(R.string.channel_remaining_plural, remainingCount)
      feed.videos.size == 1 -> stringResource(R.string.channel_video_count_single)
      else -> stringResource(R.string.channel_video_count_plural, feed.videos.size)
    }
  Row(
    modifier = Modifier.fillMaxWidth().testTag("home_inline_channel_header"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Column(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = feed.channelTitle,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = listOf(feed.sourceBadge, countLabel).joinToString(" • "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    IconButton(
      onClick = onCloseChannel,
      modifier =
        Modifier.minimumInteractiveComponentSize().testTag("home_inline_channel_close_button"),
    ) {
      Icon(
        imageVector = Icons.Rounded.Close,
        contentDescription = stringResource(R.string.action_clear_channel),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ChannelVideoCard(
  video: ChannelVideoItem,
  isPlayingNow: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val containerColor =
    if (isPlayingNow) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    else MaterialTheme.colorScheme.surfaceContainerLow
  val border =
    if (isPlayingNow) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
    else null

  Card(
    onClick = onClick,
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = containerColor),
    border = border,
    modifier = modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier =
          Modifier.width(136.dp)
            .aspectRatio(16f / 9f)
            .clip(MaterialTheme.shapes.medium)
            .background(CinemaPlayerBackdrop),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.PlayArrow,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
          modifier = Modifier.size(28.dp),
        )
        if (!video.thumbnailUrl.isNullOrBlank()) {
          AsyncImage(
            model = video.thumbnailUrl,
            contentDescription = video.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
        val badgeText =
          if (isPlayingNow) stringResource(R.string.channel_now_playing)
          else video.durationText
        if (!badgeText.isNullOrBlank()) {
          Surface(
            color = CinemaHudScrim,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = MaterialTheme.shapes.extraSmall,
            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp),
          ) {
            Text(
              text = badgeText,
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
          }
        }
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = video.title,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val metaLine =
          listOfNotNull(
            video.channelName.takeIf { it.isNotBlank() },
            video.metaText?.takeIf { it.isNotBlank() },
          )
            .distinct()
            .joinToString(" • ")
        if (metaLine.isNotEmpty()) {
          Text(
            text = metaLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (isPlayingNow) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(15.dp),
            )
            Text(
              text = stringResource(R.string.channel_now_playing),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }
  }
}

private fun isChannelVideoCurrentlyPlaying(activeUri: String, candidateUrl: String): Boolean {
  if (activeUri == candidateUrl) return true
  val activeYt = YouTubeUrlParser.parse(activeUri)?.videoId
  val candidateYt = YouTubeUrlParser.parse(candidateUrl)?.videoId
  if (activeYt != null && activeYt == candidateYt) return true
  val activeFb = com.example.player.FacebookStreamResolver.parseVideoRef(activeUri)?.videoId
  val candidateFb = com.example.player.FacebookStreamResolver.parseVideoRef(candidateUrl)?.videoId
  return activeFb != null && activeFb == candidateFb
}

@Composable
private fun ClearedHomeEmptyState(
  permissionLevel: MediaPermissionLevel,
  isSyncing: Boolean,
  onRequestPermission: () -> Unit,
  onOpenFolders: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .statusBarsPadding()
        .padding(24.dp)
        .testTag("home_cleared_empty_state"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (isSyncing) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp))
      }

      if (permissionLevel == MediaPermissionLevel.DENIED) {
        Text(
          text = stringResource(R.string.home_permission_needed_title),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        Button(
          onClick = onRequestPermission,
          modifier = Modifier.heightIn(min = 48.dp).testTag("home_grant_access_button"),
        ) {
          Text(stringResource(R.string.action_allow_file_access))
        }
      } else {
        Text(
          text = stringResource(R.string.home_cleared_hint),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
          textAlign = TextAlign.Center,
        )
      }
    }
  }
}

@OptIn(UnstableApi::class)
private fun toHomeCaptionStyleCompat(settings: PlaybackSettings): CaptionStyleCompat {
  val bgColor =
    when (settings.subtitleBackgroundStyle) {
      SubtitleBackgroundStyle.NONE -> AndroidColor.TRANSPARENT
      SubtitleBackgroundStyle.TRANSLUCENT -> 0x99000000.toInt()
      SubtitleBackgroundStyle.SOLID_BLACK -> 0xE6000000.toInt()
      SubtitleBackgroundStyle.DROP_SHADOW -> AndroidColor.TRANSPARENT
    }
  val edgeType =
    if (settings.subtitleBackgroundStyle == SubtitleBackgroundStyle.DROP_SHADOW) {
      CaptionStyleCompat.EDGE_TYPE_OUTLINE
    } else {
      CaptionStyleCompat.EDGE_TYPE_NONE
    }
  return CaptionStyleCompat(
    settings.subtitleTextColor.argb,
    bgColor,
    AndroidColor.TRANSPARENT,
    edgeType,
    AndroidColor.BLACK,
    null,
  )
}
