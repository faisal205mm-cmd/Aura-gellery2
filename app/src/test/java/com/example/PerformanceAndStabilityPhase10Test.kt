package com.example

import android.content.ComponentCallbacks2
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.ExternalSubtitleAttachment
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.media.NoOpPlaybackSessionBridge
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.CodecDecoderCapability
import com.example.player.DeviceMemoryProfile
import com.example.player.MediaCodecCapabilityInspector
import com.example.player.PlaybackErrorClassifier
import com.example.player.PlayerModule
import com.example.player.ResolutionSupportReport
import com.example.player.ResolutionSupportStatus
import com.example.player.TimedTextCue
import com.example.utils.ErrorHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(UnstableApi::class)
class PerformanceAndStabilityPhase10Test {

  private lateinit var context: Context
  private lateinit var codecSelector: AuraMediaCodecSelector
  private var playerManager: AuraPlayerManager? = null

  // Realistic Samsung Galaxy Tab A 8.0 (SM-T295) profile: 2 GB RAM, 192 MB class, low-RAM tier
  private val galaxyTabT295Memory =
    DeviceMemoryProfile.fromSpecs(
      totalRamMb = 2_048L,
      memoryClassMb = 192,
      isLowRamDevice = true,
    )

  // Realistic Snapdragon 429 SDM429 codecs: hardware decode up to 1080p only, software fallback for <=1080p
  private val galaxyTabT295Codecs =
    listOf(
      CodecDecoderCapability(
        name = "OMX.qcom.video.decoder.avc",
        mimeType = "video/avc",
        isHardwareAccelerated = true,
        isSoftwareOnly = false,
        maxWidth = 1920,
        maxHeight = 1088,
      ),
      CodecDecoderCapability(
        name = "OMX.qcom.video.decoder.hevc",
        mimeType = "video/hevc",
        isHardwareAccelerated = true,
        isSoftwareOnly = false,
        maxWidth = 1920,
        maxHeight = 1088,
      ),
      CodecDecoderCapability(
        name = "c2.android.avc.decoder",
        mimeType = "video/avc",
        isHardwareAccelerated = false,
        isSoftwareOnly = true,
        maxWidth = 1920,
        maxHeight = 1080,
      ),
    )

