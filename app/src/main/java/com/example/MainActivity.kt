package com.example

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.configureAppCheck
import com.example.navigation.AuraAppScaffold
import com.example.player.PipController
import com.example.ui.MainViewModel
import com.example.ui.theme.AuraGalleryTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

  private val mainViewModel: MainViewModel by viewModels()
  private val isInPipModeState = MutableStateFlow(false)

  private var isPlayerScreenActive: Boolean = false
  private var shouldAutoEnterPipOnLeave: Boolean = false
  private var latestPipParams: PictureInPictureParams? = null
  private var isPipReceiverRegistered: Boolean = false

  private val pipControlReceiver by lazy {
    PipController.createControlReceiver { command ->
      val seekSec = mainViewModel.settings.value.doubleTapSeekSeconds
      PipController.dispatchCommand(
        command = command,
        playerManager = mainViewModel.playerManager,
        seekSeconds = seekSec,
      )
    }
  }

  @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    configureAppCheck(this, intent)
    enableEdgeToEdge()
    handleIncomingIntent(intent)

    setContent {
      val settings by mainViewModel.settings.collectAsStateWithLifecycle()
      val isInPipMode by isInPipModeState.collectAsStateWithLifecycle()
      val widthSizeClass = calculateWindowSizeClass(this).widthSizeClass
      var isPlayerActive by remember { mutableStateOf(false) }

      AuraGalleryTheme(
        themeMode = settings.themeMode,
        dynamicColor = settings.dynamicColor,
        forceDarkSystemBars = isPlayerActive,
      ) {
        AuraAppScaffold(
          widthSizeClass = widthSizeClass,
          mainViewModel = mainViewModel,
          playerManager = mainViewModel.playerManager,
          errorEvents = mainViewModel.errorEvents,
          externalVideoOpen = mainViewModel.externalVideoOpen,
          isInPipMode = isInPipMode,
          onPlayerScreenActiveChanged = { active ->
            isPlayerActive = active
            isPlayerScreenActive = active
            if (!active) {
              shouldAutoEnterPipOnLeave = false
              disableAutoEnterPipIfNeeded()
            }
          },
          onUpdatePipParams = { videoWidth, videoHeight, isPlaying, sourceRect, autoEnterEnabled, seekSeconds ->
            syncPipParams(
              videoWidth = videoWidth,
              videoHeight = videoHeight,
              isPlaying = isPlaying,
              sourceRectHint = sourceRect,
              autoEnterEnabled = autoEnterEnabled,
              seekSeconds = seekSeconds,
            )
          },
          onRequestEnterPip = { videoWidth, videoHeight, isPlaying, sourceRect, seekSeconds ->
            enterPlayerPipMode(
              videoWidth = videoWidth,
              videoHeight = videoHeight,
              isPlaying = isPlaying,
              sourceRectHint = sourceRect,
              seekSeconds = seekSeconds,
            )
          },
        )
      }
    }
  }

  override fun onStart() {
    super.onStart()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isPipReceiverRegistered) {
      ContextCompat.registerReceiver(
        this,
        pipControlReceiver,
        IntentFilter(PipController.ACTION_PIP_CONTROL),
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
      isPipReceiverRegistered = true
    }
  }

  override fun onStop() {
    if (isPipReceiverRegistered) {
      runCatching { unregisterReceiver(pipControlReceiver) }
      isPipReceiverRegistered = false
    }
    super.onStop()
    if (
      (isPlayerScreenActive || mainViewModel.isAnyPlaybackActive()) &&
        !isInPipModeState.value &&
        !isChangingConfigurations
    ) {
      mainViewModel.onBackgroundedWithoutPip()
    }
  }

  override fun onResume() {
    super.onResume()
    mainViewModel.onAppResumed()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
        isPlayerScreenActive &&
        shouldAutoEnterPipOnLeave &&
        !isInPipModeState.value &&
        PipController.isPipSupported(this)
    ) {
      val state = mainViewModel.playerManager.state.value
      enterPlayerPipMode(
        videoWidth = state.videoWidth,
        videoHeight = state.videoHeight,
        isPlaying = state.isPlaying,
        sourceRectHint = null,
        seekSeconds = mainViewModel.settings.value.doubleTapSeekSeconds,
      )
    }
  }

  @Suppress("DEPRECATION")
  override fun onPictureInPictureModeChanged(
    isInPictureInPictureMode: Boolean,
    newConfig: Configuration,
  ) {
    super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
    isInPipModeState.value = isInPictureInPictureMode
    if (isInPictureInPictureMode) {
      requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    } else if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
      mainViewModel.onBackgroundedWithoutPip()
    }
  }

  override fun onDestroy() {
    if (isPipReceiverRegistered) {
      runCatching { unregisterReceiver(pipControlReceiver) }
      isPipReceiverRegistered = false
    }
    if (isFinishing) {
      mainViewModel.releasePlayerOnExit()
    }
    super.onDestroy()
  }

  private fun syncPipParams(
    videoWidth: Int,
    videoHeight: Int,
    isPlaying: Boolean,
    sourceRectHint: Rect?,
    autoEnterEnabled: Boolean,
    seekSeconds: Int,
  ) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !PipController.isPipSupported(this)) return
    shouldAutoEnterPipOnLeave = autoEnterEnabled && isPlayerScreenActive && isPlaying
    val params =
      PipController.buildParams(
        context = this,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        isPlaying = isPlaying,
        sourceRectHint = sourceRectHint,
        autoEnterEnabled = shouldAutoEnterPipOnLeave,
        seekSeconds = seekSeconds,
      )
    latestPipParams = params
    runCatching { setPictureInPictureParams(params) }
  }

  private fun disableAutoEnterPipIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && PipController.isPipSupported(this)) {
      val cleared =
        PipController.buildParams(
          context = this,
          videoWidth = 16,
          videoHeight = 9,
          isPlaying = false,
          sourceRectHint = null,
          autoEnterEnabled = false,
        )
      runCatching { setPictureInPictureParams(cleared) }
    }
  }

  private fun enterPlayerPipMode(
    videoWidth: Int,
    videoHeight: Int,
    isPlaying: Boolean,
    sourceRectHint: Rect?,
    seekSeconds: Int,
  ): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !PipController.isPipSupported(this)) return false
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    val params =
      PipController.buildParams(
        context = this,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        isPlaying = isPlaying,
        sourceRectHint = sourceRectHint,
        autoEnterEnabled = shouldAutoEnterPipOnLeave,
        seekSeconds = seekSeconds,
      )
    latestPipParams = params
    return runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
  }

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent == null) return
    if (intent.getBooleanExtra(PipController.EXTRA_RESUME_ACTIVE_PLAYBACK, false)) {
      intent.removeExtra(PipController.EXTRA_RESUME_ACTIVE_PLAYBACK)
      mainViewModel.openActivePlaybackSession()
      return
    }
    if (intent.action == Intent.ACTION_VIEW) {
      intent.data?.let { uri -> mainViewModel.handleExternalVideoUri(uri) }
    }
  }
}
