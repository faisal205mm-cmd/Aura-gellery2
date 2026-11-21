package com.example

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ApplicationProvider
import com.example.player.AuraMediaCodecSelector
import com.example.player.PlayerModule
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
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
  fun `PlayerModule uses NextRenderersFactory and toggles extension renderer priority with preferSoftwareOnly`() {
    assertEquals(
      DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
      PlayerModule.resolveExtensionRendererMode(preferSoftwareOnly = false),
    )
    assertEquals(
      DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER,
      PlayerModule.resolveExtensionRendererMode(preferSoftwareOnly = true),
    )

    val factory = PlayerModule.createRenderersFactory(context, codecSelector)
    assertTrue(
      "Expected NextRenderersFactory to be wired for bundled SW decoding",
      factory is NextRenderersFactory,
    )

    val renderers =
      factory.createRenderers(
        Handler(Looper.getMainLooper()),
        object : VideoRendererEventListener {},
        object : AudioRendererEventListener {},
        TextOutput { _ -> },
        MetadataOutput { _ -> },
      )

    assertTrue(
      "Expected FfmpegVideoRenderer in created ExoPlayer renderers",
      renderers.any { it is FfmpegVideoRenderer },
    )
    assertTrue(
      "Expected FfmpegAudioRenderer in created ExoPlayer renderers",
      renderers.any { it is FfmpegAudioRenderer },
    )

    // When preferSoftwareOnly = true, FfmpegVideoRenderer must precede MediaCodec video renderer
    codecSelector.preferSoftwareOnly = true
    val swFirstFactory = PlayerModule.createRenderersFactory(context, codecSelector)
    val swFirstRenderers =
      swFirstFactory.createRenderers(
        Handler(Looper.getMainLooper()),
        object : VideoRendererEventListener {},
        object : AudioRendererEventListener {},
        TextOutput { _ -> },
        MetadataOutput { _ -> },
      )
    val firstVideoIdx = swFirstRenderers.indexOfFirst { it.trackType == C.TRACK_TYPE_VIDEO }
    assertTrue(
      "Expected FfmpegVideoRenderer as primary video renderer in software-preferred mode",
      swFirstRenderers.getOrNull(firstVideoIdx) is FfmpegVideoRenderer,
    )
  }

  @Test
  fun `AuraMediaCodecSelector classifies bundled FFmpeg decoder names as software and builds ExoPlayer cleanly`() {
    assertTrue(AuraMediaCodecSelector.isFfmpegDecoderName("ffmpeg7.1.1-h264"))
    assertTrue(AuraMediaCodecSelector.isFfmpegDecoderName("ffmpeg-hevc"))
    assertFalse(AuraMediaCodecSelector.isFfmpegDecoderName("c2.qti.avc.decoder"))

    assertFalse(AuraMediaCodecSelector.isHardwareDecoderName("ffmpeg7.1.1-h264"))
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
}