  private val galaxyTabT295Report: ResolutionSupportReport =
    MediaCodecCapabilityInspector.evaluateResolutionSupport(
      codecs = galaxyTabT295Codecs,
      memoryProfile = galaxyTabT295Memory,
    )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    codecSelector = AuraMediaCodecSelector()
  }

  @After
  fun tearDown() {
    playerManager?.releasePlayer()
  }

  @Test
  fun `Galaxy Tab T295 profile applies lean buffer, fast startup, and conservative Coil allocations`() {
    assertTrue(galaxyTabT295Memory.isLowRamTier)
    assertEquals(12 * 1024 * 1024, galaxyTabT295Memory.playerTargetBufferBytes)
    assertEquals(750, galaxyTabT295Memory.playerBufferForPlaybackMs)
    assertEquals(2_000, galaxyTabT295Memory.playerBufferForPlaybackAfterRebufferMs)
    assertEquals(0.12, galaxyTabT295Memory.thumbnailCachePercent, 0.001)
    assertEquals(2, galaxyTabT295Memory.thumbnailMaxParallelism)
    assertEquals(320, galaxyTabT295Memory.thumbnailMaxWidthPx)
    assertEquals(180, galaxyTabT295Memory.thumbnailMaxHeightPx)
    assertTrue(galaxyTabT295Memory.preferRgb565Thumbnails)
  }

  @Test
  fun `Resolution matrix supports 480p, 720p, 1080p on Tab T295 and never promises 4K`() {
    assertTrue(galaxyTabT295Report.supports480p)
    assertEquals(ResolutionSupportStatus.SUPPORTED_HARDWARE, galaxyTabT295Report.tier480p.status)

    assertTrue(galaxyTabT295Report.supports720p)
    assertEquals(ResolutionSupportStatus.SUPPORTED_HARDWARE, galaxyTabT295Report.tier720p.status)

    assertTrue(galaxyTabT295Report.supports1080p)
    assertEquals(ResolutionSupportStatus.SUPPORTED_HARDWARE, galaxyTabT295Report.tier1080p.status)

    assertFalse(galaxyTabT295Report.supports4k)
    assertEquals(ResolutionSupportStatus.UNSUPPORTED, galaxyTabT295Report.tier4k.status)
    assertEquals(1920, galaxyTabT295Report.preferredAdaptiveMaxWidth)
    assertEquals(1080, galaxyTabT295Report.preferredAdaptiveMaxHeight)
    assertTrue(galaxyTabT295Report.compactSummary.contains("4K Unsupported"))
  }

  @Test
  fun `4K is only marked supported when both sufficient RAM and hardware 4K decoder exist`() {
    val flagshipMemory =
      DeviceMemoryProfile.fromSpecs(
        totalRamMb = 6_144L,
        memoryClassMb = 384,
        isLowRamDevice = false,
      )
    val software4kOnlyCodecs =
      listOf(
        CodecDecoderCapability(
          name = "c2.android.hevc.decoder",
          mimeType = "video/hevc",
          isHardwareAccelerated = false,
          isSoftwareOnly = true,
          maxWidth = 3840,
          maxHeight = 2160,
        )
      )
    val swOnlyReport =
      MediaCodecCapabilityInspector.evaluateResolutionSupport(software4kOnlyCodecs, flagshipMemory)
    assertFalse("Software-only 4K must NOT promise 4K playback", swOnlyReport.supports4k)

    val hardware4kCodecs =
      galaxyTabT295Codecs +
        CodecDecoderCapability(
          name = "c2.qti.hevc.decoder",
          mimeType = "video/hevc",
          isHardwareAccelerated = true,
          isSoftwareOnly = false,
          maxWidth = 3840,
          maxHeight = 2160,
        )
    // Low-RAM 2GB device with a 4K decoder still refuses to promise 4K
    val lowRamWith4kDecoder =
      MediaCodecCapabilityInspector.evaluateResolutionSupport(hardware4kCodecs, galaxyTabT295Memory)
    assertFalse(lowRamWith4kDecoder.supports4k)

    // Flagship >=3GB device + hardware 4K decoder unlocks 4K cleanly
    val flagshipReport =
      MediaCodecCapabilityInspector.evaluateResolutionSupport(hardware4kCodecs, flagshipMemory)
    assertTrue(flagshipReport.supports480p)
    assertTrue(flagshipReport.supports720p)
    assertTrue(flagshipReport.supports1080p)
    assertTrue(flagshipReport.supports4k)
    assertEquals(3840, flagshipReport.preferredAdaptiveMaxWidth)
    assertEquals(2160, flagshipReport.preferredAdaptiveMaxHeight)
  }

  @Test
  fun `AuraPlayerManager sets SCALE_TO_FIT scaling and warns honestly when 4K opened on Tab T295`() {
    val factory =
      PlayerModule.provideExoPlayerFactory(
        context = context,
        codecSelector = codecSelector,
        memoryProfile = galaxyTabT295Memory,
        capabilityReport = galaxyTabT295Report,
      )
    val manager =
      AuraPlayerManager(
        exoPlayerFactory = factory,
        codecSelector = codecSelector,
        errorHandler = ErrorHandler(),
        sessionBridge = NoOpPlaybackSessionBridge,
        capabilityReport = galaxyTabT295Report,
      ).also { playerManager = it }

    val queue =
      listOf(
        sampleVideo("v_480", 854, 480),
        sampleVideo("v_720", 1280, 720),
        sampleVideo("v_1080", 1920, 1080),
        sampleVideo("v_4k", 3840, 2160),
      )

    manager.playQueue(queue, startIndex = 0, false, 1.0f, AspectResizeMode.FIT)
    assertEquals(C.VIDEO_SCALING_MODE_SCALE_TO_FIT, manager.currentPlayer?.videoScalingMode)
    assertNull(manager.state.value.capabilityWarning)

    manager.playQueue(queue, startIndex = 1, false, 1.0f, AspectResizeMode.FIT)
    assertNull(manager.state.value.capabilityWarning)

    manager.playQueue(queue, startIndex = 2, false, 1.0f, AspectResizeMode.FIT)
    assertNull(manager.state.value.capabilityWarning)

    manager.playQueue(queue, startIndex = 3, false, 1.0f, AspectResizeMode.FIT)
    val warning = manager.state.value.capabilityWarning
    assertNotNull(warning)
    assertTrue(warning!!.contains("1080p") || warning.contains("4K"))
  }

  @Test
  fun `trimMemory releases inactive subtitle caches and application handles low memory cleanly`() {
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    val manager = AuraPlayerManager(factory, codecSelector, ErrorHandler()).also { playerManager = it }

    val activeSub =
      ExternalSubtitleAttachment(
        videoId = "active_vid",
        subtitleUri = "file:///subs/active.srt",
        displayName = "active.srt",
        mimeType = "application/x-subrip",
      )
    val staleSub =
      ExternalSubtitleAttachment(
        videoId = "stale_vid",
        subtitleUri = "file:///subs/stale.srt",
        displayName = "stale.srt",
        mimeType = "application/x-subrip",
      )

    manager.cacheParsedExternalSubtitles(
      videoId = "stale_vid",
      attachments = listOf(staleSub),
      parsedByUri = mapOf(staleSub.subtitleUri to listOf(TimedTextCue(0L, 1_000L, "Stale"))),
    )
    manager.playQueue(
      videos = listOf(sampleVideo("active_vid", 1280, 720)),
      startIndex = 0,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
      initialExternalSubtitles = mapOf("active_vid" to listOf(activeSub)),
    )
    manager.cacheParsedExternalSubtitles(
      videoId = "active_vid",
      attachments = listOf(activeSub),
      parsedByUri = mapOf(activeSub.subtitleUri to listOf(TimedTextCue(0L, 1_000L, "Active"))),
    )

    manager.trimMemory(aggressive = true)
    assertEquals(1, manager.state.value.externalSubtitles.size)

    val app = context as AuraApplication
    @Suppress("DEPRECATION")
    val trimLevel = ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
    app.onTrimMemory(trimLevel)
    app.onLowMemory()

    manager.releasePlayer()
    assertNull(manager.currentPlayer)
  }

  @Test
  fun `PlaybackErrorClassifier classifies unsupported codec and capability errors without retrying blindly`() {
    val error =
      PlaybackException(
        "Exceeds capabilities",
        null,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
      )
    val diag =
      PlaybackErrorClassifier.classify(
        error = error,
        videoMimeType = "video/av01",
        usingSoftwareFallback = false,
        softwareDecoderAvailable = false,
      )
    assertTrue(diag.isUnsupportedCodec)
    assertFalse(diag.appError.isRetryable)
    assertTrue(diag.appError.message.contains("AV1"))
  }

  private fun sampleVideo(id: String, width: Int, height: Int): VideoItem =
    VideoItem(
      id = id,
      uri = "content://media/external/video/media/$id",
      title = "Sample $id",
      folderName = "Movies",
      durationMs = 60_000L,
      width = width,
      height = height,
      sizeBytes = 10_000_000L,
      mimeType = "video/mp4",
      sourceType = VideoSourceType.MEDIASTORE,
      dateAddedMs = 1_000L,
    )
}
