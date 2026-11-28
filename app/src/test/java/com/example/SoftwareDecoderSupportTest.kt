package com.example

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.DecoderMode
import com.example.player.PlaybackErrorClassifier
import com.example.player.PlayerModule
import com.example.utils.ErrorHandler
import androidx.media3.common.PlaybackException
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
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
class SoftwareDecoderSupportTest {

  private lateinit var context: Context
  private lateinit var codecSelector: AuraMediaCodecSelector

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    codecSelector = AuraMediaCodecSelector()
  }

  @Test
  fun `Software decoder is enabled by default and places NextLib FFmpeg renderers first`() {
    assertTrue(
      "Expected PlaybackSettings().preferSoftwareDecoder to default to true",
      PlaybackSettings().preferSoftwareDecoder,
    )
    assertTrue(
      "Expected AuraMediaCodecSelector().preferSoftwareOnly to default to true",
      codecSelector.preferSoftwareOnly,
    )

    assertEquals(
      DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
      PlayerModule.resolveExtensionRendererMode(preferSoftwareOnly = false),
    )
    assertEquals(
      DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER,
      PlayerModule.resolveExtensionRendererMode(preferSoftwareOnly = true),
    )

    // Default factory uses EXTENSION_RENDERER_MODE_PREFER -> FfmpegVideoRenderer & FfmpegAudioRenderer primary
    val defaultFactory = PlayerModule.createRenderersFactory(context, codecSelector)
    assertTrue(
      "Expected NextRenderersFactory to be wired for bundled SW decoding",
      defaultFactory is NextRenderersFactory,
    )

    val defaultRenderers =
      defaultFactory.createRenderers(
        Handler(Looper.getMainLooper()),
        object : VideoRendererEventListener {},
        object : AudioRendererEventListener {},
        TextOutput { _ -> },
        MetadataOutput { _ -> },
      )

    assertTrue(
      "Expected FfmpegVideoRenderer in created ExoPlayer renderers",
      defaultRenderers.any { it.name == "FfmpegVideoRenderer" },
    )
    assertTrue(
      "Expected FfmpegAudioRenderer in created ExoPlayer renderers",
      defaultRenderers.any { it is FfmpegAudioRenderer },
    )
    val defaultFirstVideoIdx = defaultRenderers.indexOfFirst { it.trackType == C.TRACK_TYPE_VIDEO }
    assertEquals(
      "FfmpegVideoRenderer",
      defaultRenderers.getOrNull(defaultFirstVideoIdx)?.name,
    )

    // Switching preferSoftwareOnly = false moves MediaCodec video renderer ahead of FfmpegVideoRenderer
    codecSelector.preferSoftwareOnly = false
    val hwFirstFactory = PlayerModule.createRenderersFactory(context, codecSelector)
    val hwFirstRenderers =
      hwFirstFactory.createRenderers(
        Handler(Looper.getMainLooper()),
        object : VideoRendererEventListener {},
        object : AudioRendererEventListener {},
        TextOutput { _ -> },
        MetadataOutput { _ -> },
      )
    val hwFirstVideoIdx = hwFirstRenderers.indexOfFirst { it.trackType == C.TRACK_TYPE_VIDEO }
    assertFalse(
      "Expected MediaCodecVideoRenderer first when preferSoftwareOnly = false",
      hwFirstRenderers.getOrNull(hwFirstVideoIdx)?.name == "FfmpegVideoRenderer",
    )
  }

  @Test
  fun `NextLib 1_11_1 bundles FFmpeg plus libdav1d codec mapping and builds ExoPlayer cleanly`() {
    val getCodecName =
      FfmpegLibrary::class.java.getDeclaredMethod("getCodecName", String::class.java).apply {
        isAccessible = true
      }
    assertEquals("h264", getCodecName.invoke(null, MimeTypes.VIDEO_H264))
    assertEquals("hevc", getCodecName.invoke(null, MimeTypes.VIDEO_H265))
    assertEquals("vp9", getCodecName.invoke(null, MimeTypes.VIDEO_VP9))
    assertEquals("libdav1d", getCodecName.invoke(null, MimeTypes.VIDEO_AV1))
    assertEquals("aac", getCodecName.invoke(null, MimeTypes.AUDIO_AAC))

    assertTrue(AuraMediaCodecSelector.isFfmpegDecoderName("ffmpeg9.0.1-h264"))
    assertTrue(AuraMediaCodecSelector.isFfmpegDecoderName("ffmpeg9.0.1-libdav1d"))
    assertFalse(AuraMediaCodecSelector.isFfmpegDecoderName("c2.qti.avc.decoder"))

    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("ffmpeg9.0.1-h264"))
    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("c2.android.hevc.decoder"))
    assertTrue(AuraMediaCodecSelector.isHardwareDecoderName("c2.qti.avc.decoder"))

    assertTrue(AuraMediaCodecSelector.bundledSoftwareDecoderSummary().contains("FFmpeg"))

    val exoPlayerFactory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    val player: ExoPlayer = exoPlayerFactory.create()
    try {
      assertTrue(player.rendererCount > 0)
    } finally {
      player.release()
    }
  }

  @Test
  fun `Strict software decoder mode excludes hardware codecs and enables strict mode on network streams`() {
    codecSelector.preferSoftwareOnly = true
    codecSelector.strictSoftwareOnly = true

    listOf(
      MimeTypes.VIDEO_H264,
      MimeTypes.VIDEO_H265,
      MimeTypes.VIDEO_VP9,
      MimeTypes.VIDEO_MP4V,
      MimeTypes.VIDEO_AV1,
    ).forEach { mime ->
      val infos = codecSelector.getDecoderInfos(mime, requiresSecureDecoder = false, requiresTunnelingDecoder = false)
      assertTrue(
        "Expected zero hardware codecs for $mime in strict SW mode",
        infos.none { !AuraMediaCodecSelector.isSoftwareCodec(it) },
      )
    }

    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    val manager = AuraPlayerManager(factory, codecSelector, ErrorHandler())
    try {
      val streamItem =
        VideoItem(
          id = "strict_sw_stream",
          uri = "https://cdn.example.com/sample.mp4",
          title = "Sample Stream",
          folderName = "cdn.example.com",
          durationMs = 0L,
          width = 0,
          height = 0,
          sizeBytes = 0L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 100L,
        )
      manager.playQueue(
        videos = listOf(streamItem),
        startIndex = 0,
        resumeSavedPosition = false,
        initialSpeed = 1.0f,
        aspectMode = AspectResizeMode.FIT,
        preferSoftwareDecoder = true,
        strictSoftwareDecoder = true,
      )
      assertTrue(manager.isPreferringSoftwareDecoder())
      assertTrue(manager.isStrictSoftwareDecoder())
      assertEquals(DecoderMode.SOFTWARE_FALLBACK, manager.state.value.decoderMode)
      assertFalse(manager.state.value.isHardwareDecoder)

      val strictErr =
        PlaybackException(
          "SW init failed",
          null,
          PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )
      val diag =
        PlaybackErrorClassifier.classify(
          error = strictErr,
          videoMimeType = MimeTypes.VIDEO_H265,
          usingSoftwareFallback = true,
          softwareDecoderAvailable = true,
          strictSoftwareMode = true,
        )
      assertEquals("Software Decoder Error", diag.title)
      assertFalse(diag.canRetryWithSoftwareDecoder)
      assertTrue(diag.isUnsupportedCodec)
    } finally {
      manager.releasePlayer()
    }
  }
}
