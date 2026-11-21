package com.example

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.media.NoOpPlaybackSessionBridge
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.Av1CodecStatus
import com.example.player.Av1DecoderTier
import com.example.player.AviCodecSupportCategory
import com.example.player.AviContainerInspector
import com.example.player.CodecDecoderCapability
import com.example.player.DeviceMemoryProfile
import com.example.player.ExoPlayerFactory
import com.example.player.MediaCodecCapabilityInspector
import com.example.player.PlaybackErrorClassifier
import com.example.player.PlayerModule
import com.example.player.ResolutionSupportStatus
import com.example.player.ResolutionTestOutcome
import com.example.player.ResolutionTier
import com.example.player.ResolutionSupportReport
import com.example.player.TrackInspector
import com.example.utils.ErrorHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(UnstableApi::class)
class Av1CodecSupportTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  @Test
  fun `evaluateAv1Support prioritizes hardware AV1, then dav1d SW, then platform SW, else unsupported`() {
    val hwCodec =
      CodecDecoderCapability(
        name = "c2.qti.av1.decoder",
        mimeType = MimeTypes.VIDEO_AV1,
        isHardwareAccelerated = true,
        isSoftwareOnly = false,
        maxWidth = 3840,
        maxHeight = 2160,
      )
    val dav1dCodec =
      CodecDecoderCapability(
        name = "c2.android.av1-dav1d.decoder",
        mimeType = MimeTypes.VIDEO_AV1,
        isHardwareAccelerated = false,
        isSoftwareOnly = true,
        maxWidth = 1920,
        maxHeight = 1080,
      )
    val gav1Codec =
      CodecDecoderCapability(
        name = "c2.android.av1.decoder",
        mimeType = MimeTypes.VIDEO_AV1,
        isHardwareAccelerated = false,
        isSoftwareOnly = true,
        maxWidth = 1920,
        maxHeight = 1080,
      )

    val hwResult = MediaCodecCapabilityInspector.evaluateAv1Support(listOf(gav1Codec, dav1dCodec, hwCodec))
    assertEquals(Av1DecoderTier.HARDWARE, hwResult.tier)
    assertEquals("c2.qti.av1.decoder", hwResult.decoderName)
    assertTrue(hwResult.isSupported)
    assertTrue(hwResult.isHardware)

    val dav1dResult = MediaCodecCapabilityInspector.evaluateAv1Support(listOf(gav1Codec, dav1dCodec))
    assertEquals(Av1DecoderTier.SOFTWARE_DAV1D, dav1dResult.tier)
    assertEquals("c2.android.av1-dav1d.decoder", dav1dResult.decoderName)
    assertTrue(dav1dResult.isSupported)
    assertFalse(dav1dResult.isHardware)

    val swResult = MediaCodecCapabilityInspector.evaluateAv1Support(listOf(gav1Codec))
    assertEquals(Av1DecoderTier.SOFTWARE_PLATFORM, swResult.tier)
    assertEquals("c2.android.av1.decoder", swResult.decoderName)
    assertTrue(swResult.isSupported)

    val unsupported =
      MediaCodecCapabilityInspector.evaluateAv1Support(
        listOf(
          CodecDecoderCapability(
            name = "OMX.qcom.video.decoder.avc",
            mimeType = MimeTypes.VIDEO_H264,
            isHardwareAccelerated = true,
            isSoftwareOnly = false,
            maxWidth = 1920,
            maxHeight = 1080,
          )
        )
      )
    assertEquals(Av1DecoderTier.UNSUPPORTED, unsupported.tier)
    assertFalse(unsupported.isSupported)
  }

  @Test
  fun `AuraMediaCodecSelector expands AV1 MIME aliases, RFC codec strings, and detects dav1d`() {
    assertEquals(
      listOf("video/av1", MimeTypes.VIDEO_AV1),
      AuraMediaCodecSelector.expandCompatibleMimeTypes("video/av1"),
    )
    assertEquals(
      listOf("video/x-av1", MimeTypes.VIDEO_AV1),
      AuraMediaCodecSelector.expandCompatibleMimeTypes("video/x-av1"),
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_AV1),
      AuraMediaCodecSelector.expandCompatibleMimeTypes(MimeTypes.VIDEO_AV1),
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_AV1),
      AuraMediaCodecSelector.resolveDecoderLookupMimeTypes(MimeTypes.VIDEO_MP4, "av01.0.08M.10"),
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_AV1),
      AuraMediaCodecSelector.resolveDecoderLookupMimeTypes(MimeTypes.VIDEO_AVI, "AV1"),
    )

    assertTrue(AuraMediaCodecSelector.isAv1Codec(MimeTypes.VIDEO_AV1))
    assertTrue(AuraMediaCodecSelector.isAv1Codec("video/av1"))
    assertTrue(AuraMediaCodecSelector.isAv1Codec(MimeTypes.VIDEO_MP4, "av01.0.04M.08"))
    assertFalse(AuraMediaCodecSelector.isAv1Codec(MimeTypes.VIDEO_H264, "avc1.640028"))

    assertTrue(AuraMediaCodecSelector.isDav1dDecoderName("c2.android.av1-dav1d.decoder"))
    assertFalse(AuraMediaCodecSelector.isDav1dDecoderName("c2.android.av1.decoder"))
    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("c2.android.av1-dav1d.decoder"))
    assertTrue(AuraMediaCodecSelector.isHardwareDecoderName("c2.qti.av1.decoder"))
  }

  @Test
  fun `AviContainerInspector and PlaybackErrorClassifier identify AV1 in AVI and RFC streams`() {
    val av01 = AviContainerInspector.describeVideoFourCc("AV01")
    assertEquals(MimeTypes.VIDEO_AV1, av01.sampleMimeType)
    assertEquals(AviCodecSupportCategory.ANDROID_STANDARD, av01.category)

    val av1 = AviContainerInspector.describeVideoFourCc("AV1")
    assertEquals(MimeTypes.VIDEO_AV1, av1.sampleMimeType)
    assertEquals(AviCodecSupportCategory.ANDROID_STANDARD, av1.category)

    assertEquals("AV1", PlaybackErrorClassifier.formatCodecLabel("video/av01"))
    assertEquals("AV1", PlaybackErrorClassifier.formatCodecLabel("video/av1"))
    assertEquals("AV1", PlaybackErrorClassifier.formatCodecLabel("video/x-av1"))
    assertTrue(PlaybackErrorClassifier.formatCodecLabel(MimeTypes.VIDEO_MP4, "av01.0.08M.10").contains("AV1"))

    val trackFormat =
      Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_AV1)
        .setCodecs("av01.0.04M.08")
        .setWidth(1920)
        .setHeight(1080)
        .setAverageBitrate(2_500_000)
        .build()
    val qualities =
      TrackInspector.extractVideoQualities(
        Tracks(
          listOf(
            Tracks.Group(
              TrackGroup(trackFormat),
              true,
              intArrayOf(androidx.media3.common.C.FORMAT_HANDLED),
              booleanArrayOf(true),
            )
          )
        )
      )
    assertEquals(1, qualities.size)
    assertEquals("AV1", qualities.first().codecLabel)
  }

  @Test
  fun `PlayerModule and AuraPlayerManager prioritize AV1 in TrackSelector when enabled and supported`() {
    assertTrue(PlaybackSettings().preferAv1Codec)

    assertEquals(
      listOf(MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_VP9),
      PlayerModule.resolvePreferredVideoMimeTypes(preferAv1 = true, av1Supported = true),
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_VP9),
      PlayerModule.resolvePreferredVideoMimeTypes(preferAv1 = false, av1Supported = true),
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_VP9),
      PlayerModule.resolvePreferredVideoMimeTypes(preferAv1 = true, av1Supported = false),
    )

    val memoryProfile = DeviceMemoryProfile.fromSpecs(4_096L, 256, isLowRamDevice = false)
    val av1Report =
      ResolutionSupportReport(
        memoryProfile = memoryProfile,
        tier480p = ResolutionTestOutcome(ResolutionTier.SD_480P, ResolutionSupportStatus.SUPPORTED_HARDWARE),
        tier720p = ResolutionTestOutcome(ResolutionTier.HD_720P, ResolutionSupportStatus.SUPPORTED_HARDWARE),
        tier1080p = ResolutionTestOutcome(ResolutionTier.FHD_1080P, ResolutionSupportStatus.SUPPORTED_HARDWARE),
        tier4k = ResolutionTestOutcome(ResolutionTier.UHD_4K, ResolutionSupportStatus.SUPPORTED_HARDWARE),
        preferredAdaptiveMaxWidth = 3840,
        preferredAdaptiveMaxHeight = 2160,
        fourKReason = "4K supported",
        av1Support =
          Av1CodecStatus(
            tier = Av1DecoderTier.SOFTWARE_DAV1D,
            decoderName = "c2.android.av1-dav1d.decoder",
            maxWidth = 1920,
            maxHeight = 1080,
            detail = "Platform dav1d AV1",
          ),
      )

    val codecSelector = AuraMediaCodecSelector()
    val factory: ExoPlayerFactory =
      PlayerModule.provideExoPlayerFactory(context, codecSelector, memoryProfile, av1Report)
    val playerManager =
      AuraPlayerManager(
        exoPlayerFactory = factory,
        codecSelector = codecSelector,
        errorHandler = ErrorHandler(),
        sessionBridge = NoOpPlaybackSessionBridge,
        capabilityReport = av1Report,
      )

    try {
      val video =
        VideoItem(
          id = "av1_1",
          uri = "https://example.com/stream.mpd",
          title = "AV1 Stream",
          folderName = "Streams",
          durationMs = 60_000L,
          width = 1920,
          height = 1080,
          sizeBytes = 0L,
          mimeType = MimeTypes.APPLICATION_MPD,
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 1_000L,
        )

      playerManager.playQueue(
        videos = listOf(video),
        startIndex = 0,
        resumeSavedPosition = false,
        initialSpeed = 1.0f,
        aspectMode = AspectResizeMode.FIT,
        preferAv1Codec = true,
      )

      val player = playerManager.currentPlayer!!
      assertEquals(MimeTypes.VIDEO_AV1, player.trackSelectionParameters.preferredVideoMimeTypes.first())

      val selector = player.trackSelector as DefaultTrackSelector
      assertEquals(
        MimeTypes.VIDEO_AV1,
        selector.parameters.preferredVideoMimeTypes.firstOrNull(),
      )

      playerManager.setPreferAv1Codec(false)
      assertEquals(
        listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_VP9),
        player.trackSelectionParameters.preferredVideoMimeTypes,
      )

      playerManager.setPreferAv1Codec(true)
      assertEquals(
        MimeTypes.VIDEO_AV1,
        player.trackSelectionParameters.preferredVideoMimeTypes.first(),
      )
    } finally {
      playerManager.releasePlayer()
    }
  }
}
