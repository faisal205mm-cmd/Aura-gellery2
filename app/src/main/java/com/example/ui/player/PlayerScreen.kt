package com.example.ui.player

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Rect
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.example.R
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.VideoSourceType
import com.example.media.MediaPermissionHelper
import com.example.player.AuraPlayerManager
import com.example.player.DecoderMode
import com.example.player.PipController
import com.example.player.PlaybackErrorClassifier
import com.example.player.TrackInspector
import com.example.player.VideoSurfaceMode
import com.example.player.YouTubeUrlParser
import com.example.ui.components.VideoInfoSheet
import com.example.ui.theme.CinemaHudScrim
import com.example.ui.theme.CinemaPlayerBackdrop
import com.example.utils.Formatters
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
  videoId: String,
  playlistId: Long?,
  playerManager: AuraPlayerManager,
  onNavigateBack: () -> Unit,
  modifier: Modifier = Modifier,
  preservePlayerOnBack: Boolean = false,
  forceSoftwareDecoder: Boolean = false,
  isInPipMode: Boolean = false,
  onUpdatePipParams: (Int, Int, Boolean, Rect?, Boolean, Int) -> Unit = { _, _, _, _, _, _ -> },
  onRequestEnterPip: (Int, Int, Boolean, Rect?, Int) -> Boolean = { _, _, _, _, _ -> false },
  viewModel: PlayerViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val activePlayer by playerManager.playerFlow.collectAsStateWithLifecycle()
  val subtitleCues by viewModel.subtitleCues.collectAsStateWithLifecycle()
  val playback = uiState.playback
  val ytState = uiState.youTubePlayback
  val webState = uiState.webPlayback
  val isYouTubeMode = ytState != null || webState != null

  val context = LocalContext.current
  val view = LocalView.current
  val activity = context as? Activity
  val configuration = LocalConfiguration.current
  val density = LocalDensity.current
  val haptic = LocalHapticFeedback.current
  val gestureScope = rememberCoroutineScope()

  val systemController = remember(context, activity) { PlayerSystemController(context, activity) }
  val pipSupported = remember(context) { PipController.isPipSupported(context) }

  val safSubtitlePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        viewModel.importExternalSubtitle(uri)
      }
    }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

  var requestedBgNotifPermission by remember { mutableStateOf(false) }
  var videoSurfaceBounds by remember { mutableStateOf<Rect?>(null) }

  var controlsVisible by remember { mutableStateOf(true) }
  var isLocked by remember { mutableStateOf(false) }
  var showSpeedMenu by remember { mutableStateOf(false) }
  var showAspectMenu by remember { mutableStateOf(false) }
  var showInfoSheet by remember { mutableStateOf(false) }
  var showTrackSheet by remember { mutableStateOf(false) }
  var trackSheetInitialTab by remember { mutableIntStateOf(0) }
  var centerFeedbackText by remember { mutableStateOf<String?>(null) }

  var gestureHudState by remember { mutableStateOf<GestureHudState>(GestureHudState.Idle) }
  var isActivelyDragging by remember { mutableStateOf(false) }
  var isSpeedBoostActive by remember { mutableStateOf(false) }
  var preBoostSpeed by remember { mutableFloatStateOf(1.0f) }

  val latestSettings by rememberUpdatedState(uiState.settings)
  val latestIsLocked by rememberUpdatedState(isLocked)
  val latestIsInPipMode by rememberUpdatedState(isInPipMode)
  val latestPositionMs by rememberUpdatedState(playback.currentPositionMs)
  val latestDurationMs by rememberUpdatedState(playback.durationMs)
  val latestSpeed by rememberUpdatedState(playback.playbackSpeed)
  val latestPlayerError by rememberUpdatedState(playback.playerError)
  val latestPreservePlayerOnBack by rememberUpdatedState(preservePlayerOnBack)

  DisposableEffect(Unit) {
    viewModel.onPlayerScreenEntered()
    onDispose {
      if (isSpeedBoostActive) {
        viewModel.setPlaybackSpeed(preBoostSpeed)
        isSpeedBoostActive = false
      }
      systemController.restoreSystemBrightness()
      viewModel.onLeavePlayer(preservePlayer = latestPreservePlayerOnBack)
      activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
      activity?.window?.let { window ->
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, view)
          .show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  var appliedInitialBrightness by remember { mutableStateOf(false) }
  LaunchedEffect(
    uiState.settings.rememberBrightness,
    uiState.settings.preferredBrightness,
  ) {
    if (
      !appliedInitialBrightness &&
        uiState.settings.rememberBrightness &&
        uiState.settings.preferredBrightness >= PlayerSystemController.MIN_BRIGHTNESS
    ) {
      systemController.setBrightness(uiState.settings.preferredBrightness)
      appliedInitialBrightness = true
    }
  }

  LaunchedEffect(videoId, playlistId, forceSoftwareDecoder) {
    viewModel.loadAndPlay(videoId, playlistId, forceSoftwareDecoder)
  }

  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    viewModel.onAppBackgrounded(isInPipMode = latestIsInPipMode)
  }
  LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onAppForegrounded() }

  LaunchedEffect(uiState.settings.backgroundAudioPlayback) {
    if (
      uiState.settings.backgroundAudioPlayback &&
        !requestedBgNotifPermission &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !MediaPermissionHelper.hasNotificationPermission(context)
    ) {
      requestedBgNotifPermission = true
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  LaunchedEffect(isInPipMode) {
    if (isInPipMode) {
      controlsVisible = false
      isLocked = false
      showSpeedMenu = false
      showAspectMenu = false
      showInfoSheet = false
      showTrackSheet = false
      centerFeedbackText = null
      gestureHudState = GestureHudState.Idle
      if (isSpeedBoostActive) {
        viewModel.setPlaybackSpeed(preBoostSpeed)
        isSpeedBoostActive = false
      }
    }
  }

  LaunchedEffect(
    pipSupported,
    playback.videoWidth,
    playback.videoHeight,
    playback.isPlaying,
    videoSurfaceBounds,
    uiState.settings.autoEnterPipOnHome,
    uiState.settings.doubleTapSeekSeconds,
    playback.playerError,
  ) {
    if (pipSupported) {
      onUpdatePipParams(
        playback.videoWidth,
        playback.videoHeight,
        playback.isPlaying,
        videoSurfaceBounds,
        uiState.settings.autoEnterPipOnHome && playback.playerError == null,
        uiState.settings.doubleTapSeekSeconds,
      )
    }
  }

  LaunchedEffect(isLocked) {
    if (isLocked && isSpeedBoostActive) {
      viewModel.setPlaybackSpeed(preBoostSpeed)
      isSpeedBoostActive = false
    }
  }

  // Keep screen awake only during active playback
  val isAnyVideoPlaying = playback.isPlaying || (ytState?.isPlaying == true)
  DisposableEffect(isAnyVideoPlaying) {
    val window = activity?.window
    if (window != null) {
      if (isAnyVideoPlaying) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      }
    }
    onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
  }

  // Immersive full-screen system bar toggling synced with HUD visibility
  LaunchedEffect(controlsVisible, isInPipMode, isYouTubeMode) {
    if (isInPipMode) return@LaunchedEffect
    val window = activity?.window ?: return@LaunchedEffect
    val controller = WindowCompat.getInsetsController(window, view)
    controller.systemBarsBehavior =
      WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (controlsVisible || isYouTubeMode) {
      controller.show(WindowInsetsCompat.Type.systemBars())
    } else {
      controller.hide(WindowInsetsCompat.Type.systemBars())
    }
  }

  LaunchedEffect(
    controlsVisible,
    playback.isPlaying,
    isLocked,
    showSpeedMenu,
    showAspectMenu,
    showTrackSheet,
    uiState.settings.controlsAutoHideSeconds,
  ) {
    if (
      controlsVisible &&
        playback.isPlaying &&
        !isLocked &&
        !showSpeedMenu &&
        !showAspectMenu &&
        !showTrackSheet
    ) {
      val hideDelayMs = uiState.settings.controlsAutoHideSeconds.coerceIn(2, 12) * 1_000L
      delay(hideDelayMs)
      controlsVisible = false
    } else if (controlsVisible && isLocked) {
      delay(2_500L)
      controlsVisible = false
    }
  }

  LaunchedEffect(uiState.subtitleFeedbackMessage) {
    if (uiState.subtitleFeedbackMessage != null) {
      delay(3_200L)
      viewModel.dismissSubtitleFeedback()
    }
  }

  LaunchedEffect(centerFeedbackText) {
    if (centerFeedbackText != null) {
      delay(900L)
      centerFeedbackText = null
    }
  }

  LaunchedEffect(gestureHudState, isActivelyDragging) {
    if (!isActivelyDragging && gestureHudState != GestureHudState.Idle) {
      val hideDelayMs =
        when (gestureHudState) {
          is GestureHudState.LockedHint -> 1_300L
          else -> 800L
        }
      delay(hideDelayMs)
      gestureHudState = GestureHudState.Idle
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

  val resizeMode =
    if (isInPipMode) {
      AspectRatioFrameLayout.RESIZE_MODE_FIT
    } else {
      when (playback.aspectMode) {
        AspectResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        AspectResizeMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        AspectResizeMode.ZOOM,
        AspectResizeMode.RATIO_16_9,
        AspectResizeMode.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
      }
    }

  val edgeGuard =
    remember(density) {
      with(density) {
        EdgeInsetsPx(
          horizontalGuardPx = 20.dp.toPx(),
          verticalGuardPx = 24.dp.toPx(),
        )
      }
    }
  val maxVerticalSpanPx = remember(density) { with(density) { 420.dp.toPx() } }
  val maxHorizontalSpanPx = remember(density) { with(density) { 640.dp.toPx() } }
  val doubleTapArbitrator = remember { DoubleTapArbitrator() }
  var singleTapJob by remember { mutableStateOf<Job?>(null) }

  BoxWithConstraints(
    modifier =
      modifier
        .fillMaxSize()
        .background(CinemaPlayerBackdrop)
        .then(
          if (!isYouTubeMode) {
            Modifier.pointerInput(Unit) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            val widthPx = size.width.toFloat()
            val heightPx = size.height.toFloat()

            if (
              PlayerGestureMath.isInsideSystemEdgeGuard(
                x = down.position.x,
                y = down.position.y,
                widthPx = widthPx,
                heightPx = heightPx,
                edgeGuard = edgeGuard,
              )
            ) {
              return@awaitEachGesture
            }

            val settings = latestSettings
            val locked = latestIsLocked || latestIsInPipMode
            val gesturesActive =
              settings.gestureControlsEnabled && !locked && latestPlayerError == null
            val touchSlop = viewConfiguration.touchSlop

            var axisLock = LockedGestureAxis.NONE
            var totalDx = 0f
            var totalDy = 0f
            var brightnessAcc = systemController.getCurrentBrightness()
            var volumeReadout = systemController.getCurrentVolume()
            var volumeAcc = volumeReadout.fraction
            val scrubStartMs = latestPositionMs
            var scrubTargetMs = scrubStartMs
            var didLongPressTrigger = false
            var multiTouchAborted = false

            val longPressJob =
              if (gesturesActive) {
                gestureScope.launch {
                  delay(viewConfiguration.longPressTimeoutMillis)
                  didLongPressTrigger = true
                  singleTapJob?.cancel()
                  doubleTapArbitrator.clear()
                  preBoostSpeed = latestSpeed
                  isSpeedBoostActive = true
                  viewModel.setPlaybackSpeed(settings.longPressSpeed)
                  haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
              } else {
                null
              }

            try {
              while (true) {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount > 1) {
                  multiTouchAborted = true
                  longPressJob?.cancel()
                  break
                }

                val change =
                  event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                if (change == null || !change.pressed) {
                  longPressJob?.cancel()
                  if (didLongPressTrigger) {
                    change?.consume()
                  } else if (axisLock == LockedGestureAxis.HORIZONTAL_SEEK) {
                    viewModel.seekTo(scrubTargetMs)
                    gestureHudState = GestureHudState.Idle
                    change?.consume()
                  } else if (
                    axisLock == LockedGestureAxis.NONE &&
                      !multiTouchAborted &&
                      change != null &&
                      !change.isConsumed
                  ) {
                    val nowMs = System.currentTimeMillis()
                    val (evaluation, zone) =
                      doubleTapArbitrator.registerTap(
                        x = change.position.x,
                        y = change.position.y,
                        widthPx = widthPx,
                        nowMs = nowMs,
                        allowDoubleTapSeek = gesturesActive,
                      )
                    when (evaluation) {
                      TapEvaluation.SINGLE_TAP_IMMEDIATE -> {
                        singleTapJob?.cancel()
                        controlsVisible = !controlsVisible
                        if (locked) {
                          gestureHudState = GestureHudState.LockedHint()
                        }
                      }
                      TapEvaluation.WAIT_FOR_DOUBLE_TAP -> {
                        singleTapJob?.cancel()
                        singleTapJob =
                          gestureScope.launch {
                            delay(viewConfiguration.doubleTapTimeoutMillis)
                            doubleTapArbitrator.clear()
                            controlsVisible = !controlsVisible
                          }
                      }
                      TapEvaluation.DOUBLE_TAP_SEEK -> {
                        singleTapJob?.cancel()
                        val seekSeconds = settings.doubleTapSeekSeconds
                        val isForward = zone == GestureZone.RIGHT
                        if (isForward) {
                          viewModel.seekForward()
                        } else {
                          viewModel.seekBackward()
                        }
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        gestureHudState =
                          GestureHudState.DoubleTapSeek(
                            isForward = isForward,
                            seconds = seekSeconds,
                          )
                      }
                      TapEvaluation.IGNORED_COOLDOWN -> Unit
                    }
                  }
                  break
                }

                if (!gesturesActive) {
                  continue
                }
                if (didLongPressTrigger) {
                  change.consume()
                  continue
                }

                val delta = change.position - change.previousPosition
                totalDx += delta.x
                totalDy += delta.y

                if (axisLock == LockedGestureAxis.NONE) {
                  val resolved =
                    PlayerGestureMath.resolveAxisLock(
                      totalDx = totalDx,
                      totalDy = totalDy,
                      touchSlopPx = touchSlop,
                      startX = down.position.x,
                      widthPx = widthPx,
                    )
                  if (resolved != LockedGestureAxis.NONE) {
                    axisLock = resolved
                    longPressJob?.cancel()
                    singleTapJob?.cancel()
                    doubleTapArbitrator.clear()
                    isActivelyDragging = true
                    brightnessAcc = systemController.getCurrentBrightness()
                    volumeReadout = systemController.getCurrentVolume()
                    volumeAcc = volumeReadout.fraction
                  }
                }

                when (axisLock) {
                  LockedGestureAxis.NONE -> Unit
                  LockedGestureAxis.HORIZONTAL_SEEK -> {
                    change.consume()
                    val durationMs = latestDurationMs
                    scrubTargetMs =
                      PlayerGestureMath.computeHorizontalSeekTargetMs(
                        startPositionMs = scrubStartMs,
                        durationMs = durationMs,
                        totalDx = totalDx,
                        containerWidthPx = widthPx,
                        maxReferenceSpanPx = maxHorizontalSpanPx,
                        sensitivity = settings.gestureSensitivity,
                      )
                    gestureHudState =
                      GestureHudState.HorizontalScrub(
                        targetPositionMs = scrubTargetMs,
                        startPositionMs = scrubStartMs,
                        durationMs = durationMs,
                      )
                  }
                  LockedGestureAxis.VERTICAL_BRIGHTNESS -> {
                    change.consume()
                    val stepDelta =
                      PlayerGestureMath.computeVerticalProgressDelta(
                        deltaY = delta.y,
                        containerHeightPx = heightPx,
                        maxReferenceSpanPx = maxVerticalSpanPx,
                        sensitivity = settings.gestureSensitivity,
                      )
                    brightnessAcc =
                      (brightnessAcc + stepDelta).coerceIn(
                        PlayerSystemController.MIN_BRIGHTNESS,
                        1f,
                      )
                    val applied = systemController.setBrightness(brightnessAcc)
                    gestureHudState = GestureHudState.Brightness(applied)
                  }
                  LockedGestureAxis.VERTICAL_VOLUME -> {
                    change.consume()
                    val stepDelta =
                      PlayerGestureMath.computeVerticalProgressDelta(
                        deltaY = delta.y,
                        containerHeightPx = heightPx,
                        maxReferenceSpanPx = maxVerticalSpanPx,
                        sensitivity = settings.gestureSensitivity,
                      )
                    volumeAcc = (volumeAcc + stepDelta).coerceIn(0f, 1f)
                    volumeReadout = systemController.setVolumeFraction(volumeAcc)
                    gestureHudState =
                      GestureHudState.Volume(
                        fraction =
                          if (volumeReadout.isFixed) volumeReadout.fraction else volumeAcc,
                        isFixed = volumeReadout.isFixed,
                      )
                  }
                }
              }
            } finally {
              longPressJob?.cancel()
              isActivelyDragging = false
              if (axisLock == LockedGestureAxis.VERTICAL_BRIGHTNESS && settings.rememberBrightness) {
                viewModel.savePreferredBrightness(brightnessAcc)
              }
              if (didLongPressTrigger) {
                viewModel.setPlaybackSpeed(preBoostSpeed)
                isSpeedBoostActive = false
              }
            }
          }
        }
          } else {
            Modifier
          }
        )
        .testTag("video_player_root")
  ) {
    val isCompactHeight = maxHeight < 420.dp
    val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else 16f / 9f
    val frameModifier =
      if (isInPipMode || isYouTubeMode) {
        Modifier.fillMaxSize()
      } else {
        when (playback.aspectMode) {
          AspectResizeMode.RATIO_16_9 ->
            if (containerRatio > 16f / 9f) Modifier.fillMaxHeight().aspectRatio(16f / 9f)
            else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
          AspectResizeMode.RATIO_4_3 ->
            if (containerRatio > 4f / 3f) Modifier.fillMaxHeight().aspectRatio(4f / 3f)
            else Modifier.fillMaxWidth().aspectRatio(4f / 3f)
          else -> Modifier.fillMaxSize()
        }
      }

    Box(
      modifier =
        Modifier.fillMaxSize().onGloballyPositioned { coords ->
          val bounds = coords.boundsInWindow()
          val nextRect =
            Rect(
              bounds.left.roundToInt(),
              bounds.top.roundToInt(),
              bounds.right.roundToInt(),
              bounds.bottom.roundToInt(),
            )
          if (nextRect.width() > 0 && nextRect.height() > 0 && videoSurfaceBounds != nextRect) {
            videoSurfaceBounds = nextRect
          }
        },
      contentAlignment = Alignment.Center,
    ) {
      if (ytState != null) {
        AuraYouTubePlayerView(
          videoRef = ytState.videoRef,
          fallbackToMobileWeb = ytState.fallbackToMobileWeb,
          reloadToken = ytState.reloadToken,
          isInPipMode = isInPipMode,
          modifier = frameModifier,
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
          isInPipMode = isInPipMode,
          modifier = frameModifier,
          onReady = viewModel::onWebVideoReady,
          onWebError = viewModel::onWebVideoError,
        )
      } else {
        AuraVideoPlayerSurface(
          player = activePlayer,
          surfaceMode = playback.surfaceMode,
          resizeMode = resizeMode,
          modifier = frameModifier,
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
    }

    // Media3 SubtitleView overlay with persisted font size, text color, and background style
    if (!isYouTubeMode && playback.subtitlesEnabled) {
      val captionStyle = remember(uiState.settings) { toCaptionStyleCompat(uiState.settings) }
      val baseFontSizeSp = uiState.settings.subtitleFontSize.sp
      val fontSizeSp = if (isInPipMode) (baseFontSizeSp * 0.72f).coerceAtLeast(11f) else baseFontSizeSp
      val bottomPadFraction =
        when {
          isInPipMode -> 0.04f
          controlsVisible && !isLocked -> 0.16f
          else -> 0.06f
        }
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
          subtitleView.setBottomPaddingFraction(bottomPadFraction)
          subtitleView.setCues(subtitleCues)
        },
        modifier = Modifier.fillMaxSize().testTag("player_subtitle_view"),
      )
    }

    val isBufferingNow =
      when {
        ytState != null -> ytState.isBuffering && !ytState.isReady && ytState.errorMessage == null
        webState != null -> webState.isBuffering && !webState.isReady && webState.errorMessage == null
        else -> uiState.isLoadingSource || (playback.isBuffering && playback.playerError == null)
      }

    if (isBufferingNow) {
      if (isInPipMode) {
        CircularProgressIndicator(
          modifier = Modifier.align(Alignment.Center).size(24.dp).testTag("player_buffering_indicator"),
          strokeWidth = 2.5.dp,
          color = MaterialTheme.colorScheme.primary,
        )
      } else {
        val isNetwork = playback.currentVideo?.sourceType == VideoSourceType.NETWORK_STREAM
        val bufferLabel =
          when {
            ytState != null ->
              if (ytState.fallbackToMobileWeb) "Loading YouTube Web Player…"
              else "Loading YouTube video…"
            webState != null -> "Loading Web Video Player…"
            uiState.isLoadingSource -> "Preparing source…"
            isNetwork && playback.bufferedPercentage in 1..99 ->
              "Buffering stream (${playback.bufferedPercentage}%)"
            isNetwork -> "Buffering stream…"
            else -> "Buffering…"
          }
        Surface(
          shape = CircleShape,
          color = CinemaHudScrim,
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
          modifier = Modifier.align(Alignment.Center).testTag("player_buffering_indicator"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(20.dp),
              strokeWidth = 2.5.dp,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = bufferLabel,
              style = MaterialTheme.typography.labelLarge,
              color = Color.White,
            )
          }
        }
      }
    }

    // Subtitle load / unsupported format feedback banner
    AnimatedVisibility(
      visible = uiState.subtitleFeedbackMessage != null && !isInPipMode,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier =
        Modifier.align(Alignment.TopCenter)
          .safeDrawingPadding()
          .padding(top = 64.dp, start = 20.dp, end = 20.dp),
    ) {
      Surface(
        shape = MaterialTheme.shapes.medium,
        color = CinemaHudScrim,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        modifier = Modifier.widthIn(max = 500.dp).testTag("subtitle_feedback_banner"),
      ) {
        Text(
          text = uiState.subtitleFeedbackMessage.orEmpty(),
          style = MaterialTheme.typography.bodySmall,
          color = Color.White,
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
      }
    }

    // Gesture feedback overlays (Brightness, Volume, Scrub Preview, Double Tap, Boost Speed, Lock Hint)
    if (!isInPipMode) {
      PlayerGestureOverlay(
        hudState = gestureHudState,
        isSpeedBoostActive = isSpeedBoostActive,
        boostSpeed = uiState.settings.longPressSpeed,
      )
    }

    // Center feedback pill (aspect switch)
    AnimatedVisibility(
      visible = centerFeedbackText != null && !isInPipMode,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.Center),
    ) {
      Surface(shape = MaterialTheme.shapes.large, color = CinemaHudScrim) {
        Text(
          text = centerFeedbackText.orEmpty(),
          style = MaterialTheme.typography.headlineMedium,
          color = Color.White,
          modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
        )
      }
    }

    // Non-fatal unsupported video track or device hardware limit warning (e.g. 4K on non-4K tablet)
    val trackOrCapabilityWarning = playback.unsupportedTrackWarning ?: playback.capabilityWarning
    if (trackOrCapabilityWarning != null && playback.playerError == null && !isInPipMode) {
      Surface(
        modifier =
          Modifier.align(Alignment.TopCenter)
            .safeDrawingPadding()
            .padding(top = 64.dp, start = 16.dp, end = 16.dp)
            .widthIn(max = 520.dp)
            .testTag("unsupported_codec_banner"),
        shape = MaterialTheme.shapes.medium,
        color = Color(0xEB22171B),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
          )
          Text(
            text = trackOrCapabilityWarning,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
          )
        }
      }
    }

    // YouTube error card
    val ytError = ytState?.errorMessage
    if (ytState != null && ytError != null && !isInPipMode) {
      Surface(
        modifier =
          Modifier.align(Alignment.Center)
            .padding(24.dp)
            .widthIn(max = 440.dp)
            .testTag("player_error_card"),
        shape = MaterialTheme.shapes.large,
        color = Color(0xEB151520),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp),
          )
          Text(
            text = "YouTube Playback Notice",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = ytError,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.84f),
            textAlign = TextAlign.Center,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilledTonalButton(
              onClick = viewModel::switchYouTubeToMobileWeb,
              modifier = Modifier.height(48.dp).testTag("youtube_error_web_mode_button"),
            ) {
              Text(if (ytState.fallbackToMobileWeb) "IFrame Mode" else "Web Mode")
            }
            Button(
              onClick = viewModel::retryYouTubePlayback,
              modifier = Modifier.height(48.dp).testTag("player_retry_button"),
            ) {
              Text("Retry")
            }
          }
          FilledTonalButton(
            onClick = { openExternalYouTubeUrl(context, ytState.videoRef.canonicalWatchUrl) },
            modifier = Modifier.height(48.dp).testTag("youtube_error_open_app_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Open in YouTube")
          }
        }
      }
    }

    // Compact top overlay bar for YouTube mode (keeps WebView center & bottom controls clickable)
    if (ytState != null && !isInPipMode) {
      Row(
        modifier =
          Modifier.align(Alignment.TopCenter)
            .fillMaxWidth()
            .background(
              Brush.verticalGradient(
                colors = listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
              )
            )
            .safeDrawingPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            viewModel.onLeavePlayer(preservePlayer = preservePlayerOnBack)
            onNavigateBack()
          },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back to gallery",
            tint = Color.White,
          )
        }

        Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
          Text(
            text = ytState.resolvedTitle ?: ytState.videoItem.title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val modeLabel = if (ytState.fallbackToMobileWeb) "Web Mode" else "IFrame"
          Text(
            text = listOfNotNull("YouTube", modeLabel, ytState.videoItem.folderName).joinToString(" • "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        IconButton(
          onClick = viewModel::switchYouTubeToMobileWeb,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("youtube_web_mode_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Public,
            contentDescription = if (ytState.fallbackToMobileWeb) "Switch to IFrame player" else "Switch to Web Mode",
            tint = if (ytState.fallbackToMobileWeb) MaterialTheme.colorScheme.secondary else Color.White,
          )
        }

        IconButton(
          onClick = viewModel::retryYouTubePlayback,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("youtube_reload_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Reload YouTube video",
            tint = Color.White,
          )
        }

        IconButton(
          onClick = { openExternalYouTubeUrl(context, ytState.videoRef.canonicalWatchUrl) },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("youtube_external_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = "Open in YouTube app",
            tint = Color.White,
          )
        }

        IconButton(
          onClick = viewModel::toggleCurrentFavorite,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_favorite_button"),
        ) {
          val isFav = ytState.videoItem.isFavorite
          Icon(
            imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = "Toggle favorite",
            tint = if (isFav) MaterialTheme.colorScheme.secondary else Color.White,
          )
        }

        IconButton(
          onClick = { showInfoSheet = true },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_info_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = "Video info",
            tint = Color.White,
          )
        }
      }
    }

    // Generic website WebView error card
    val genericWebError = webState?.errorMessage
    if (webState != null && genericWebError != null && !isInPipMode) {
      Surface(
        modifier =
          Modifier.align(Alignment.Center)
            .padding(24.dp)
            .widthIn(max = 440.dp)
            .testTag("player_error_card"),
        shape = MaterialTheme.shapes.large,
        color = Color(0xEB151520),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp),
          )
          Text(
            text = "Web Video Notice",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = genericWebError,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.84f),
            textAlign = TextAlign.Center,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilledTonalButton(
              onClick = viewModel::retryNativeFromWebPlayer,
              modifier = Modifier.height(48.dp),
            ) {
              Text("Try SW Native")
            }
            Button(
              onClick = viewModel::retryWebPlayback,
              modifier = Modifier.height(48.dp).testTag("player_retry_button"),
            ) {
              Text("Reload")
            }
          }
          FilledTonalButton(
            onClick = { openExternalBrowserUrl(context, webState.pageUrl) },
            modifier = Modifier.height(48.dp),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Open in Browser")
          }
        }
      }
    }

    // Compact top overlay bar for Generic Web Video mode
    if (webState != null && !isInPipMode) {
      Row(
        modifier =
          Modifier.align(Alignment.TopCenter)
            .fillMaxWidth()
            .background(
              Brush.verticalGradient(
                colors = listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
              )
            )
            .safeDrawingPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            viewModel.onLeavePlayer(preservePlayer = preservePlayerOnBack)
            onNavigateBack()
          },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back to gallery",
            tint = Color.White,
          )
        }

        Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
          Text(
            text = webState.resolvedTitle ?: webState.videoItem.title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = listOfNotNull("Web Player", webState.videoItem.folderName).joinToString(" • "),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        IconButton(
          onClick = viewModel::retryNativeFromWebPlayer,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("web_try_native_sw_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Public,
            contentDescription = "Try native SW player",
            tint = Color.White,
          )
        }

        IconButton(
          onClick = viewModel::retryWebPlayback,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("web_reload_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Reload page",
            tint = Color.White,
          )
        }

        IconButton(
          onClick = { openExternalBrowserUrl(context, webState.pageUrl) },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("web_external_browser_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = "Open in browser",
            tint = Color.White,
          )
        }

        IconButton(
          onClick = viewModel::toggleCurrentFavorite,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_favorite_button"),
        ) {
          val isFav = webState.videoItem.isFavorite
          Icon(
            imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = "Toggle favorite",
            tint = if (isFav) MaterialTheme.colorScheme.secondary else Color.White,
          )
        }

        IconButton(
          onClick = { showInfoSheet = true },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_info_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = "Video info",
            tint = Color.White,
          )
        }
      }
    }

    // Fatal playback / decoder error overlay
    val playerError = playback.playerError
    if (!isYouTubeMode && !uiState.isLoadingSource && playerError != null && !isInPipMode) {
      val currentStreamVideo = playback.currentVideo
      val isNetworkStream = currentStreamVideo?.sourceType == VideoSourceType.NETWORK_STREAM
      val isYouTubeUri = currentStreamVideo?.let { YouTubeUrlParser.isYouTubeUrl(it.uri) } == true
      val isHttpWebUri =
        currentStreamVideo?.uri?.startsWith("http", ignoreCase = true) == true
      Surface(
        modifier =
          Modifier.align(Alignment.Center)
            .padding(24.dp)
            .widthIn(max = 440.dp)
            .testTag("player_error_card"),
        shape = MaterialTheme.shapes.large,
        color = Color(0xEB151520),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
      ) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp),
          )
          Text(
            text = playback.errorTitle ?: "Playback Interrupted",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            textAlign = TextAlign.Center,
          )
          Text(
            text = playerError.message,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.84f),
            textAlign = TextAlign.Center,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (playback.canRetryWithSoftwareDecoder) {
              FilledTonalButton(
                onClick = viewModel::retryWithSoftwareDecoder,
                modifier = Modifier.height(48.dp).testTag("player_software_fallback_button"),
              ) {
                Text("Try Software Decoder")
              }
            }
            if (playerError.isRetryable || isNetworkStream) {
              Button(
                onClick = viewModel::retry,
                modifier = Modifier.height(48.dp).testTag("player_retry_button"),
              ) {
                Text("Retry Playback")
              }
            }
          }
          if (isYouTubeUri) {
            FilledTonalButton(
              onClick = viewModel::openYouTubeWebFallback,
              modifier = Modifier.height(48.dp).testTag("player_youtube_web_fallback_button"),
            ) {
              Text("Open Web Fallback")
            }
          } else if (isNetworkStream && isHttpWebUri) {
            FilledTonalButton(
              onClick = { viewModel.openWebPlayerFallback(currentStreamVideo) },
              modifier = Modifier.height(48.dp).testTag("player_web_fallback_button"),
            ) {
              Text("Open Web Player")
            }
          }
        }
      }
    }

    // Locked mode minimal unlock button
    AnimatedVisibility(
      visible = !isYouTubeMode && controlsVisible && isLocked && !isInPipMode,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(16.dp),
    ) {
      Surface(shape = CircleShape, color = CinemaHudScrim) {
        IconButton(
          onClick = { isLocked = false },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("player_unlock_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = "Unlock player controls",
            tint = Color.White,
          )
        }
      }
    }

    // Full interactive HUD
    AnimatedVisibility(
      visible = !isYouTubeMode && controlsVisible && !isLocked && !isInPipMode,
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
                    Color.Black.copy(alpha = 0.76f),
                    Color.Transparent,
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.86f),
                  )
              )
            )
            .safeDrawingPadding()
            .padding(horizontal = 12.dp, vertical = if (isCompactHeight) 4.dp else 8.dp)
      ) {
        // Top Bar
        Row(
          modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = {
              viewModel.onLeavePlayer(preservePlayer = preservePlayerOnBack)
              onNavigateBack()
            },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = "Back to gallery",
              tint = Color.White,
            )
          }

          Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
            Text(
              text = playback.currentVideo?.title ?: "Aura Player",
              style = MaterialTheme.typography.titleMedium,
              color = Color.White,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val queueLabel =
              if (playback.queue.size > 1) "${playback.currentIndex + 1}/${playback.queue.size}"
              else null
            val resBadge =
              Formatters.formatResolutionBadge(playback.videoWidth, playback.videoHeight)
            val codecBadge =
              playback.videoCodecMime?.let {
                PlaybackErrorClassifier.formatCodecLabel(it, playback.videoCodecFourCc)
              }
            val bitrateBadge =
              if (playback.activeVideoBitrateKbps > 0 &&
                playback.currentVideo?.sourceType == VideoSourceType.NETWORK_STREAM
              ) {
                TrackInspector.formatBitrate(playback.activeVideoBitrateKbps * 1000)
              } else null
            val decoderBadge =
              when {
                playback.decoderMode == DecoderMode.SOFTWARE_FALLBACK -> "SW"
                playback.activeDecoderName != null ->
                  if (playback.isHardwareDecoder) "HW" else "SW"
                else -> null
              }
            val liveBadge = if (playback.isCurrentItemLive) "LIVE" else null
            val bgAudioBadge = if (uiState.settings.backgroundAudioPlayback) "BG Audio" else null
            val metaText =
              listOfNotNull(
                liveBadge,
                bgAudioBadge,
                playback.streamProtocolBadge,
                playback.currentVideo?.folderName,
                queueLabel,
                resBadge,
                bitrateBadge,
                codecBadge,
                decoderBadge,
              ).joinToString(" • ")

            if (metaText.isNotEmpty()) {
              Text(
                text = metaText,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }

          if (pipSupported) {
            IconButton(
              onClick = {
                if (isSpeedBoostActive) {
                  viewModel.setPlaybackSpeed(preBoostSpeed)
                  isSpeedBoostActive = false
                }
                controlsVisible = false
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                onRequestEnterPip(
                  playback.videoWidth,
                  playback.videoHeight,
                  playback.isPlaying,
                  videoSurfaceBounds,
                  uiState.settings.doubleTapSeekSeconds,
                )
              },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("player_pip_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.PictureInPictureAlt,
                contentDescription = stringResource(R.string.action_enter_pip),
                tint = Color.White,
              )
            }
          }

          IconButton(
            onClick = {
              trackSheetInitialTab = 0
              showTrackSheet = true
            },
            modifier =
              Modifier.minimumInteractiveComponentSize().testTag("player_subtitles_button"),
          ) {
            Icon(
              imageVector =
                if (playback.subtitlesEnabled) Icons.Rounded.Subtitles
                else Icons.Rounded.SubtitlesOff,
              contentDescription = "Subtitles and captions",
              tint =
                if (playback.subtitlesEnabled && playback.subtitleTracks.any { it.isSelected }) {
                  MaterialTheme.colorScheme.secondary
                } else {
                  Color.White
                },
            )
          }

          IconButton(
            onClick = {
              trackSheetInitialTab = 1
              showTrackSheet = true
            },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_audio_tracks_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Audiotrack,
              contentDescription = "Audio tracks",
              tint =
                if (playback.audioTracks.size > 1) MaterialTheme.colorScheme.secondary
                else Color.White,
            )
          }

          IconButton(
            onClick = viewModel::toggleCurrentFavorite,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_favorite_button"),
          ) {
            val isFav = playback.currentVideo?.isFavorite == true
            Icon(
              imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
              contentDescription = "Toggle favorite",
              tint = if (isFav) MaterialTheme.colorScheme.secondary else Color.White,
            )
          }

          IconButton(
            onClick = { showInfoSheet = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_info_button"),
          ) {
            Icon(
              imageVector = Icons.Outlined.Info,
              contentDescription = "Video info",
              tint = Color.White,
            )
          }
        }

        // Center Transport Row
        val transportGap = if (isCompactHeight) 14.dp else 18.dp
        val transportIconSize = if (isCompactHeight) 28.dp else 32.dp
        val playButtonSize = if (isCompactHeight) 56.dp else 68.dp

        Row(
          modifier = Modifier.align(Alignment.Center),
          horizontalArrangement = Arrangement.spacedBy(transportGap),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = viewModel::previous,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_prev_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.SkipPrevious,
              contentDescription = "Previous video",
              tint = Color.White,
              modifier = Modifier.size(transportIconSize),
            )
          }

          IconButton(
            onClick = viewModel::seekBackward,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_replay_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Replay10,
              contentDescription = "Seek backward",
              tint = Color.White,
              modifier = Modifier.size(transportIconSize),
            )
          }

          Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
            modifier = Modifier.size(playButtonSize),
          ) {
            IconButton(
              onClick = viewModel::togglePlayPause,
              modifier = Modifier.fillMaxSize().testTag("player_play_pause_button"),
            ) {
              Icon(
                imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (playback.isPlaying) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(if (isCompactHeight) 32.dp else 38.dp),
              )
            }
          }

          IconButton(
            onClick = viewModel::seekForward,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_forward_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Forward10,
              contentDescription = "Seek forward",
              tint = Color.White,
              modifier = Modifier.size(transportIconSize),
            )
          }

          IconButton(
            onClick = viewModel::next,
            enabled = playback.hasNext,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("player_next_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.SkipNext,
              contentDescription = "Next video",
              tint = if (playback.hasNext) Color.White else Color.White.copy(alpha = 0.35f),
              modifier = Modifier.size(transportIconSize),
            )
          }
        }

        // Bottom Scrubber & Cinema Utilities
        Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
          var isDragging by remember { mutableStateOf(false) }
          var dragPosition by remember { mutableFloatStateOf(0f) }
          val duration = playback.durationMs.coerceAtLeast(1L)
          val sliderValue =
            if (isDragging) dragPosition
            else (playback.currentPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val displayPos =
              if (isDragging) (dragPosition * duration).toLong() else playback.currentPositionMs
            Text(
              text = Formatters.formatDuration(displayPos),
              style = MaterialTheme.typography.labelMedium,
              color = Color.White,
            )
            if (playback.isCurrentItemLive) {
              Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
              ) {
                Text(
                  text = "LIVE",
                  style = MaterialTheme.typography.labelSmall,
                  color = Color.White,
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
              }
            } else {
              Text(
                text = Formatters.formatDuration(playback.durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.8f),
              )
            }
          }

          Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (!playback.isCurrentItemLive && playback.durationMs > 0L) {
              val bufferedFraction =
                (playback.bufferedPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
              if (bufferedFraction > 0f) {
                LinearProgressIndicator(
                  progress = { bufferedFraction },
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(2.dp),
                  color = Color.White.copy(alpha = 0.42f),
                  trackColor = Color.Transparent,
                )
              }
            }

            Slider(
              value = sliderValue,
              onValueChange = {
                isDragging = true
                dragPosition = it
              },
              onValueChangeFinished = {
                viewModel.seekTo((dragPosition * duration).toLong())
                isDragging = false
              },
              colors =
                SliderDefaults.colors(
                  thumbColor = MaterialTheme.colorScheme.secondary,
                  activeTrackColor = MaterialTheme.colorScheme.primary,
                  inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                ),
              modifier = Modifier.fillMaxWidth().testTag("player_seek_slider"),
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Box {
                IconButton(
                  onClick = { showSpeedMenu = true },
                  modifier =
                    Modifier.minimumInteractiveComponentSize().testTag("player_speed_button"),
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                      imageVector = Icons.Rounded.Speed,
                      contentDescription = "Playback speed",
                      tint = Color.White,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = "${playback.playbackSpeed}x",
                      style = MaterialTheme.typography.labelMedium,
                      color = Color.White,
                    )
                  }
                }
                DropdownMenu(
                  expanded = showSpeedMenu,
                  onDismissRequest = { showSpeedMenu = false },
                ) {
                  listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                    DropdownMenuItem(
                      text = {
                        Text(
                          text = "${speed}x",
                          color =
                            if (playback.playbackSpeed == speed) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                      },
                      onClick = {
                        viewModel.setPlaybackSpeed(speed)
                        showSpeedMenu = false
                      },
                    )
                  }
                }
              }

              IconButton(
                onClick = viewModel::cycleRepeatMode,
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("player_repeat_button"),
              ) {
                val repeatIcon =
                  if (playback.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne
                  else Icons.Rounded.Repeat
                val repeatTint =
                  if (playback.repeatMode == Player.REPEAT_MODE_OFF) Color.White.copy(alpha = 0.65f)
                  else MaterialTheme.colorScheme.secondary
                Icon(
                  imageVector = repeatIcon,
                  contentDescription = "Cycle repeat mode",
                  tint = repeatTint,
                )
              }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
              IconButton(
                onClick = {
                  trackSheetInitialTab = 2
                  showTrackSheet = true
                },
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("player_quality_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.HighQuality,
                  contentDescription = "Stream quality and adaptive bitrate",
                  tint =
                    if (playback.hasManualVideoQualityOverride) MaterialTheme.colorScheme.secondary
                    else Color.White,
                )
              }

              Box {
                IconButton(
                  onClick = { showAspectMenu = true },
                  modifier =
                    Modifier.minimumInteractiveComponentSize().testTag("player_aspect_button"),
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                      imageVector = Icons.Rounded.AspectRatio,
                      contentDescription = "Aspect ratio (${playback.aspectMode.label})",
                      tint = Color.White,
                      modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = playback.aspectMode.label,
                      style = MaterialTheme.typography.labelSmall,
                      color = Color.White,
                    )
                  }
                }
                DropdownMenu(
                  expanded = showAspectMenu,
                  onDismissRequest = { showAspectMenu = false },
                ) {
                  AspectResizeMode.entries.forEach { mode ->
                    DropdownMenuItem(
                      text = {
                        Text(
                          text = mode.label,
                          color =
                            if (playback.aspectMode == mode) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                      },
                      onClick = {
                        viewModel.setAspectMode(mode)
                        centerFeedbackText = mode.label
                        showAspectMenu = false
                      },
                    )
                  }
                }
              }

              IconButton(
                onClick = {
                  val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                  activity?.requestedOrientation =
                    if (isLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                },
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("player_rotate_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ScreenRotation,
                  contentDescription = "Rotate screen",
                  tint = Color.White,
                )
              }

              IconButton(
                onClick = { isLocked = true },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("player_lock_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.LockOpen,
                  contentDescription = "Lock controls",
                  tint = Color.White,
                )
              }
            }
          }
        }
      }
    }
  }

  val activeVideo = ytState?.videoItem ?: webState?.videoItem ?: playback.currentVideo
  if (showInfoSheet && activeVideo != null && !isInPipMode) {
    VideoInfoSheet(
      video = activeVideo,
      activeDecoderName =
        when {
          ytState != null -> "YouTube WebView Player"
          webState != null -> "Web Video Player"
          else -> playback.activeDecoderName
        },
      isHardwareDecoder = playback.isHardwareDecoder,
      videoCodecMime = playback.videoCodecMime,
      videoCodecFourCc = playback.videoCodecFourCc,
      droppedFramesCount = playback.droppedFramesCount,
      firstFrameLatencyMs = playback.firstFrameLatencyMs,
      videoDiagnostics = playback.videoDiagnostics,
      onSwitchSurfaceMode = { nextMode -> viewModel.setSurfaceMode(nextMode) },
      preferSoftwareDecoder =
        playback.decoderMode == DecoderMode.SOFTWARE_FALLBACK || !playback.isHardwareDecoder,
      onToggleSoftwareDecoder = { useSw ->
        showInfoSheet = false
        viewModel.setPreferSoftwareDecoder(useSw)
      },
      onDismiss = { showInfoSheet = false },
    )
  }

  if (!isYouTubeMode && showTrackSheet && !isInPipMode) {
    TrackSelectionSheet(
      audioTracks = playback.audioTracks,
      subtitleTracks = playback.subtitleTracks,
      videoQualities = playback.videoQualities,
      subtitlesEnabled = playback.subtitlesEnabled,
      subtitleDelayMs = playback.subtitleDelayMs,
      hasManualAudioOverride = playback.hasManualAudioOverride,
      hasManualVideoQualityOverride = playback.hasManualVideoQualityOverride,
      activeVideoBitrateKbps = playback.activeVideoBitrateKbps,
      settings = uiState.settings,
      initialTab = trackSheetInitialTab,
      onSelectAudioTrack = viewModel::selectAudioTrack,
      onResetAudioAuto = viewModel::resetAudioTrackToAuto,
      onSelectVideoQuality = viewModel::selectVideoQuality,
      onResetVideoQualityToAuto = viewModel::resetVideoQualityToAuto,
      onSetSubtitlesEnabled = viewModel::setSubtitlesEnabled,
      onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
      onPickExternalSubtitle = { safSubtitlePicker.launch(arrayOf("*/*")) },
      onAdjustSubtitleDelayMs = viewModel::adjustSubtitleDelayMs,
      onResetSubtitleDelay = viewModel::resetSubtitleDelay,
      onSetSubtitleFontSize = viewModel::setSubtitleFontSize,
      onSetSubtitleTextColor = viewModel::setSubtitleTextColor,
      onSetSubtitleBackgroundStyle = viewModel::setSubtitleBackgroundStyle,
      onDismiss = { showTrackSheet = false },
    )
  }
}

