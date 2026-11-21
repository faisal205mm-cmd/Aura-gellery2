package com.example.player

import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.util.EventLogger
import com.example.media.MediaSessionCoordinator
import com.example.media.PlaybackSessionBridge
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

interface ExoPlayerFactory {
  fun create(): ExoPlayer
}

@Module
@InstallIn(SingletonComponent::class)
object PlayerModule {

  private const val STREAM_USER_AGENT = "AuraGallery/1.0 (Android; Media3)"
  private const val CONNECT_TIMEOUT_MS = 12_000
  private const val READ_TIMEOUT_MS = 15_000
  private const val VIDEO_JOINING_TIME_MS = 2_500L
  private const val EVENT_LOGGER_TAG = "AuraExoPlayer"

  fun shouldForceDisableAsyncMediaCodecQueueing(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt < Build.VERSION_CODES.S

  @OptIn(UnstableApi::class)
  fun resolvePreferredVideoMimeTypes(
    preferAv1: Boolean,
    av1Supported: Boolean,
  ): List<String> =
    if (preferAv1 && av1Supported) {
      listOf(
        MimeTypes.VIDEO_AV1,
        MimeTypes.VIDEO_H265,
        MimeTypes.VIDEO_H264,
        MimeTypes.VIDEO_VP9,
      )
    } else {
      listOf(
        MimeTypes.VIDEO_H265,
        MimeTypes.VIDEO_H264,
        MimeTypes.VIDEO_VP9,
      )
    }

  @Provides
  @Singleton
  fun provideDeviceMemoryProfile(@ApplicationContext context: Context): DeviceMemoryProfile =
    DeviceMemoryProfile.fromContext(context)

  @Provides
  @Singleton
  fun provideResolutionSupportReport(memoryProfile: DeviceMemoryProfile): ResolutionSupportReport =
    MediaCodecCapabilityInspector.inspectDeviceCapabilities(memoryProfile)

  @Provides
  @Singleton
  fun provideAuraMediaCodecSelector(): AuraMediaCodecSelector = AuraMediaCodecSelector()

  @Provides
  @Singleton
  fun providePlaybackSessionBridge(coordinator: MediaSessionCoordinator): PlaybackSessionBridge =
    coordinator

  @OptIn(UnstableApi::class)
  fun provideExoPlayerFactory(
    context: Context,
    codecSelector: AuraMediaCodecSelector,
  ): ExoPlayerFactory {
    val memProfile = provideDeviceMemoryProfile(context)
    val report = provideResolutionSupportReport(memProfile)
    return provideExoPlayerFactory(context, codecSelector, memProfile, report)
  }

  @Provides
  @Singleton
  @OptIn(UnstableApi::class)
  fun provideExoPlayerFactory(
    @ApplicationContext context: Context,
    codecSelector: AuraMediaCodecSelector,
    memoryProfile: DeviceMemoryProfile,
    capabilityReport: ResolutionSupportReport,
  ): ExoPlayerFactory {
    return object : ExoPlayerFactory {
      override fun create(): ExoPlayer {
        val renderersFactory =
          DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(codecSelector)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setAllowedVideoJoiningTimeMs(VIDEO_JOINING_TIME_MS)
            .apply {
              if (shouldForceDisableAsyncMediaCodecQueueing()) {
                // Vendor OMX decoders on Android < 12 (e.g., Galaxy Tab SM-T295) can stall or
                // emit blank frames when asynchronous MediaCodec buffer queueing is forced.
                forceDisableMediaCodecAsynchronousQueueing()
              }
            }

        val httpDataSourceFactory =
          DefaultHttpDataSource.Factory()
            .setUserAgent(STREAM_USER_AGENT)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)

        val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

        val extractorsFactory = AuraExtractorsFactory()

        val mediaSourceFactory =
          DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

        // Memory-tiered LoadControl: fast startup buffer (750ms-1000ms) & strict RAM ceiling
        val loadControl =
          DefaultLoadControl.Builder()
            .setBufferDurationsMs(
              /* minBufferMs = */ memoryProfile.playerMinBufferMs,
              /* maxBufferMs = */ memoryProfile.playerMaxBufferMs,
              /* bufferForPlaybackMs = */ memoryProfile.playerBufferForPlaybackMs,
              /* bufferForPlaybackAfterRebufferMs = */ memoryProfile.playerBufferForPlaybackAfterRebufferMs,
            )
            .setTargetBufferBytes(memoryProfile.playerTargetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(
              /* backBufferDurationMs = */ memoryProfile.playerBackBufferDurationMs,
              /* retainBackBufferFromKeyframe = */ false,
            )
            .build()

        val preferredMimes =
          resolvePreferredVideoMimeTypes(
            preferAv1 = true,
            av1Supported = capabilityReport.av1Support.isSupported,
          )

        // Adaptive streams stay capped to verified device resolution, while non-adaptive local
        // files remain allowed to select their video track even when portrait or oversized.
        val trackSelector =
          DefaultTrackSelector(context).apply {
            setParameters(
              buildUponParameters()
                .setMaxVideoSize(
                  capabilityReport.preferredAdaptiveMaxWidth,
                  capabilityReport.preferredAdaptiveMaxHeight,
                )
                .setPreferredVideoMimeTypes(*preferredMimes.toTypedArray())
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setTunnelingEnabled(false)
            )
          }

        val audioAttributes =
          AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(context, renderersFactory)
          .setMediaSourceFactory(mediaSourceFactory)
          .setLoadControl(loadControl)
          .setTrackSelector(trackSelector)
          .setAudioAttributes(audioAttributes, true)
          .setHandleAudioBecomingNoisy(true)
          .setWakeMode(C.WAKE_MODE_NETWORK)
          .setSeekBackIncrementMs(10_000L)
          .setSeekForwardIncrementMs(10_000L)
          .build()
          .also { exoPlayer ->
            exoPlayer.addAnalyticsListener(EventLogger(trackSelector, EVENT_LOGGER_TAG))
          }
      }
    }
  }
}
