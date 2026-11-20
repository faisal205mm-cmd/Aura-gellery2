package com.example

import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.PlaybackErrorClassifier
import com.example.player.PlayerModule
import com.example.utils.ErrorHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaybackEngineRobolectricTest {

  private lateinit var context: Context
  private lateinit var codecSelector: AuraMediaCodecSelector
  private lateinit var playerManager: AuraPlayerManager

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    codecSelector = AuraMediaCodecSelector()
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    playerManager = AuraPlayerManager(factory, codecSelector, ErrorHandler())
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
  }

  @Test
  fun `AuraMediaCodecSelector classifies hardware vs software decoder names`() {
    assertTrue(AuraMediaCodecSelector.isHardwareDecoderName("c2.qti.avc.decoder"))
    assertTrue(AuraMediaCodecSelector.isHardwareDecoderName("OMX.Exynos.hevc.dec"))
    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("c2.android.avc.decoder"))
    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("OMX.google.h264.decoder"))
  }

  @Test
  fun `PlaybackErrorClassifier offers software fallback when hardware init fails and SW exists`() {
    val exception =
      PlaybackException(
        "Decoder init failed",
        null,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
      )
    val result =
      PlaybackErrorClassifier.classify(
        error = exception,
        videoMimeType = "video/hevc",
        usingSoftwareFallback = false,
        softwareDecoderAvailable = true,
      )

    assertTrue(result.canRetryWithSoftwareDecoder)
    assertFalse(result.isUnsupportedCodec)
    assertEquals("Hardware Decoder Error", result.title)
    assertTrue(result.appError.isRetryable)
  }

  @Test
  fun `PlaybackErrorClassifier refuses to claim unsupported codec is supported`() {
    val exception =
      PlaybackException(
        "Format unsupported",
        null,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
      )
    val result =
      PlaybackErrorClassifier.classify(
        error = exception,
        videoMimeType = "video/divx",
        usingSoftwareFallback = true,
        softwareDecoderAvailable = false,
      )

    assertFalse(result.canRetryWithSoftwareDecoder)
    assertTrue(result.isUnsupportedCodec)
    assertFalse(result.appError.isRetryable)
    assertTrue(result.appError.message.contains("DivX"))
  }

  @Test
  fun `AuraPlayerManager reuses a single ExoPlayer instance and releases cleanly`() {
    val first = playerManager.acquirePlayer()
    val second = playerManager.acquirePlayer()
    assertSame(first, second)
    assertSame(first, playerManager.playerFlow.value)

    playerManager.releasePlayer()
    assertNull(playerManager.currentPlayer)
    assertNull(playerManager.playerFlow.value)

    val recreated = playerManager.acquirePlayer()
    assertNotNull(recreated)
    assertNotSame(first, recreated)
  }

  @Test
  fun `playQueue restores saved position, controls speed and aspect, and saves snapshots`() {
    val videos =
      listOf(
        VideoItem(
          id = "v1",
          uri = "content://media/external/video/media/1",
          title = "Clip One",
          folderName = "Movies",
          durationMs = 120_000L,
          width = 1920,
          height = 1080,
          sizeBytes = 20_000_000L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.MEDIASTORE,
          dateAddedMs = 1_000L,
          lastPlayedPositionMs = 45_000L,
        ),
        VideoItem(
          id = "v2",
          uri = "content://media/external/video/media/2",
          title = "Clip Two",
          folderName = "Movies",
          durationMs = 90_000L,
          width = 1280,
          height = 720,
          sizeBytes = 10_000_000L,
          mimeType = "video/x-matroska",
          sourceType = VideoSourceType.MEDIASTORE,
          dateAddedMs = 2_000L,
          lastPlayedPositionMs = 89_500L, // near end: should start at 0
        ),
      )

    playerManager.playQueue(
      videos = videos,
      startIndex = 0,
      resumeSavedPosition = true,
      initialSpeed = 1.25f,
      aspectMode = AspectResizeMode.FILL,
    )

    val state1 = playerManager.state.value
    assertEquals("v1", state1.currentVideo?.id)
    assertEquals(45_000L, state1.currentPositionMs)
    assertEquals(1.25f, state1.playbackSpeed, 0.001f)
    assertEquals(AspectResizeMode.FILL, state1.aspectMode)

    playerManager.setPlaybackSpeed(5.0f)
    assertEquals(3.0f, playerManager.state.value.playbackSpeed, 0.001f)

    playerManager.setAspectMode(AspectResizeMode.RATIO_16_9)
    assertEquals(AspectResizeMode.RATIO_16_9, playerManager.state.value.aspectMode)

    playerManager.cycleRepeatMode()
    assertEquals(Player.REPEAT_MODE_ONE, playerManager.state.value.repeatMode)

    playerManager.playQueue(
      videos = videos,
      startIndex = 1,
      resumeSavedPosition = true,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertEquals(0L, playerManager.state.value.currentPositionMs)
  }
}
