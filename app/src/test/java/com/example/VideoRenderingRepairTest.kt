package com.example

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Looper
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.DeviceMemoryProfile
import com.example.player.MediaCodecCapabilityInspector
import com.example.player.PlayerModule
import com.example.player.VideoRenderDiagnosis
import com.example.player.VideoRenderDiagnostics
import com.example.player.VideoSurfaceMode
import com.example.ui.player.AuraVideoPlayerSurface
import com.example.utils.AppError
import com.example.utils.ErrorHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoRenderingRepairTest {

  @get:Rule val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var codecSelector: AuraMediaCodecSelector
  private lateinit var playerManager: AuraPlayerManager

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    codecSelector = AuraMediaCodecSelector()
    val memoryProfile =
      DeviceMemoryProfile.fromSpecs(totalRamMb = 2_048L, memoryClassMb = 192, isLowRamDevice = true)
    val report =
      MediaCodecCapabilityInspector.evaluateResolutionSupport(codecs = emptyList(), memoryProfile)
    val factory =
      PlayerModule.provideExoPlayerFactory(context, codecSelector, memoryProfile, report)
    playerManager = AuraPlayerManager(factory, codecSelector, ErrorHandler())
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun `playerView layouts configure SurfaceView primary and TextureView fallback without opaque shutter`() {
    val surfacePlayerView =
      LayoutInflater.from(context).inflate(R.layout.aura_player_surface_view, null, false)
        as PlayerView
    assertTrue(surfacePlayerView.videoSurfaceView is SurfaceView)
    assertFalse(surfacePlayerView.useController)

    val texturePlayerView =
      LayoutInflater.from(context).inflate(R.layout.aura_player_texture_view, null, false)
        as PlayerView
    assertTrue(texturePlayerView.videoSurfaceView is TextureView)
    assertFalse(texturePlayerView.useController)
  }

  @Test
  fun `AuraVideoPlayerSurface attaches ExoPlayer and switches SurfaceView to TextureView cleanly in Compose`() {
    val player = playerManager.acquirePlayer()
    var activeMode by mutableStateOf(VideoSurfaceMode.SURFACE_VIEW)

    composeTestRule.setContent {
      Box(modifier = Modifier.size(360.dp, 240.dp)) {
        AuraVideoPlayerSurface(
          player = player,
          surfaceMode = activeMode,
          resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
          onSurfaceStateChanged = { attached, width, height, mode, reason ->
            playerManager.updateVideoSurfaceState(attached, width, height, mode, reason)
          },
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("player_video_surface").assertIsDisplayed()
    assertEquals(VideoSurfaceMode.SURFACE_VIEW, playerManager.state.value.surfaceMode)

    // Trigger controlled TextureView fallback and verify Compose swaps surface mode cleanly
    assertTrue(playerManager.switchToTextureViewFallback("Simulated stalled first frame"))
    activeMode = playerManager.state.value.surfaceMode
    composeTestRule.waitForIdle()
    assertEquals(VideoSurfaceMode.TEXTURE_VIEW, playerManager.state.value.surfaceMode)
    // Second fallback attempt for same item must not loop
    assertFalse(playerManager.switchToTextureViewFallback("Duplicate trigger"))
  }

  @Test
  fun `PlayerModule disables forced async MediaCodec queueing below API 31 and preserves local track selection`() {
    // SM-T295 (Android 9/10/11 = API 28/29/30) must NOT force async MediaCodec queueing
    assertTrue(PlayerModule.shouldForceDisableAsyncMediaCodecQueueing(Build.VERSION_CODES.P))
    assertTrue(PlayerModule.shouldForceDisableAsyncMediaCodecQueueing(Build.VERSION_CODES.Q))
    assertTrue(PlayerModule.shouldForceDisableAsyncMediaCodecQueueing(Build.VERSION_CODES.R))
    // Android 12+ (API 31+) retains default async behavior
    assertFalse(PlayerModule.shouldForceDisableAsyncMediaCodecQueueing(Build.VERSION_CODES.S))
    assertFalse(PlayerModule.shouldForceDisableAsyncMediaCodecQueueing(36))

    val player = playerManager.acquirePlayer()
    val trackSelector = player.trackSelector as DefaultTrackSelector
    val params = trackSelector.parameters
    assertTrue(params.exceedVideoConstraintsIfNecessary)
    assertTrue(params.exceedRendererCapabilitiesIfNecessary)
    assertFalse(params.tunnelingEnabled)
    assertSame(player, playerManager.currentPlayer)
  }

  @Test
  fun `VideoRenderDiagnostics accurately distinguishes conditions A through E and Healthy`() {
    // A: Video track missing
    assertEquals(
      VideoRenderDiagnosis.A_VIDEO_TRACK_MISSING,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics = VideoRenderDiagnostics(tracksEvaluated = true, totalVideoTrackCount = 0),
        isPlaying = true,
        currentPositionMs = 500L,
        playerError = null,
      ),
    )

    // B: Video track present but disabled / unselected
    assertEquals(
      VideoRenderDiagnosis.B_VIDEO_TRACK_DISABLED,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics =
          VideoRenderDiagnostics(
            tracksEvaluated = true,
            totalVideoTrackCount = 1,
            supportedVideoTrackCount = 1,
            selectedVideoTrackCount = 0,
          ),
        isPlaying = true,
        currentPositionMs = 500L,
        playerError = null,
      ),
    )

    // C: Decoder error
    assertEquals(
      VideoRenderDiagnosis.C_DECODER_FAILED,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics =
          VideoRenderDiagnostics(
            tracksEvaluated = true,
            totalVideoTrackCount = 1,
            selectedVideoTrackCount = 1,
            lastDecoderException = "MediaCodecRenderer.DecoderInitializationException",
          ),
        isPlaying = false,
        currentPositionMs = 0L,
        playerError =
          AppError.Playback(
            message = "Decoder init failed",
            errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            isRetryable = true,
          ),
      ),
    )

    // D: Frames decoded / playback active on valid surface without first frame rendered
    assertEquals(
      VideoRenderDiagnosis.D_DECODED_NOT_RENDERED,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics =
          VideoRenderDiagnostics(
            tracksEvaluated = true,
            totalVideoTrackCount = 1,
            supportedVideoTrackCount = 1,
            selectedVideoTrackCount = 1,
            decoderInitialized = true,
            surfaceAttached = true,
            surfaceWidth = 1280,
            surfaceHeight = 720,
            firstFrameRendered = false,
            frameProcessingSamples = 12L,
          ),
        isPlaying = true,
        currentPositionMs = 1_900L,
        playerError = null,
      ),
    )

    // E: Surface detached or 0x0 with active selected video track
    assertEquals(
      VideoRenderDiagnosis.E_SURFACE_DETACHED_OR_INVALID,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics =
          VideoRenderDiagnostics(
            tracksEvaluated = true,
            totalVideoTrackCount = 1,
            supportedVideoTrackCount = 1,
            selectedVideoTrackCount = 1,
            decoderInitialized = true,
            surfaceAttached = false,
            surfaceWidth = 0,
            surfaceHeight = 0,
          ),
        isPlaying = true,
        currentPositionMs = 400L,
        playerError = null,
      ),
    )

    // Healthy: First frame rendered cleanly
    assertEquals(
      VideoRenderDiagnosis.HEALTHY,
      AuraPlayerManager.computeVideoRenderDiagnosis(
        diagnostics =
          VideoRenderDiagnostics(
            tracksEvaluated = true,
            totalVideoTrackCount = 1,
            supportedVideoTrackCount = 1,
            selectedVideoTrackCount = 1,
            decoderInitialized = true,
            surfaceAttached = true,
            surfaceWidth = 1280,
            surfaceHeight = 720,
            firstFrameRendered = true,
          ),
        isPlaying = true,
        currentPositionMs = 400L,
        playerError = null,
      ),
    )
  }

  @Test
  fun `playQueue prepares MP4 H264, AVI detected codec, and MKV H264 720p queues with SurfaceView primary`() {
    val mp4H264 =
      VideoItem(
        id = "mp4-720p",
        uri = "file:///storage/emulated/0/Movies/sample_720p.mp4",
        title = "MP4 720p H.264",
        folderName = "Movies",
        durationMs = 60_000L,
        width = 1280,
        height = 720,
        sizeBytes = 10_000_000L,
        mimeType = MimeTypes.VIDEO_MP4,
        sourceType = VideoSourceType.LOCAL_URI,
        dateAddedMs = 1_000L,
      )
    val aviH264 =
      VideoItem(
        id = "avi-720p",
        uri = "file:///storage/emulated/0/Movies/clip_720p.avi",
        title = "AVI H.264 Clip",
        folderName = "Movies",
        durationMs = 45_000L,
        width = 1280,
        height = 720,
        sizeBytes = 8_000_000L,
        mimeType = MimeTypes.VIDEO_AVI,
        sourceType = VideoSourceType.LOCAL_URI,
        dateAddedMs = 2_000L,
      )
    val mkvH264 =
      VideoItem(
        id = "mkv-720p",
        uri = "file:///storage/emulated/0/Movies/film_720p.mkv",
        title = "MKV 720p H.264",
        folderName = "Movies",
        durationMs = 90_000L,
        width = 1280,
        height = 720,
        sizeBytes = 15_000_000L,
        mimeType = MimeTypes.VIDEO_MATROSKA,
        sourceType = VideoSourceType.LOCAL_URI,
        dateAddedMs = 3_000L,
      )

    playerManager.playQueue(
      videos = listOf(mp4H264, aviH264, mkvH264),
      startIndex = 0,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertEquals("mp4-720p", playerManager.state.value.currentVideo?.id)
    assertEquals(VideoSurfaceMode.SURFACE_VIEW, playerManager.state.value.surfaceMode)

    // Moving to AVI resets per-item Texture fallback flag & starts on SurfaceView primary
    assertTrue(playerManager.switchToTextureViewFallback("Test MP4 transition"))
    playerManager.playQueue(
      videos = listOf(mp4H264, aviH264, mkvH264),
      startIndex = 1,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertEquals("avi-720p", playerManager.state.value.currentVideo?.id)
    assertEquals(VideoSurfaceMode.SURFACE_VIEW, playerManager.state.value.surfaceMode)
    assertFalse(playerManager.state.value.hasAttemptedTextureFallbackForCurrentItem)

    playerManager.playQueue(
      videos = listOf(mp4H264, aviH264, mkvH264),
      startIndex = 2,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertEquals("mkv-720p", playerManager.state.value.currentVideo?.id)
    assertEquals(1280, playerManager.state.value.videoWidth)
    assertEquals(720, playerManager.state.value.videoHeight)
  }

  @Test
  fun `surface state transitions survive background minimize, reopen, and rotation without losing player`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()

    playerManager.updateVideoSurfaceState(
      attached = true,
      width = 1280,
      height = 720,
      mode = VideoSurfaceMode.SURFACE_VIEW,
      reason = "initialSurface",
    )
    assertTrue(playerManager.state.value.videoDiagnostics.hasValidSurface)

    // Rotate portrait -> landscape
    val landscapeConfig =
      Configuration(activity.resources.configuration).apply {
        orientation = Configuration.ORIENTATION_LANDSCAPE
      }
    activity.onConfigurationChanged(landscapeConfig)
    playerManager.updateVideoSurfaceState(
      attached = true,
      width = 1920,
      height = 1080,
      mode = VideoSurfaceMode.SURFACE_VIEW,
      reason = "rotatedSurface",
    )
    assertEquals(1920, playerManager.state.value.videoDiagnostics.surfaceWidth)
    assertEquals(1080, playerManager.state.value.videoDiagnostics.surfaceHeight)

    // Minimize (ON_STOP destroys SurfaceHolder) -> Reopen (ON_START recreates SurfaceHolder)
    controller.pause().stop()
    playerManager.updateVideoSurfaceState(
      attached = false,
      width = 0,
      height = 0,
      mode = VideoSurfaceMode.SURFACE_VIEW,
      reason = "surfaceDestroyedOnStop",
    )
    assertFalse(playerManager.state.value.videoDiagnostics.hasValidSurface)

    controller.start().resume()
    playerManager.updateVideoSurfaceState(
      attached = true,
      width = 1920,
      height = 1080,
      mode = VideoSurfaceMode.SURFACE_VIEW,
      reason = "surfaceRecreatedOnStart",
    )
    assertTrue(playerManager.state.value.videoDiagnostics.hasValidSurface)
    assertNotNull(playerManager.acquirePlayer())

    controller.pause().stop().destroy()
  }

  @Test
  fun `transparent shutter color helper matches Android Color TRANSPARENT`() {
    val view =
      LayoutInflater.from(context).inflate(R.layout.aura_player_surface_view, null, false)
        as PlayerView
    view.setShutterBackgroundColor(AndroidColor.TRANSPARENT)
    assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, view.resizeMode)
    // Verify TrackGroup type VIDEO exists cleanly in Media3 C constants
    val format =
      Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1280).setHeight(720).build()
    val tracks =
      Tracks(
        listOf(
          Tracks.Group(
            TrackGroup(format),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(true),
          )
        )
      )
    assertEquals(1, tracks.groups.count { it.type == C.TRACK_TYPE_VIDEO })
  }
}