@OptIn(UnstableApi::class)
@Composable
internal fun AuraVideoPlayerSurface(
  player: Player?,
  surfaceMode: VideoSurfaceMode,
  resizeMode: Int,
  modifier: Modifier = Modifier,
  onSurfaceStateChanged: (attached: Boolean, width: Int, height: Int, mode: VideoSurfaceMode, reason: String?) -> Unit,
) {
  val latestSurfaceCallback by rememberUpdatedState(onSurfaceStateChanged)
  val latestPlayer by rememberUpdatedState(player)
  var currentPlayerView by remember(surfaceMode) { mutableStateOf<PlayerView?>(null) }

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    currentPlayerView?.onResume()
  }
  LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
    currentPlayerView?.onPause()
  }

  key(surfaceMode) {
    AndroidView(
      modifier = modifier.testTag("player_video_surface"),
      factory = { ctx ->
        val layoutRes =
          when (surfaceMode) {
            VideoSurfaceMode.SURFACE_VIEW -> R.layout.aura_player_surface_view
            VideoSurfaceMode.TEXTURE_VIEW -> R.layout.aura_player_texture_view
          }
        val inflated =
          LayoutInflater.from(ctx).inflate(layoutRes, null, false) as PlayerView
        inflated.apply {
          layoutParams =
            ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
          useController = false
          setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
          setShutterBackgroundColor(AndroidColor.TRANSPARENT)
          setKeepContentOnPlayerReset(false)
          subtitleView?.visibility = View.GONE
          if (Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setEnableComposeSurfaceSyncWorkaround(true)
          }
          isClickable = false
          isFocusable = false
          this.resizeMode = resizeMode
          this.player = latestPlayer

          val videoSurface = videoSurfaceView
          val layoutListener =
            View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
              val w = right - left
              val h = bottom - top
              val attached =
                when (videoSurface) {
                  is SurfaceView -> videoSurface.holder.surface?.isValid == true
                  is TextureView -> videoSurface.isAvailable
                  else -> isAttachedToWindow && w > 0 && h > 0
                }
              latestSurfaceCallback(attached, w, h, surfaceMode, "playerViewLayout:${w}x$h")
            }
          addOnLayoutChangeListener(layoutListener)
          setTag(R.id.aura_player_layout_listener_tag, layoutListener)

          if (videoSurface is SurfaceView) {
            val holderCallback =
              object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                  val valid = holder.surface?.isValid == true
                  val w = videoSurface.width.takeIf { it > 0 } ?: holder.surfaceFrame.width()
                  val h = videoSurface.height.takeIf { it > 0 } ?: holder.surfaceFrame.height()
                  latestSurfaceCallback(valid, w, h, surfaceMode, "surfaceCreated:${w}x$h")
                }

                override fun surfaceChanged(
                  holder: SurfaceHolder,
                  format: Int,
                  width: Int,
                  height: Int,
                ) {
                  val valid = holder.surface?.isValid == true
                  latestSurfaceCallback(valid, width, height, surfaceMode, "surfaceChanged:${width}x$height")
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                  latestSurfaceCallback(false, 0, 0, surfaceMode, "surfaceDestroyed")
                }
              }
            videoSurface.holder.addCallback(holderCallback)
            setTag(R.id.aura_player_holder_callback_tag, holderCallback)
          }
        }.also { createdView ->
          currentPlayerView = createdView
        }
      },
      update = { playerView ->
        currentPlayerView = playerView
        if (playerView.resizeMode != resizeMode) {
          playerView.resizeMode = resizeMode
        }
        playerView.subtitleView?.visibility = View.GONE
        if (playerView.player !== player) {
          playerView.player = player
        }
        val videoSurface = playerView.videoSurfaceView
        if (videoSurface is TextureView) {
          val w = videoSurface.width.takeIf { it > 0 } ?: playerView.width
          val h = videoSurface.height.takeIf { it > 0 } ?: playerView.height
          if (videoSurface.isAvailable && w > 0 && h > 0) {
            latestSurfaceCallback(true, w, h, surfaceMode, "textureUpdateAvailable:${w}x$h")
          }
        } else if (videoSurface is SurfaceView) {
          val valid = videoSurface.holder.surface?.isValid == true
          val w = videoSurface.width.takeIf { it > 0 } ?: playerView.width
          val h = videoSurface.height.takeIf { it > 0 } ?: playerView.height
          if (valid && w > 0 && h > 0) {
            latestSurfaceCallback(true, w, h, surfaceMode, "surfaceUpdateValid:${w}x$h")
          }
        }
      },
      onRelease = { playerView ->
        (playerView.getTag(R.id.aura_player_layout_listener_tag) as? View.OnLayoutChangeListener)
          ?.let { playerView.removeOnLayoutChangeListener(it) }
        val videoSurface = playerView.videoSurfaceView
        if (videoSurface is SurfaceView) {
          (playerView.getTag(R.id.aura_player_holder_callback_tag) as? SurfaceHolder.Callback)
            ?.let { videoSurface.holder.removeCallback(it) }
        }
        if (playerView.player === latestPlayer) {
          playerView.player = null
        }
        if (currentPlayerView === playerView) {
          currentPlayerView = null
        }
      },
    )
  }

  // Poll TextureView availability shortly after attachment without replacing PlayerView's internal SurfaceTextureListener
  LaunchedEffect(currentPlayerView, surfaceMode) {
    val pv = currentPlayerView ?: return@LaunchedEffect
    val tv = pv.videoSurfaceView as? TextureView ?: return@LaunchedEffect
    repeat(10) {
      val w = tv.width.takeIf { it > 0 } ?: pv.width
      val h = tv.height.takeIf { it > 0 } ?: pv.height
      if (tv.isAvailable && w > 0 && h > 0) {
        latestSurfaceCallback(true, w, h, surfaceMode, "textureReady:${w}x$h")
        return@LaunchedEffect
      }
      delay(60L)
    }
  }
}

@OptIn(UnstableApi::class)
private fun toCaptionStyleCompat(settings: PlaybackSettings): CaptionStyleCompat {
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
