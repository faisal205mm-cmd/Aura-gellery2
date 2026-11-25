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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.example.R
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.VideoSourceType
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel
import com.example.player.AuraPlayerManager
import com.example.player.DecoderMode
import com.example.player.PlaybackErrorClassifier
import com.example.player.VideoSurfaceMode
import com.example.player.YouTubeUrlParser
import com.example.ui.HomePlaybackRequest
import com.example.ui.player.AuraVideoPlayerSurface
import com.example.ui.player.AuraWebVideoPlayerView
import com.example.ui.player.AuraYouTubePlayerView
import com.example.ui.player.openExternalBrowserUrl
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
  val webState = uiState.webPlayback
  val isYouTubeMode = ytState != null || webState != null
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
  if (activeVideo == null) {
    ClearedHomeEmptyState(
      permissionLevel = uiState.permissionLevel,
      isSyncing = uiState.isSyncingMediaStore,
      onRequestPermission = {
        permissionLauncher.launch(MediaPermissionHelper.requiredPermissions())
      },
      onOpenFolders = onOpenFolders,
      modifier = modifier,
    )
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
        } else if (webState != null) {
          AuraWebVideoPlayerView(
            pageUrl = webState.pageUrl,
            reloadToken = webState.reloadToken,
            modifier = Modifier.fillMaxSize(),
            onReady = viewModel::onWebVideoReady,
            onWebError = viewModel::onWebVideoError,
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
          when {
            ytState != null -> ytState.isBuffering && !ytState.isReady && ytState.errorMessage == null
            webState != null -> webState.isBuffering && !webState.isReady && webState.errorMessage == null
            else -> uiState.isLoadingSource || (playback.isBuffering && playback.playerError == null)
          }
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

        if (webState != null && webState.errorMessage != null) {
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
                text = "Web Video Notice",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
              )
              Text(
                text = webState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                  onClick = viewModel::retryNativeFromWebPlayer,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_web_try_native_button"),
                ) {
                  Text("Try SW Native")
                }
                Button(
                  onClick = viewModel::retryWebPlayback,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_web_reload_button"),
                ) {
                  Text("Reload")
                }
                FilledTonalButton(
                  onClick = { openExternalBrowserUrl(context, webState.pageUrl) },
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_web_browser_button"),
                ) {
                  Text("Browser")
                }
              }
            }
          }
        }

        if (webState != null) {
          Row(
            modifier =
              Modifier.align(Alignment.TopEnd)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.56f), shape = CircleShape)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            IconButton(
              onClick = viewModel::retryNativeFromWebPlayer,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_web_try_native_icon_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = "Try native SW player",
                tint = Color.White,
              )
            }
            IconButton(
              onClick = viewModel::retryWebPlayback,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_web_reload_icon_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "Reload page",
                tint = Color.White,
              )
            }
            IconButton(
              onClick = { openExternalBrowserUrl(context, webState.pageUrl) },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("home_web_external_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = "Open in browser",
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
          val isNetworkStream = activeVideo.sourceType == VideoSourceType.NETWORK_STREAM
          val isYouTubeUri = YouTubeUrlParser.isYouTubeUrl(activeVideo.uri)
          val isHttpWebUri = activeVideo.uri.startsWith("http", ignoreCase = true)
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
                if (playerError.isRetryable || isNetworkStream) {
                  Button(
                    onClick = viewModel::retry,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("home_player_retry_button"),
                  ) {
                    Text("Retry")
                  }
                }
                FilledTonalButton(
                  onClick = viewModel::closeActiveVideo,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_player_error_close_button"),
                ) {
                  Text("Close")
                }
              }
              if (isYouTubeUri) {
                FilledTonalButton(
                  onClick = viewModel::openYouTubeWebFallback,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_youtube_web_fallback_button"),
                ) {
                  Text("Web Fallback")
                }
              } else if (isNetworkStream && isHttpWebUri) {
                FilledTonalButton(
                  onClick = { viewModel.openWebPlayerFallback(activeVideo) },
                  modifier = Modifier.heightIn(min = 48.dp).testTag("home_web_fallback_button"),
                ) {
                  Text("Open Web Player")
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

      // Details + YouTube-style Gemini AI icon + expandable Mini Gemini Chat Bar
      val detailsScrollState = rememberScrollState()
      LaunchedEffect(uiState.isGeminiOpen, uiState.geminiMessages.size, uiState.geminiError) {
        if (uiState.isGeminiOpen) {
          detailsScrollState.animateScrollTo(detailsScrollState.maxValue)
        }
      }

      Column(
        modifier =
          Modifier.fillMaxWidth()
            .weight(1f)
            .imePadding()
            .verticalScroll(detailsScrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = ytState?.resolvedTitle ?: webState?.resolvedTitle ?: activeVideo.title,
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
            when {
              ytState != null -> if (ytState.fallbackToMobileWeb) "YouTube Web" else "YouTube IFrame"
              webState != null -> "Web Player"
              playback.activeDecoderName != null ->
                if (playback.decoderMode == DecoderMode.SOFTWARE_FALLBACK) "SW Decoder" else "HW Decoder"
              else -> null
            }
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

        // Gemini AI Icon directly underneath the playing video
        val geminiButtonContainer =
          if (uiState.isGeminiOpen) MaterialTheme.colorScheme.primary
          else MaterialTheme.colorScheme.primaryContainer
        val geminiButtonContent =
          if (uiState.isGeminiOpen) MaterialTheme.colorScheme.onPrimary
          else MaterialTheme.colorScheme.onPrimaryContainer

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

        // YouTube-style Mini Gemini Chat Bar right below the Gemini AI icon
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
  }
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
