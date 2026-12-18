package com.example.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MergingMediaSource
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.AudioTrackOption
import com.example.domain.model.ExternalSubtitleAttachment
import com.example.domain.model.SubtitleTrackOption
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoQualityOption
import com.example.domain.model.VideoSourceType
import com.example.media.NoOpPlaybackSessionBridge
import com.example.media.PlaybackSessionBridge
import com.example.utils.AppError
import com.example.utils.ErrorHandler
import com.example.utils.Formatters
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DecoderMode(val badgeLabel: String) {
  HARDWARE_PREFERRED("HW"),
  SOFTWARE_FALLBACK("SW Fallback"),
}

enum class VideoSurfaceMode(val label: String) {
  SURFACE_VIEW("SurfaceView"),
  TEXTURE_VIEW("TextureView Fallback"),
}

enum class VideoRenderDiagnosis(val code: String, val summary: String) {
  PENDING("Pending", "Waiting for media tracks and rendering surface"),
  HEALTHY("Healthy", "Video track decoded and rendering frames"),
  A_VIDEO_TRACK_MISSING("A", "Video track is missing from stream or container"),
  B_VIDEO_TRACK_DISABLED("B", "Video track is disabled or unselected"),
  C_DECODER_FAILED("C", "Video decoder initialization or decoding failed"),
  D_DECODED_NOT_RENDERED("D", "Frames decoded or audio advancing without rendered video output"),
  E_SURFACE_DETACHED_OR_INVALID("E", "Video rendering surface is detached or invalid"),
}

data class VideoRenderDiagnostics(
  val surfaceMode: VideoSurfaceMode = VideoSurfaceMode.SURFACE_VIEW,
  val surfaceAttached: Boolean = false,
  val surfaceWidth: Int = 0,
  val surfaceHeight: Int = 0,
  val totalVideoTrackCount: Int = 0,
  val supportedVideoTrackCount: Int = 0,
  val selectedVideoTrackCount: Int = 0,
  val decoderInitialized: Boolean = false,
  val decoderInitDurationMs: Long = 0L,
  val lastDecoderException: String? = null,
  val firstFrameRendered: Boolean = false,
  val videoSizeChangeCount: Int = 0,
  val frameProcessingSamples: Long = 0L,
  val droppedFramesCount: Int = 0,
  val tracksEvaluated: Boolean = false,
  val diagnosis: VideoRenderDiagnosis = VideoRenderDiagnosis.PENDING,
) {
  val hasValidSurface: Boolean
    get() = surfaceAttached && surfaceWidth > 0 && surfaceHeight > 0
}

data class ProgressSnapshot(
  val videoId: String,
  val positionMs: Long,
  val durationMs: Long,
)

data class PlayerPlaybackState(
  val currentVideo: VideoItem? = null,
  val queue: List<VideoItem> = emptyList(),
  val currentIndex: Int = 0,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val playbackSpeed: Float = 1.0f,
  val repeatMode: Int = Player.REPEAT_MODE_OFF,
  val aspectMode: AspectResizeMode = AspectResizeMode.FIT,
  val currentPositionMs: Long = 0L,
  val durationMs: Long = 0L,
  val bufferedPositionMs: Long = 0L,
  val bufferedPercentage: Int = 0,
  val isCurrentItemLive: Boolean = false,
  val hasNext: Boolean = false,
  val hasPrevious: Boolean = false,
  val videoWidth: Int = 0,
  val videoHeight: Int = 0,
  val videoCodecMime: String? = null,
  val videoCodecFourCc: String? = null,
  val containerMimeType: String? = null,
  val activeDecoderName: String? = null,
  val isHardwareDecoder: Boolean = true,
  val decoderMode: DecoderMode = DecoderMode.HARDWARE_PREFERRED,
  val unsupportedTrackWarning: String? = null,
  val playerError: AppError.Playback? = null,
  val errorTitle: String? = null,
  val canRetryWithSoftwareDecoder: Boolean = false,
  val audioTracks: List<AudioTrackOption> = emptyList(),
  val subtitleTracks: List<SubtitleTrackOption> = emptyList(),
  val externalSubtitles: List<ExternalSubtitleAttachment> = emptyList(),
  val subtitlesEnabled: Boolean = true,
  val subtitleDelayMs: Long = 0L,
  val hasManualAudioOverride: Boolean = false,
  val videoQualities: List<VideoQualityOption> = emptyList(),
  val hasManualVideoQualityOverride: Boolean = false,
  val activeVideoBitrateKbps: Int = 0,
  val streamProtocolBadge: String? = null,
  val droppedFramesCount: Int = 0,
  val firstFrameLatencyMs: Long = 0L,
  val capabilityWarning: String? = null,
  val surfaceMode: VideoSurfaceMode = VideoSurfaceMode.SURFACE_VIEW,
  val videoDiagnostics: VideoRenderDiagnostics = VideoRenderDiagnostics(),
  val hasAttemptedTextureFallbackForCurrentItem: Boolean = false,
)

@Singleton
@OptIn(UnstableApi::class)
class AuraPlayerManager
@Inject
constructor(
  private val exoPlayerFactory: ExoPlayerFactory,
  private val codecSelector: AuraMediaCodecSelector,
  private val errorHandler: ErrorHandler,
  private val sessionBridge: PlaybackSessionBridge,
  val capabilityReport: ResolutionSupportReport,
) {
  constructor(
    exoPlayerFactory: ExoPlayerFactory,
    codecSelector: AuraMediaCodecSelector,
    errorHandler: ErrorHandler,
    sessionBridge: PlaybackSessionBridge = NoOpPlaybackSessionBridge,
  ) : this(
    exoPlayerFactory = exoPlayerFactory,
    codecSelector = codecSelector,
    errorHandler = errorHandler,
    sessionBridge = sessionBridge,
    capabilityReport =
      MediaCodecCapabilityInspector.evaluateResolutionSupport(
        codecs = emptyList(),
        memoryProfile = DeviceMemoryProfile.fromSpecs(2_048L, 192, isLowRamDevice = true),
      ),
  )

  constructor(
    exoPlayerFactory: ExoPlayerFactory,
    codecSelector: AuraMediaCodecSelector,
    errorHandler: ErrorHandler,
  ) : this(exoPlayerFactory, codecSelector, errorHandler, NoOpPlaybackSessionBridge)

  private var _exoPlayer: ExoPlayer? = null
  val currentPlayer: ExoPlayer?
    get() = _exoPlayer

  private val _playerFlow = MutableStateFlow<ExoPlayer?>(null)
  val playerFlow: StateFlow<ExoPlayer?> = _playerFlow.asStateFlow()

  private val _state = MutableStateFlow(PlayerPlaybackState())
  val state: StateFlow<PlayerPlaybackState> = _state.asStateFlow()

  private val _subtitleCues = MutableStateFlow<List<Cue>>(emptyList())
  val subtitleCues: StateFlow<List<Cue>> = _subtitleCues.asStateFlow()

  private val _progressSnapshots = MutableSharedFlow<ProgressSnapshot>(extraBufferCapacity = 16)
  val progressSnapshots: SharedFlow<ProgressSnapshot> = _progressSnapshots.asSharedFlow()

  @Volatile var isUiActive: Boolean = false
    private set

  private var attemptedAutoSoftwareFallbackForMediaId: String? = null
  private var attemptedStrictSwFallbackForMediaId: String? = null
  private var lastTrackedVideoId: String? = null
  private var lastTrackedPositionMs: Long = 0L
  private var lastTrackedDurationMs: Long = 0L
  private var playRequestStartedElapsedMs: Long = 0L

  private val externalSubtitlesByVideo = mutableMapOf<String, List<ExternalSubtitleAttachment>>()
  private val streamUriOverrides = mutableMapOf<String, String>()
  private val streamMimeOverrides = mutableMapOf<String, String>()
  private val streamAudioUriOverrides = mutableMapOf<String, String>()
  private val streamAudioMimeOverrides = mutableMapOf<String, String>()
  private val streamFallbackQueues = mutableMapOf<String, ArrayDeque<ResolvedNetworkStream>>()
  private val activeResolvedStreams = mutableMapOf<String, ResolvedNetworkStream>()
  private val failedStreamUrlsByVideo = mutableMapOf<String, MutableSet<String>>()
  private val failedSourceTagsByVideo = mutableMapOf<String, MutableSet<String>>()
  private val attemptedStreamMimeFallbacks = mutableMapOf<String, MutableSet<String>>()
  private val parsedCuesBySubtitleUri = LinkedHashMap<String, List<TimedTextCue>>(8, 0.75f, true)
  private val delayedCueQueue = DelayedCueQueue()
  private var pendingSelectExternalSubtitleUri: String? = null

  fun activeDownloadCandidateStream(videoId: String): ResolvedNetworkStream? {
    val active = activeResolvedStreams[videoId]
    val activeUrl = streamUriOverrides[videoId] ?: active?.resolvedUrl ?: return null
    val activeHeaders =
      AuraStreamHeaderRegistry.headersForUri(activeUrl).ifEmpty {
        active?.requestHeaders.orEmpty()
      }
    val remainingFallbacks =
      streamFallbackQueues[videoId]?.toList().orEmpty().ifEmpty {
        active?.fallbackStreams.orEmpty().filter { it.resolvedUrl != activeUrl }
      }
    return ResolvedNetworkStream(
      originalUrl = active?.originalUrl ?: activeUrl,
      resolvedUrl = activeUrl,
      media3MimeType = streamMimeOverrides[videoId] ?: active?.media3MimeType,
      containerMimeType = _state.value.containerMimeType ?: active?.containerMimeType,
      companionAudioUrl = streamAudioUriOverrides[videoId] ?: active?.companionAudioUrl,
      companionAudioMimeType = streamAudioMimeOverrides[videoId] ?: active?.companionAudioMimeType,
      requestHeaders = activeHeaders,
      resolvedTitle = _state.value.currentVideo?.title ?: active?.resolvedTitle,
      resolvedAuthor = active?.resolvedAuthor,
      resolvedDurationMs = _state.value.durationMs.takeIf { it > 0L } ?: (active?.resolvedDurationMs ?: 0L),
      isLive = _state.value.isCurrentItemLive || (active?.isLive == true),
      subtitleTracks = active?.subtitleTracks.orEmpty(),
      fallbackStreams = remainingFallbacks,
      sourceTag = active?.sourceTag,
    )
  }

  fun getFailedStreamUrls(videoId: String): Set<String> =
    failedStreamUrlsByVideo[videoId]?.toSet().orEmpty()

  fun getFailedSourceTags(videoId: String): Set<String> =
    failedSourceTagsByVideo[videoId]?.toSet().orEmpty()

  fun clearFailedStreamUrls(videoId: String) {
    failedStreamUrlsByVideo.remove(videoId)
    failedSourceTagsByVideo.remove(videoId)
  }

  internal fun dispatchPlayerErrorForTest(error: PlaybackException) {
    playerListener.onPlayerError(error)
  }

  private val playerListener =
    object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) {
        updatePlaybackState { it.copy(isPlaying = isPlaying) }
        if (!isPlaying) {
          emitCurrentProgressSnapshot()
        }
      }

      override fun onPlaybackStateChanged(playbackState: Int) {
        val player = _exoPlayer ?: return
        val currentIdx = player.currentMediaItemIndex
        val queue = _state.value.queue
        val activeItem = queue.getOrNull(currentIdx) ?: _state.value.currentVideo
        val resolvedDuration =
          player.duration.takeIf { d -> d > 0L } ?: (activeItem?.durationMs ?: 0L)
        val pos = player.currentPosition.coerceAtLeast(0L)
        if (activeItem != null) {
          lastTrackedVideoId = activeItem.id
          lastTrackedPositionMs = pos
          lastTrackedDurationMs = resolvedDuration
        }
        updatePlaybackState {
          it.copy(
            isBuffering = playbackState == Player.STATE_BUFFERING,
            currentIndex = currentIdx.coerceAtLeast(0),
            currentVideo = activeItem,
            currentPositionMs = pos,
            durationMs = resolvedDuration,
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L),
            bufferedPercentage = player.bufferedPercentage.coerceIn(0, 100),
            isCurrentItemLive = player.isCurrentMediaItemLive,
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
          )
        }
        if (playbackState == Player.STATE_ENDED) {
          emitCurrentProgressSnapshot()
        }
      }

      override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val player = _exoPlayer ?: return
        emitLastTrackedSnapshot()

        val idx = player.currentMediaItemIndex
        val activeItem = _state.value.queue.getOrNull(idx)
        val resolvedDuration =
          player.duration.takeIf { d -> d > 0L } ?: (activeItem?.durationMs ?: 0L)
        val pos = player.currentPosition.coerceAtLeast(0L)
        attemptedAutoSoftwareFallbackForMediaId = null
        lastTrackedVideoId = activeItem?.id
        lastTrackedPositionMs = pos
        lastTrackedDurationMs = resolvedDuration
        delayedCueQueue.clear()
        _subtitleCues.value = emptyList()

        val assessment =
          activeItem?.let {
            MediaCodecCapabilityInspector.assessVideoPlayback(
              width = it.width,
              height = it.height,
              mimeType = it.mimeType,
              report = capabilityReport,
            )
          }
        playRequestStartedElapsedMs = SystemClock.elapsedRealtime()
        val externals = activeItem?.let { externalSubtitlesByVideo[it.id].orEmpty() }.orEmpty()
        updatePlaybackState {
          it.copy(
            currentIndex = idx.coerceAtLeast(0),
            currentVideo = activeItem ?: it.currentVideo,
            currentPositionMs = pos,
            durationMs = resolvedDuration,
            bufferedPositionMs = 0L,
            bufferedPercentage = 0,
            isCurrentItemLive = player.isCurrentMediaItemLive,
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
            videoCodecMime = null,
            videoCodecFourCc = null,
            containerMimeType = activeItem?.mimeType,
            activeDecoderName = null,
            unsupportedTrackWarning = null,
            playerError = null,
            errorTitle = null,
            canRetryWithSoftwareDecoder = false,
            externalSubtitles = externals,
            subtitleDelayMs = 0L,
            videoQualities = emptyList(),
            hasManualVideoQualityOverride = false,
            activeVideoBitrateKbps = 0,
            streamProtocolBadge = resolveProtocolBadge(activeItem),
            droppedFramesCount = 0,
            firstFrameLatencyMs = 0L,
            capabilityWarning = assessment?.warningMessage,
            hasAttemptedTextureFallbackForCurrentItem =
              if (activeItem?.id != null && activeItem.id == it.currentVideo?.id) {
                it.hasAttemptedTextureFallbackForCurrentItem
              } else {
                false
              },
            videoDiagnostics =
              it.videoDiagnostics.copy(
                surfaceMode = it.surfaceMode,
                totalVideoTrackCount = 0,
                supportedVideoTrackCount = 0,
                selectedVideoTrackCount = 0,
                decoderInitialized = false,
                decoderInitDurationMs = 0L,
                lastDecoderException = null,
                firstFrameRendered = false,
                videoSizeChangeCount = 0,
                frameProcessingSamples = 0L,
                droppedFramesCount = 0,
                tracksEvaluated = false,
              ),
          )
        }
      }

      override fun onTracksChanged(tracks: Tracks) {
        val player = _exoPlayer
        val activeId = _state.value.currentVideo?.id
        val externals = activeId?.let { externalSubtitlesByVideo[it].orEmpty() }.orEmpty()

        val pendingUri = pendingSelectExternalSubtitleUri
        if (pendingUri != null && player != null) {
          val matchingSub =
            TrackInspector.extractSubtitleTracks(tracks, externals).firstOrNull {
              it.externalUri == pendingUri && it.groupIndex != null && it.trackIndex != null
            }
          if (matchingSub != null) {
            pendingSelectExternalSubtitleUri = null
            applySubtitleOverride(player, tracks, matchingSub)
          }
        }

        val audioTracks = TrackInspector.extractAudioTracks(tracks)
        val subtitleTracks = TrackInspector.extractSubtitleTracks(tracks, externals)
        val videoQualities = TrackInspector.extractVideoQualities(tracks)

        val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        val totalVideoTrackCount = videoGroups.sumOf { it.length }
        val supportedVideoTrackCount =
          videoGroups.sumOf { g -> (0 until g.length).count { idx -> g.isTrackSupported(idx) } }
        val selectedVideoTrackCount =
          videoGroups.sumOf { g -> (0 until g.length).count { idx -> g.isTrackSelected(idx) } }

        val primaryVideoFormat =
          videoGroups
            .flatMap { group -> (0 until group.length).map { idx -> group.isTrackSelected(idx) to group.getTrackFormat(idx) } }
            .sortedByDescending { it.first }
            .firstOrNull()
            ?.second
        val resolvedVideoMime = primaryVideoFormat?.sampleMimeType
        val resolvedVideoFourCc = primaryVideoFormat?.codecs
        val resolvedContainerMime = primaryVideoFormat?.containerMimeType

        val hasUnsupportedOnlyVideo = videoGroups.isNotEmpty() && videoGroups.none { it.isSupported }
        if (
          hasUnsupportedOnlyVideo &&
            !codecSelector.preferSoftwareOnly &&
            activeId != null &&
            attemptedAutoSoftwareFallbackForMediaId != activeId &&
            codecSelector.hasSoftwareDecoder(resolvedVideoMime, resolvedVideoFourCc)
        ) {
          attemptedAutoSoftwareFallbackForMediaId = activeId
          retryWithSoftwareDecoder()
          return
        }

        val warning =
          PlaybackErrorClassifier.findUnsupportedVideoTrackMessage(
            tracks = tracks,
            fallbackVideoFourCc = resolvedVideoFourCc ?: _state.value.videoCodecFourCc,
            fallbackContainerMime =
              resolvedContainerMime ?: _state.value.containerMimeType ?: _state.value.currentVideo?.mimeType,
          )
        val selectedSub = subtitleTracks.firstOrNull { it.isSelected }
        val activeExternalDelay =
          selectedSub?.externalUri?.let { uri ->
            externals.firstOrNull { it.subtitleUri == uri }?.delayMs
          } ?: _state.value.subtitleDelayMs

        val adjustedDelay =
          if (selectedSub != null && !selectedSub.supportsNegativeDelay && activeExternalDelay < 0L) {
            0L
          } else {
            activeExternalDelay
          }

        updatePlaybackState {
          it.copy(
            videoCodecMime = resolvedVideoMime ?: it.videoCodecMime,
            videoCodecFourCc = resolvedVideoFourCc ?: it.videoCodecFourCc,
            containerMimeType = resolvedContainerMime ?: it.containerMimeType,
            unsupportedTrackWarning = warning,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            externalSubtitles = externals,
            subtitleDelayMs = adjustedDelay,
            videoQualities = videoQualities,
            videoDiagnostics =
              it.videoDiagnostics.copy(
                totalVideoTrackCount = totalVideoTrackCount,
                supportedVideoTrackCount = supportedVideoTrackCount,
                selectedVideoTrackCount = selectedVideoTrackCount,
                tracksEvaluated = true,
              ),
          )
        }
        logDiagnosticSnapshot("tracksChanged")
      }

      override fun onCues(cueGroup: CueGroup) {
        val snapshot = _state.value
        if (!snapshot.subtitlesEnabled) {
          _subtitleCues.value = emptyList()
          return
        }
        val selectedExternalCues = activeParsedExternalCues()
        val delayMs = snapshot.subtitleDelayMs
        if (selectedExternalCues != null && delayMs != 0L) {
          // Handled via SrtVttSynchronizer in updateSyncedCues
          return
        }
        if (delayMs > 0L) {
          val pos = _exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: snapshot.currentPositionMs
          delayedCueQueue.enqueue(cueGroup.cues, pos, delayMs)
          _subtitleCues.value = delayedCueQueue.poll(pos)
        } else {
          _subtitleCues.value = cueGroup.cues
        }
      }

      override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
      ) {
        delayedCueQueue.clear()
        val snapshot = _state.value
        if (!snapshot.subtitlesEnabled) {
          _subtitleCues.value = emptyList()
          return
        }
        val parsed = activeParsedExternalCues()
        if (parsed != null && snapshot.subtitleDelayMs != 0L) {
          _subtitleCues.value =
            SrtVttSynchronizer.lookupCues(
              cues = parsed,
              videoPositionMs = newPosition.positionMs,
              delayMs = snapshot.subtitleDelayMs,
            )
        } else if (snapshot.subtitleDelayMs > 0L) {
          _subtitleCues.value = emptyList()
        }
      }

      override fun onRepeatModeChanged(repeatMode: Int) {
        _state.update { it.copy(repeatMode = repeatMode) }
      }

      override fun onPlayerError(error: PlaybackException) {
        val snapshot = _state.value
        val currentVideo = snapshot.currentVideo
        val currentId = currentVideo?.id
        val itemMime = currentVideo?.mimeType
        val mime =
          snapshot.videoCodecMime
            ?: itemMime?.takeUnless { AviContainerInspector.isContainerMimeType(it) }
        val fourCc = snapshot.videoCodecFourCc
        val containerMime =
          snapshot.containerMimeType
            ?: itemMime?.takeIf { AviContainerInspector.isContainerMimeType(it) }

        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
          val player = _exoPlayer
          if (player != null) {
            _state.update { it.copy(playerError = null, errorTitle = null, isBuffering = true) }
            player.seekToDefaultPosition()
            player.prepare()
            player.playWhenReady = true
            return
          }
        }

        val isStrictSwMode = codecSelector.preferSoftwareOnly && codecSelector.strictSoftwareOnly
        val isDecoderError =
          error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES

        val isStreamRecoverableError =
          error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            (isStrictSwMode && isDecoderError)

        if (
          isStreamRecoverableError &&
            currentVideo != null &&
            currentVideo.sourceType == VideoSourceType.NETWORK_STREAM &&
            currentId != null
        ) {
          val failedSet = failedStreamUrlsByVideo.getOrPut(currentId) { mutableSetOf() }
          streamUriOverrides[currentId]?.takeIf { it.isNotBlank() }?.let { failedSet.add(it) }
          streamAudioUriOverrides[currentId]?.takeIf { it.isNotBlank() }?.let { failedSet.add(it) }
          activeResolvedStreams[currentId]
            ?.sourceTag
            ?.takeIf { it.isNotBlank() }
            ?.let { tag ->
              failedSourceTagsByVideo.getOrPut(currentId) { mutableSetOf() }.add(tag)
            }

          val fallbackQueue = streamFallbackQueues[currentId]
          val nextStream = if (!fallbackQueue.isNullOrEmpty()) fallbackQueue.removeFirst() else null
          if (nextStream != null && nextStream.resolvedUrl.isNotBlank()) {
            val resumePosMs =
              (_exoPlayer?.currentPosition?.takeIf { it > 0L } ?: snapshot.currentPositionMs)
                .coerceAtLeast(0L)
            AuraStreamHeaderRegistry.clear()
            applyResolvedStreamOverride(currentId, nextStream)
            updatePlaybackState {
              it.copy(
                streamProtocolBadge = resolveProtocolBadge(currentVideo),
                containerMimeType = nextStream.containerMimeType ?: it.containerMimeType,
              )
            }
            logDiagnosticSnapshot("streamFallback:${nextStream.containerMimeType ?: "auto"}")
            rebuildAndPrepareCurrentQueue(resumePosMs = resumePosMs)
            return
          }
        }

        val isStreamParsingError =
          error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED

        if (
          isStreamParsingError &&
            currentVideo != null &&
            currentVideo.sourceType == VideoSourceType.NETWORK_STREAM &&
            currentId != null &&
            !YouTubeUrlParser.isYouTubeUrl(currentVideo.uri) &&
            !streamAudioUriOverrides.containsKey(currentId)
        ) {
          val tried = attemptedStreamMimeFallbacks.getOrPut(currentId) { mutableSetOf() }
          val validated =
            NetworkStreamUrlValidator.validate(streamUriOverrides[currentId] ?: currentVideo.uri)
          val currentEffectiveMime =
            streamMimeOverrides[currentId]
              ?: (validated as? StreamUrlValidationResult.Valid)?.protocol?.media3MimeType
          if (currentEffectiveMime != null) tried.add(currentEffectiveMime)
          val nextManifestMime =
            listOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD).firstOrNull { candidate ->
              candidate !in tried && candidate != currentEffectiveMime
            }
          if (nextManifestMime != null) {
            tried.add(nextManifestMime)
            streamMimeOverrides[currentId] = nextManifestMime
            val badge =
              if (nextManifestMime == MimeTypes.APPLICATION_M3U8) "HLS"
              else "DASH"
            updatePlaybackState { it.copy(streamProtocolBadge = badge) }
            rebuildAndPrepareCurrentQueue(resumePosMs = snapshot.currentPositionMs)
            return
          }
        }

        val softwareAvailable = codecSelector.hasSoftwareDecoder(mime, fourCc)
        val isYouTubeStream = currentVideo != null && YouTubeUrlParser.isYouTubeUrl(currentVideo.uri)
        val diagnostics =
          PlaybackErrorClassifier.classify(
            error = error,
            videoMimeType = mime ?: itemMime,
            usingSoftwareFallback = codecSelector.preferSoftwareOnly,
            softwareDecoderAvailable = softwareAvailable,
            videoCodecs = fourCc,
            containerMimeType = containerMime,
            isYouTubeStream = isYouTubeStream,
            strictSoftwareMode = codecSelector.preferSoftwareOnly && codecSelector.strictSoftwareOnly,
          )

        if (
          diagnostics.canRetryWithSoftwareDecoder &&
            !codecSelector.preferSoftwareOnly &&
            currentId != null &&
            attemptedAutoSoftwareFallbackForMediaId != currentId
        ) {
          attemptedAutoSoftwareFallbackForMediaId = currentId
          retryWithSoftwareDecoder()
          return
        }

        if (isDecoderError && codecSelector.preferSoftwareOnly && currentId != null) {
          if (!codecSelector.strictSoftwareOnly && attemptedStrictSwFallbackForMediaId != currentId) {
            attemptedStrictSwFallbackForMediaId = currentId
            retryWithSoftwareDecoder()
            return
          }
          if (
            snapshot.surfaceMode == VideoSurfaceMode.SURFACE_VIEW &&
              !snapshot.hasAttemptedTextureFallbackForCurrentItem
          ) {
            switchToTextureViewFallback("Decoder error on SurfaceView in SW mode")
            rebuildAndPrepareCurrentQueue(resumePosMs = snapshot.currentPositionMs)
            return
          }
        }

        updatePlaybackState {
          it.copy(
            playerError = diagnostics.appError,
            errorTitle = diagnostics.title,
            canRetryWithSoftwareDecoder = diagnostics.canRetryWithSoftwareDecoder,
            isPlaying = false,
            isBuffering = false,
            videoDiagnostics =
              if (isDecoderError) {
                it.videoDiagnostics.copy(
                  lastDecoderException = error.cause?.message ?: error.message ?: error.errorCodeName,
                )
              } else {
                it.videoDiagnostics
              },
          )
        }
        logDiagnosticSnapshot("playerError:${error.errorCodeName}")
        errorHandler.report(
          error = diagnostics.appError,
          onRetry = if (diagnostics.appError.isRetryable) ::retry else null,
        )
      }
    }

  private val analyticsListener =
    object : AnalyticsListener {
      override fun onVideoEnabled(
        eventTime: AnalyticsListener.EventTime,
        decoderCounters: DecoderCounters,
      ) {
        logDiagnosticSnapshot("videoEnabled")
      }

      override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
      ) {
        val isHardware = AuraMediaCodecSelector.isHardwareDecoderName(decoderName)
        val isFfmpeg = AuraMediaCodecSelector.isFfmpegDecoderName(decoderName)
        val resolvedMode =
          if (isHardware) {
            DecoderMode.HARDWARE_PREFERRED
          } else {
            DecoderMode.SOFTWARE_FALLBACK
          }
        updatePlaybackState {
          it.copy(
            activeDecoderName = decoderName,
            isHardwareDecoder = isHardware,
            decoderMode = resolvedMode,
            videoDiagnostics =
              it.videoDiagnostics.copy(
                decoderInitialized = true,
                decoderInitDurationMs = initializationDurationMs.coerceAtLeast(0L),
                lastDecoderException = null,
              ),
          )
        }
        runCatching {
          Log.i(
            DIAG_LOG_TAG,
            "DECODER_INIT name=$decoderName isHardware=$isHardware isFfmpeg=$isFfmpeg strictSw=${codecSelector.strictSoftwareOnly} initMs=$initializationDurationMs",
          )
        }
        logDiagnosticSnapshot("decoderInitialized:$decoderName")
      }

      override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
      ) {
        val nextW = if (format.width > 0) format.width else _state.value.videoWidth
        val nextH = if (format.height > 0) format.height else _state.value.videoHeight
        val nextMime = format.sampleMimeType ?: _state.value.videoCodecMime
        val assessment =
          MediaCodecCapabilityInspector.assessVideoPlayback(
            width = nextW,
            height = nextH,
            mimeType = nextMime,
            report = capabilityReport,
          )
        updatePlaybackState {
          it.copy(
            videoCodecMime = nextMime,
            videoCodecFourCc = format.codecs ?: it.videoCodecFourCc,
            containerMimeType = format.containerMimeType ?: it.containerMimeType,
            videoWidth = nextW,
            videoHeight = nextH,
            activeVideoBitrateKbps =
              if (format.bitrate > 0) format.bitrate / 1000 else it.activeVideoBitrateKbps,
            capabilityWarning = assessment.warningMessage ?: it.capabilityWarning,
          )
        }
        logDiagnosticSnapshot("videoInputFormatChanged:${nextMime ?: "unknown"}:${nextW}x$nextH")
      }

      override fun onVideoSizeChanged(
        eventTime: AnalyticsListener.EventTime,
        videoSize: VideoSize,
      ) {
        if (videoSize.width > 0 && videoSize.height > 0) {
          val assessment =
            MediaCodecCapabilityInspector.assessVideoPlayback(
              width = videoSize.width,
              height = videoSize.height,
              mimeType = _state.value.videoCodecMime,
              report = capabilityReport,
            )
          updatePlaybackState {
            it.copy(
              videoWidth = videoSize.width,
              videoHeight = videoSize.height,
              capabilityWarning = assessment.warningMessage ?: it.capabilityWarning,
              videoDiagnostics =
                it.videoDiagnostics.copy(
                  videoSizeChangeCount = it.videoDiagnostics.videoSizeChangeCount + 1,
                ),
            )
          }
          logDiagnosticSnapshot("videoSizeChanged:${videoSize.width}x${videoSize.height}")
        }
      }

      override fun onSurfaceSizeChanged(
        eventTime: AnalyticsListener.EventTime,
        width: Int,
        height: Int,
      ) {
        updatePlaybackState { current ->
          current.copy(
            videoDiagnostics =
              current.videoDiagnostics.copy(
                surfaceAttached =
                  current.videoDiagnostics.surfaceAttached || (width > 0 && height > 0),
                surfaceWidth = if (width > 0) width else current.videoDiagnostics.surfaceWidth,
                surfaceHeight = if (height > 0) height else current.videoDiagnostics.surfaceHeight,
              )
          )
        }
        logDiagnosticSnapshot("exoSurfaceSizeChanged:${width}x$height")
      }

      override fun onRenderedFirstFrame(
        eventTime: AnalyticsListener.EventTime,
        output: Any,
        renderTimeMs: Long,
      ) {
        val latency =
          if (playRequestStartedElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - playRequestStartedElapsedMs).coerceAtLeast(1L)
          } else {
            _state.value.firstFrameLatencyMs
          }
        playRequestStartedElapsedMs = 0L
        updatePlaybackState {
          it.copy(
            firstFrameLatencyMs = latency,
            videoDiagnostics = it.videoDiagnostics.copy(firstFrameRendered = true),
          )
        }
        logDiagnosticSnapshot("renderedFirstFrame:${latency}ms")
      }

      override fun onVideoFrameProcessingOffset(
        eventTime: AnalyticsListener.EventTime,
        totalProcessingOffsetUs: Long,
        frameCount: Int,
      ) {
        val count = frameCount.coerceAtLeast(1)
        updatePlaybackState { current ->
          current.copy(
            videoDiagnostics =
              current.videoDiagnostics.copy(
                frameProcessingSamples = current.videoDiagnostics.frameProcessingSamples + count,
              )
          )
        }
      }

      override fun onVideoCodecError(
        eventTime: AnalyticsListener.EventTime,
        videoCodecError: Exception,
      ) {
        val errText =
          "${videoCodecError::class.java.simpleName}: ${videoCodecError.message ?: "decoder exception"}"
        updatePlaybackState {
          it.copy(
            videoDiagnostics = it.videoDiagnostics.copy(lastDecoderException = errText),
          )
        }
        logDiagnosticSnapshot("videoCodecError:$errText")
      }

      override fun onDroppedVideoFrames(
        eventTime: AnalyticsListener.EventTime,
        droppedFrames: Int,
        elapsedMs: Long,
      ) {
        if (droppedFrames <= 0) return
        updatePlaybackState { current ->
          val totalDropped = current.droppedFramesCount + droppedFrames
          val heavyDropsWarning =
            if (
              totalDropped >= 45 &&
                current.capabilityWarning == null &&
                maxOf(current.videoWidth, current.videoHeight) >= 1920
            ) {
              "High frame drop count ($totalDropped frames). Consider lowering stream resolution or disabling speed boost."
            } else {
              current.capabilityWarning
            }
          current.copy(
            droppedFramesCount = totalDropped,
            capabilityWarning = heavyDropsWarning,
            videoDiagnostics =
              current.videoDiagnostics.copy(droppedFramesCount = totalDropped),
          )
        }
      }

      override fun onVideoDisabled(
        eventTime: AnalyticsListener.EventTime,
        decoderCounters: DecoderCounters,
      ) {
        logDiagnosticSnapshot("videoDisabled")
      }
    }

  fun setUiActive(active: Boolean) {
    isUiActive = active
  }

  fun acquirePlayer(): ExoPlayer {
    _exoPlayer?.let { return it }
    val created = exoPlayerFactory.create()
    created.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
    created.addListener(playerListener)
    created.addAnalyticsListener(analyticsListener)
    created.repeatMode = _state.value.repeatMode
    _exoPlayer = created
    _playerFlow.value = created
    return created
  }

  fun isPreferringSoftwareDecoder(): Boolean = codecSelector.preferSoftwareOnly

  fun isStrictSoftwareDecoder(): Boolean =
    codecSelector.preferSoftwareOnly && codecSelector.strictSoftwareOnly

  fun playQueue(
    videos: List<VideoItem>,
    startIndex: Int,
    resumeSavedPosition: Boolean,
    initialSpeed: Float,
    aspectMode: AspectResizeMode,
    subtitlesEnabled: Boolean = true,
    preferredAudioLanguage: String? = null,
    initialExternalSubtitles: Map<String, List<ExternalSubtitleAttachment>> = emptyMap(),
    preferSoftwareDecoder: Boolean = true,
    streamOverrides: Map<String, ResolvedNetworkStream> = emptyMap(),
    strictSoftwareDecoder: Boolean = false,
  ) {
    if (videos.isEmpty()) return

    val clampedIndex = startIndex.coerceIn(0, videos.lastIndex)
    val startVideo = videos[clampedIndex]

    initialExternalSubtitles.forEach { (id, list) ->
      externalSubtitlesByVideo[id] = list
    }

    streamUriOverrides.clear()
    streamMimeOverrides.clear()
    streamAudioUriOverrides.clear()
    streamAudioMimeOverrides.clear()
    streamFallbackQueues.clear()
    activeResolvedStreams.clear()
    attemptedStreamMimeFallbacks.clear()
    AuraStreamHeaderRegistry.clear()
    streamOverrides.forEach { (id, resolved) ->
      applyResolvedStreamOverride(id, resolved)
      if (resolved.fallbackStreams.isNotEmpty()) {
        streamFallbackQueues[id] = ArrayDeque(resolved.fallbackStreams)
      }
    }

    val effectiveStrictSw = preferSoftwareDecoder && strictSoftwareDecoder
    val needRecreateForDecoderMode =
      codecSelector.preferSoftwareOnly != preferSoftwareDecoder ||
        codecSelector.strictSoftwareOnly != effectiveStrictSw
    codecSelector.preferSoftwareOnly = preferSoftwareDecoder
    codecSelector.strictSoftwareOnly = effectiveStrictSw
    if (needRecreateForDecoderMode) {
      releasePlayerInternal(preserveState = true)
    }

    val player = acquirePlayer()
    applyInitialTrackPreferences(player, subtitlesEnabled, preferredAudioLanguage)
    val startPosition =
      if (
        resumeSavedPosition &&
          startVideo.lastPlayedPositionMs > 1_500L &&
          (startVideo.durationMs <= 0L ||
            startVideo.lastPlayedPositionMs < startVideo.durationMs - 2_000L)
      ) {
        startVideo.lastPlayedPositionMs
      } else {
        0L
      }

    attemptedAutoSoftwareFallbackForMediaId = null
    attemptedStrictSwFallbackForMediaId = null
    lastTrackedVideoId = startVideo.id
    lastTrackedPositionMs = startPosition
    lastTrackedDurationMs = startVideo.durationMs
    delayedCueQueue.clear()
    _subtitleCues.value = emptyList()

    val startExternals = externalSubtitlesByVideo[startVideo.id].orEmpty()
    val defaultDelay = startExternals.firstOrNull()?.delayMs ?: 0L
    val assessment =
      MediaCodecCapabilityInspector.assessVideoPlayback(
        width = startVideo.width,
        height = startVideo.height,
        mimeType = startVideo.mimeType,
        report = capabilityReport,
      )
    playRequestStartedElapsedMs = SystemClock.elapsedRealtime()

    updatePlaybackState {
      it.copy(
        queue = videos,
        currentIndex = clampedIndex,
        currentVideo = startVideo,
        playbackSpeed = initialSpeed,
        aspectMode = aspectMode,
        currentPositionMs = startPosition,
        durationMs = startVideo.durationMs,
        bufferedPositionMs = 0L,
        bufferedPercentage = 0,
        isCurrentItemLive = streamOverrides[startVideo.id]?.isLive ?: false,
        videoWidth = startVideo.width,
        videoHeight = startVideo.height,
        videoCodecMime = null,
        videoCodecFourCc = null,
        containerMimeType = streamOverrides[startVideo.id]?.containerMimeType ?: startVideo.mimeType,
        activeDecoderName = null,
        isHardwareDecoder = !preferSoftwareDecoder,
        decoderMode =
          if (preferSoftwareDecoder) DecoderMode.SOFTWARE_FALLBACK
          else DecoderMode.HARDWARE_PREFERRED,
        unsupportedTrackWarning = null,
        playerError = null,
        errorTitle = null,
        canRetryWithSoftwareDecoder = false,
        audioTracks = emptyList(),
        subtitleTracks = emptyList(),
        externalSubtitles = startExternals,
        subtitlesEnabled = subtitlesEnabled,
        subtitleDelayMs = defaultDelay,
        hasManualAudioOverride = false,
        videoQualities = emptyList(),
        hasManualVideoQualityOverride = false,
        activeVideoBitrateKbps = 0,
        streamProtocolBadge = resolveProtocolBadge(startVideo),
        droppedFramesCount = 0,
        firstFrameLatencyMs = 0L,
        capabilityWarning = assessment.warningMessage,
        surfaceMode = VideoSurfaceMode.SURFACE_VIEW,
        hasAttemptedTextureFallbackForCurrentItem = false,
        videoDiagnostics =
          VideoRenderDiagnostics(
            surfaceMode = VideoSurfaceMode.SURFACE_VIEW,
            surfaceAttached = it.videoDiagnostics.surfaceAttached,
            surfaceWidth = it.videoDiagnostics.surfaceWidth,
            surfaceHeight = it.videoDiagnostics.surfaceHeight,
          ),
      )
    }

    setQueueOnPlayer(player, videos, clampedIndex, startPosition)
    player.setPlaybackSpeed(initialSpeed)
    player.prepare()
    player.playWhenReady = true
    sessionBridge.ensureSessionActive()
  }

  fun reportStreamResolutionError(
    video: VideoItem,
    queue: List<VideoItem>,
    startIndex: Int,
    title: String,
    message: String,
    isRetryable: Boolean = true,
  ) {
    val safeQueue = queue.ifEmpty { listOf(video) }
    val clampedIndex = startIndex.coerceIn(0, safeQueue.lastIndex)
    val appError =
      AppError.Playback(
        message = message,
        errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        isRetryable = isRetryable,
      )
    updatePlaybackState {
      it.copy(
        queue = safeQueue,
        currentIndex = clampedIndex,
        currentVideo = video,
        durationMs = video.durationMs,
        isPlaying = false,
        isBuffering = false,
        playerError = appError,
        errorTitle = title,
        canRetryWithSoftwareDecoder = false,
        streamProtocolBadge = resolveProtocolBadge(video),
      )
    }
    errorHandler.report(
      error = appError,
      onRetry = if (isRetryable) ::retry else null,
    )
  }

  fun attachExternalSubtitle(
    videoId: String,
    attachment: ExternalSubtitleAttachment,
    parsedCues: List<TimedTextCue>,
    autoSelect: Boolean = true,
  ) {
    if (parsedCues.isNotEmpty()) {
      putBoundedSubtitleCues(attachment.subtitleUri, parsedCues)
    }
    val existing = externalSubtitlesByVideo[videoId].orEmpty()
    val updated =
      buildList {
        add(attachment)
        existing.filterTo(this) { it.subtitleUri != attachment.subtitleUri }
      }
    externalSubtitlesByVideo[videoId] = updated

    val currentVideo = _state.value.currentVideo
    if (currentVideo?.id != videoId) return

    val player = _exoPlayer ?: return
    val currentIdx = player.currentMediaItemIndex.coerceIn(0, _state.value.queue.lastIndex)
    val resumePos = player.currentPosition.coerceAtLeast(0L)
    val wasPlaying = player.playWhenReady

    if (autoSelect) {
      pendingSelectExternalSubtitleUri = attachment.subtitleUri
      player.trackSelectionParameters =
        player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
      _state.update {
        it.copy(
          subtitlesEnabled = true,
          externalSubtitles = updated,
          subtitleDelayMs = attachment.delayMs,
        )
      }
    } else {
      _state.update { it.copy(externalSubtitles = updated) }
    }

    setQueueOnPlayer(player, _state.value.queue, currentIdx, resumePos)
    player.prepare()
    player.playWhenReady = wasPlaying
  }

  fun cacheParsedExternalSubtitles(
    videoId: String,
    attachments: List<ExternalSubtitleAttachment>,
    parsedByUri: Map<String, List<TimedTextCue>>,
  ) {
    parsedByUri.forEach { (uri, cues) -> putBoundedSubtitleCues(uri, cues) }
    externalSubtitlesByVideo[videoId] = attachments
    if (_state.value.currentVideo?.id == videoId) {
      _state.update { state ->
        state.copy(
          externalSubtitles = attachments,
          subtitleTracks =
            _exoPlayer?.currentTracks?.let {
              TrackInspector.extractSubtitleTracks(it, attachments)
            } ?: state.subtitleTracks,
        )
      }
    }
  }

  fun trimMemory(aggressive: Boolean) {
    val activeVideoId = _state.value.currentVideo?.id
    val activeSubUris =
      activeVideoId?.let { externalSubtitlesByVideo[it] }.orEmpty().mapTo(HashSet()) { it.subtitleUri }
    val subIterator = parsedCuesBySubtitleUri.entries.iterator()
    while (subIterator.hasNext()) {
      val entry = subIterator.next()
      if (entry.key !in activeSubUris) {
        subIterator.remove()
      }
    }
    if (aggressive) {
      externalSubtitlesByVideo.keys.retainAll(setOfNotNull(activeVideoId))
      delayedCueQueue.clear()
    }
  }

  private fun putBoundedSubtitleCues(uri: String, cues: List<TimedTextCue>) {
    parsedCuesBySubtitleUri[uri] = cues
    while (parsedCuesBySubtitleUri.size > MAX_CACHED_SUBTITLE_URIS) {
      val eldestKey = parsedCuesBySubtitleUri.keys.firstOrNull() ?: break
      parsedCuesBySubtitleUri.remove(eldestKey)
    }
  }

  fun setPreferredAudioLanguage(languageCode: String?) {
    val player = _exoPlayer ?: return
    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setPreferredAudioLanguage(languageCode)
        .build()
  }

  fun selectAudioTrack(option: AudioTrackOption) {
    val player = _exoPlayer ?: return
    if (!option.isSupported) return
    val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
    if (group.type != C.TRACK_TYPE_AUDIO) return

    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        .build()
    _state.update { it.copy(hasManualAudioOverride = true) }
  }

  fun resetAudioTrackToAuto() {
    val player = _exoPlayer ?: return
    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .build()
    _state.update { it.copy(hasManualAudioOverride = false) }
  }

  fun selectVideoQuality(option: VideoQualityOption) {
    val player = _exoPlayer ?: return
    if (!option.isSupported) return
    val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
    if (group.type != C.TRACK_TYPE_VIDEO) return

    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        .build()
    _state.update { it.copy(hasManualVideoQualityOverride = true) }
  }

  fun resetVideoQualityToAuto() {
    val player = _exoPlayer ?: return
    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        .build()
    _state.update { it.copy(hasManualVideoQualityOverride = false) }
  }

  fun setSubtitlesEnabled(enabled: Boolean) {
    val player = _exoPlayer
    if (player != null) {
      player.trackSelectionParameters =
        player.trackSelectionParameters
          .buildUpon()
          .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
          .build()
    }
    if (!enabled) {
      delayedCueQueue.clear()
      _subtitleCues.value = emptyList()
    }
    _state.update { it.copy(subtitlesEnabled = enabled) }
  }

  fun selectSubtitleTrack(option: SubtitleTrackOption) {
    if (!option.isSupported) return
    val player = _exoPlayer ?: return
    delayedCueQueue.clear()
    _subtitleCues.value = emptyList()

    val gIdx = option.groupIndex
    val tIdx = option.trackIndex
    if (gIdx != null && tIdx != null) {
      applySubtitleOverride(player, player.currentTracks, option)
    } else if (option.externalUri != null) {
      val attachment =
        _state.value.externalSubtitles.firstOrNull { it.subtitleUri == option.externalUri }
      val currentId = _state.value.currentVideo?.id
      if (attachment != null && currentId != null) {
        val cached = parsedCuesBySubtitleUri[attachment.subtitleUri].orEmpty()
        attachExternalSubtitle(currentId, attachment, cached, autoSelect = true)
      }
    }
  }

  private fun applySubtitleOverride(
    player: ExoPlayer,
    tracks: Tracks,
    option: SubtitleTrackOption,
  ) {
    val groupIndex = option.groupIndex ?: return
    val trackIndex = option.trackIndex ?: return
    val group = tracks.groups.getOrNull(groupIndex) ?: return
    if (group.type != C.TRACK_TYPE_TEXT) return

    player.trackSelectionParameters =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
        .build()

    val delay =
      option.externalUri?.let { uri ->
        _state.value.externalSubtitles.firstOrNull { it.subtitleUri == uri }?.delayMs
      } ?: 0L

    _state.update { it.copy(subtitlesEnabled = true, subtitleDelayMs = delay) }
  }

  fun setSubtitleDelayMs(delayMs: Long) {
    val selected = _state.value.subtitleTracks.firstOrNull { it.isSelected }
    val minDelay = if (selected?.supportsNegativeDelay == true) -10_000L else 0L
    val clamped = delayMs.coerceIn(minDelay, 10_000L)
    delayedCueQueue.clear()
    _state.update { it.copy(subtitleDelayMs = clamped) }

    val pos = _exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: _state.value.currentPositionMs
    val parsed = activeParsedExternalCues()
    if (!_state.value.subtitlesEnabled) {
      _subtitleCues.value = emptyList()
    } else if (parsed != null && clamped != 0L) {
      _subtitleCues.value = SrtVttSynchronizer.lookupCues(parsed, pos, clamped)
    } else if (clamped == 0L && _exoPlayer != null) {
      _subtitleCues.value = _exoPlayer?.currentCues?.cues ?: emptyList()
    } else {
      _subtitleCues.value = emptyList()
    }
  }

  fun togglePlayPause() {
    val player = _exoPlayer ?: return
    if (player.isPlaying) {
      player.pause()
    } else {
      if (player.playbackState == Player.STATE_ENDED) {
        player.seekTo(0L)
      }
      player.play()
      sessionBridge.ensureSessionActive()
    }
  }

  fun seekTo(positionMs: Long) {
    val player = _exoPlayer ?: return
    val maxDuration =
      player.duration.takeIf { it > 0L } ?: _state.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
    val target = positionMs.coerceIn(0L, maxDuration)
    delayedCueQueue.clear()
    player.seekTo(target)
    lastTrackedPositionMs = target
    _state.update { it.copy(currentPositionMs = target) }
  }

  fun seekBy(deltaMs: Long) {
    val currentPos = _exoPlayer?.currentPosition ?: _state.value.currentPositionMs
    seekTo(currentPos + deltaMs)
  }

  fun setPlaybackSpeed(speed: Float) {
    val clamped = speed.coerceIn(0.25f, 3.0f)
    _exoPlayer?.setPlaybackSpeed(clamped)
    _state.update { it.copy(playbackSpeed = clamped) }
  }

  fun cycleRepeatMode() {
    val nextMode =
      when (_state.value.repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
        Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
        else -> Player.REPEAT_MODE_OFF
      }
    _exoPlayer?.repeatMode = nextMode
    _state.update { it.copy(repeatMode = nextMode) }
  }

  fun setAspectMode(mode: AspectResizeMode) {
    _state.update { it.copy(aspectMode = mode) }
  }

  fun next() {
    val player = _exoPlayer ?: return
    if (player.hasNextMediaItem()) {
      emitCurrentProgressSnapshot()
      player.seekToNextMediaItem()
      player.playWhenReady = true
    }
  }

  fun previous() {
    val player = _exoPlayer ?: return
    if (player.currentPosition > 3_000L || !player.hasPreviousMediaItem()) {
      seekTo(0L)
    } else {
      emitCurrentProgressSnapshot()
      player.seekToPreviousMediaItem()
      player.playWhenReady = true
    }
  }

  fun retry() {
    val snapshot = _state.value
    val player = _exoPlayer
    if (player != null && player.mediaItemCount > 0) {
      val resumePos =
        (player.currentPosition.takeIf { it > 0L } ?: snapshot.currentPositionMs).coerceAtLeast(0L)
      _state.update {
        it.copy(
          playerError = null,
          errorTitle = null,
          canRetryWithSoftwareDecoder = false,
          unsupportedTrackWarning = null,
          isBuffering = true,
        )
      }
      if (!snapshot.isCurrentItemLive && resumePos > 0L && player.currentPosition <= 0L) {
        player.seekTo(resumePos)
      }
      player.prepare()
      player.playWhenReady = true
    } else if (snapshot.queue.isNotEmpty()) {
      rebuildAndPrepareCurrentQueue(resumePosMs = snapshot.currentPositionMs)
    }
  }

  fun retryWithSoftwareDecoder() {
    val snapshot = _state.value
    val resumePos =
      (_exoPlayer?.currentPosition ?: snapshot.currentPositionMs).coerceAtLeast(0L)
    codecSelector.preferSoftwareOnly = true
    codecSelector.strictSoftwareOnly = true
    releasePlayerInternal(preserveState = true)
    rebuildAndPrepareCurrentQueue(resumePosMs = resumePos)
  }

  fun setPreferSoftwareDecoder(enabled: Boolean) {
    if (codecSelector.preferSoftwareOnly == enabled && !codecSelector.strictSoftwareOnly) return
    val snapshot = _state.value
    val resumePos =
      (_exoPlayer?.currentPosition ?: snapshot.currentPositionMs).coerceAtLeast(0L)
    codecSelector.preferSoftwareOnly = enabled
    codecSelector.strictSoftwareOnly = false
    if (_exoPlayer != null && snapshot.queue.isNotEmpty()) {
      releasePlayerInternal(preserveState = true)
      rebuildAndPrepareCurrentQueue(resumePosMs = resumePos)
    }
  }

  fun pause() {
    _exoPlayer?.pause()
    emitCurrentProgressSnapshot()
  }

  fun updateVideoSurfaceState(
    attached: Boolean,
    width: Int,
    height: Int,
    mode: VideoSurfaceMode = _state.value.surfaceMode,
    reason: String? = null,
  ) {
    updatePlaybackState { current ->
      current.copy(
        surfaceMode = mode,
        videoDiagnostics =
          current.videoDiagnostics.copy(
            surfaceMode = mode,
            surfaceAttached = attached,
            surfaceWidth = width.coerceAtLeast(0),
            surfaceHeight = height.coerceAtLeast(0),
          ),
      )
    }
    logDiagnosticSnapshot(reason ?: "surfaceState:${mode.name}:${attached}:${width}x$height")
  }

  fun setSurfaceMode(mode: VideoSurfaceMode, reason: String = "manual") {
    val previous = _state.value.surfaceMode
    if (previous == mode) return
    updatePlaybackState { current ->
      current.copy(
        surfaceMode = mode,
        videoDiagnostics =
          current.videoDiagnostics.copy(
            surfaceMode = mode,
            firstFrameRendered = false,
          ),
      )
    }
    logDiagnosticSnapshot("surfaceModeSwitch:$previous->$mode ($reason)")
  }

  fun switchToTextureViewFallback(
    reason: String = "Audio/playback active without rendered first video frame on SurfaceView",
  ): Boolean {
    val snapshot = _state.value
    if (
      snapshot.surfaceMode == VideoSurfaceMode.TEXTURE_VIEW ||
        snapshot.hasAttemptedTextureFallbackForCurrentItem
    ) {
      return false
    }
    updatePlaybackState { current ->
      current.copy(
        surfaceMode = VideoSurfaceMode.TEXTURE_VIEW,
        hasAttemptedTextureFallbackForCurrentItem = true,
        videoDiagnostics =
          current.videoDiagnostics.copy(
            surfaceMode = VideoSurfaceMode.TEXTURE_VIEW,
            firstFrameRendered = false,
          ),
      )
    }
    logDiagnosticSnapshot("textureViewFallback:$reason")
    return true
  }

  fun tryAutoSoftwareFallbackOnBlackFrames(): Boolean {
    val s = _state.value
    val activeId = s.currentVideo?.id ?: return false
    if (codecSelector.preferSoftwareOnly || attemptedAutoSoftwareFallbackForMediaId == activeId) {
      return false
    }
    val mime =
      s.videoCodecMime
        ?: s.currentVideo.mimeType.takeUnless { AviContainerInspector.isContainerMimeType(it) }
    val fourCc = s.videoCodecFourCc
    if (!codecSelector.hasSoftwareDecoder(mime, fourCc)) {
      logDiagnosticSnapshot("noSwDecoderForRenderStall")
      return false
    }
    attemptedAutoSoftwareFallbackForMediaId = activeId
    logDiagnosticSnapshot("autoSwFallbackAfterTextureStall")
    retryWithSoftwareDecoder()
    return true
  }

  fun pollPosition() {
    val player = _exoPlayer ?: return
    val pos = player.currentPosition.coerceAtLeast(0L)
    val dur = player.duration.takeIf { it > 0L } ?: _state.value.durationMs
    val bufferedPos = player.bufferedPosition.coerceAtLeast(0L)
    val bufferedPct = player.bufferedPercentage.coerceIn(0, 100)
    val isLive = player.isCurrentMediaItemLive
    _state.value.currentVideo?.let { active ->
      lastTrackedVideoId = active.id
      lastTrackedPositionMs = pos
      lastTrackedDurationMs = dur
    }
    updatePlaybackState {
      it.copy(
        currentPositionMs = pos,
        durationMs = dur,
        bufferedPositionMs = bufferedPos,
        bufferedPercentage = bufferedPct,
        isCurrentItemLive = isLive,
        isPlaying = player.isPlaying,
      )
    }
    syncSubtitlesAtPosition(pos)
  }

  private fun syncSubtitlesAtPosition(posMs: Long) {
    val snapshot = _state.value
    if (!snapshot.subtitlesEnabled) {
      if (_subtitleCues.value.isNotEmpty()) _subtitleCues.value = emptyList()
      return
    }
    val delayMs = snapshot.subtitleDelayMs
    val parsed = activeParsedExternalCues()
    if (parsed != null && delayMs != 0L) {
      _subtitleCues.value = SrtVttSynchronizer.lookupCues(parsed, posMs, delayMs)
    } else if (delayMs > 0L) {
      _subtitleCues.value = delayedCueQueue.poll(posMs)
    }
  }

  private fun activeParsedExternalCues(): List<TimedTextCue>? {
    val selected = _state.value.subtitleTracks.firstOrNull { it.isSelected } ?: return null
    val uri = selected.externalUri ?: return null
    return parsedCuesBySubtitleUri[uri]
  }

  fun getVideoTranscriptSummaryForAi(maxChars: Int = 3_200): String? {
    val activeCues = activeParsedExternalCues()
    val cues =
      if (!activeCues.isNullOrEmpty()) {
        activeCues
      } else {
        val currentId = _state.value.currentVideo?.id ?: return null
        val attachments = externalSubtitlesByVideo[currentId].orEmpty()
        attachments.firstNotNullOfOrNull { att ->
          parsedCuesBySubtitleUri[att.subtitleUri]?.takeIf { it.isNotEmpty() }
        }
      }
    if (cues.isNullOrEmpty()) return null

    val formattedLines =
      cues.mapNotNull { cue ->
        val clean = cue.text.replace('\n', ' ').trim()
        if (clean.isEmpty()) null else "[${Formatters.formatDuration(cue.startMs)}] $clean"
      }
    if (formattedLines.isEmpty()) return null

    val joinedFull = formattedLines.joinToString("\n")
    if (joinedFull.length <= maxChars) return joinedFull

    // Evenly sample cues from start to finish so full narrative stays represented within budget
    val targetSampleCount = (maxChars / 60).coerceIn(12, formattedLines.size)
    val sb = StringBuilder()
    var lastIdx = -1
    for (i in 0 until targetSampleCount) {
      val idx =
        if (targetSampleCount == 1) 0
        else ((i.toLong() * (formattedLines.size - 1)) / (targetSampleCount - 1)).toInt()
      if (idx == lastIdx) continue
      lastIdx = idx
      val line = formattedLines[idx]
      if (sb.length + line.length + 1 > maxChars) break
      if (sb.isNotEmpty()) sb.append('\n')
      sb.append(line)
    }
    return sb.toString().takeIf { it.isNotBlank() }
  }

  fun currentProgressSnapshot(): ProgressSnapshot? {
    val video = _state.value.currentVideo ?: return null
    val player = _exoPlayer
    val pos = (player?.currentPosition ?: _state.value.currentPositionMs).coerceAtLeast(0L)
    val dur =
      player?.duration?.takeIf { it > 0L } ?: _state.value.durationMs.takeIf { it > 0L }
        ?: video.durationMs
    return ProgressSnapshot(videoId = video.id, positionMs = pos, durationMs = dur)
  }

  fun releasePlayer() {
    emitCurrentProgressSnapshot()
    codecSelector.strictSoftwareOnly = false
    releasePlayerInternal(preserveState = false)
    sessionBridge.releaseSession()
  }

  private fun applyInitialTrackPreferences(
    player: ExoPlayer,
    subtitlesEnabled: Boolean,
    preferredAudioLanguage: String?,
  ) {
    val builder =
      player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    if (!preferredAudioLanguage.isNullOrBlank()) {
      builder.setPreferredAudioLanguage(preferredAudioLanguage)
    } else {
      builder.setPreferredAudioLanguage(null)
    }
    player.trackSelectionParameters = builder.build()
  }

  private fun rebuildAndPrepareCurrentQueue(resumePosMs: Long) {
    val snapshot = _state.value
    if (snapshot.queue.isEmpty()) return
    val clampedIndex = snapshot.currentIndex.coerceIn(0, snapshot.queue.lastIndex)
    val player = acquirePlayer()

    _state.update {
      it.copy(
        isBuffering = true,
        playerError = null,
        errorTitle = null,
        canRetryWithSoftwareDecoder = false,
        unsupportedTrackWarning = null,
        isHardwareDecoder = !codecSelector.preferSoftwareOnly,
        decoderMode =
          if (codecSelector.preferSoftwareOnly) DecoderMode.SOFTWARE_FALLBACK
          else DecoderMode.HARDWARE_PREFERRED,
      )
    }

    setQueueOnPlayer(
      player = player,
      videos = snapshot.queue,
      startIndex = clampedIndex,
      startPositionMs =
        if (snapshot.isCurrentItemLive && resumePosMs <= 0L) C.TIME_UNSET
        else resumePosMs.coerceAtLeast(0L),
    )
    player.setPlaybackSpeed(snapshot.playbackSpeed)
    player.prepare()
    player.playWhenReady = true
  }

  private fun releasePlayerInternal(preserveState: Boolean) {
    val player = _exoPlayer ?: return
    playRequestStartedElapsedMs = 0L
    player.removeListener(playerListener)
    player.removeAnalyticsListener(analyticsListener)
    player.clearVideoSurface()
    player.stop()
    player.clearMediaItems()
    player.release()
    _exoPlayer = null
    _playerFlow.value = null
    delayedCueQueue.clear()
    _subtitleCues.value = emptyList()
    if (!preserveState) {
      parsedCuesBySubtitleUri.clear()
      externalSubtitlesByVideo.clear()
      streamUriOverrides.clear()
      streamMimeOverrides.clear()
      streamAudioUriOverrides.clear()
      streamAudioMimeOverrides.clear()
      streamFallbackQueues.clear()
      activeResolvedStreams.clear()
      failedStreamUrlsByVideo.clear()
      failedSourceTagsByVideo.clear()
      attemptedStreamMimeFallbacks.clear()
      AuraStreamHeaderRegistry.clear()
    }
    updatePlaybackState {
      if (preserveState) {
        it.copy(
          isPlaying = false,
          isBuffering = false,
          videoDiagnostics =
            it.videoDiagnostics.copy(
              decoderInitialized = false,
              firstFrameRendered = false,
              lastDecoderException = null,
            ),
        )
      } else {
        PlayerPlaybackState(
          playbackSpeed = it.playbackSpeed,
          repeatMode = it.repeatMode,
          aspectMode = it.aspectMode,
          subtitlesEnabled = it.subtitlesEnabled,
        )
      }
    }
  }

  private inline fun updatePlaybackState(
    crossinline transform: (PlayerPlaybackState) -> PlayerPlaybackState,
  ) {
    _state.update { previous ->
      val next = transform(previous)
      val computedDiagnosis =
        computeVideoRenderDiagnosis(
          diagnostics = next.videoDiagnostics,
          isPlaying = next.isPlaying,
          currentPositionMs = next.currentPositionMs,
          playerError = next.playerError,
        )
      if (next.videoDiagnostics.diagnosis == computedDiagnosis) {
        next
      } else {
        next.copy(videoDiagnostics = next.videoDiagnostics.copy(diagnosis = computedDiagnosis))
      }
    }
  }

  fun logDiagnosticSnapshot(trigger: String) {
    val s = _state.value
    val d = s.videoDiagnostics
    val line =
      "trigger=$trigger diag=${d.diagnosis.code}(${d.diagnosis.name}) " +
        "surface=${d.surfaceMode.name}[attached=${d.surfaceAttached},size=${d.surfaceWidth}x${d.surfaceHeight}] " +
        "tracks=${d.selectedVideoTrackCount}/${d.supportedVideoTrackCount}/${d.totalVideoTrackCount} " +
        "mime=${s.videoCodecMime ?: "none"} codec=${s.videoCodecFourCc ?: "none"} " +
        "container=${s.containerMimeType ?: "none"} res=${s.videoWidth}x${s.videoHeight} " +
        "decoder=${s.activeDecoderName ?: "none"}(hw=${s.isHardwareDecoder},init=${d.decoderInitialized},${d.decoderInitDurationMs}ms) " +
        "firstFrame=${d.firstFrameRendered}(latency=${s.firstFrameLatencyMs}ms) " +
        "dropped=${d.droppedFramesCount} sizeChanges=${d.videoSizeChangeCount} " +
        "procSamples=${d.frameProcessingSamples} playing=${s.isPlaying} posMs=${s.currentPositionMs} " +
        "decoderErr=${d.lastDecoderException ?: "none"} playerErr=${s.playerError?.message ?: "none"}"
    runCatching {
      if (d.diagnosis == VideoRenderDiagnosis.C_DECODER_FAILED ||
        d.diagnosis == VideoRenderDiagnosis.D_DECODED_NOT_RENDERED ||
        d.diagnosis == VideoRenderDiagnosis.E_SURFACE_DETACHED_OR_INVALID
      ) {
        Log.w(DIAG_LOG_TAG, line)
      } else {
        Log.i(DIAG_LOG_TAG, line)
      }
    }
  }

  private fun emitCurrentProgressSnapshot() {
    currentProgressSnapshot()?.let { _progressSnapshots.tryEmit(it) }
  }

  private fun emitLastTrackedSnapshot() {
    val id = lastTrackedVideoId ?: return
    _progressSnapshots.tryEmit(
      ProgressSnapshot(
        videoId = id,
        positionMs = lastTrackedPositionMs.coerceAtLeast(0L),
        durationMs = lastTrackedDurationMs.coerceAtLeast(0L),
      )
    )
  }

  private fun applyResolvedStreamOverride(id: String, resolved: ResolvedNetworkStream) {
    activeResolvedStreams[id] = resolved
    if (resolved.resolvedUrl.isNotBlank()) {
      streamUriOverrides[id] = resolved.resolvedUrl
    } else {
      streamUriOverrides.remove(id)
    }
    if (!resolved.media3MimeType.isNullOrBlank()) {
      streamMimeOverrides[id] = resolved.media3MimeType
    } else {
      streamMimeOverrides.remove(id)
    }
    if (!resolved.companionAudioUrl.isNullOrBlank()) {
      streamAudioUriOverrides[id] = resolved.companionAudioUrl
    } else {
      streamAudioUriOverrides.remove(id)
    }
    if (!resolved.companionAudioMimeType.isNullOrBlank()) {
      streamAudioMimeOverrides[id] = resolved.companionAudioMimeType
    } else {
      streamAudioMimeOverrides.remove(id)
    }
    if (resolved.requestHeaders.isNotEmpty()) {
      val urls =
        listOfNotNull(
          resolved.resolvedUrl.takeIf { it.isNotBlank() },
          resolved.companionAudioUrl?.takeIf { it.isNotBlank() },
        )
      val includeManifestHost =
        resolved.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
          resolved.media3MimeType == MimeTypes.APPLICATION_MPD ||
          resolved.requestHeaders.isNotEmpty()
      AuraStreamHeaderRegistry.registerStreamHeaders(
        urls = urls,
        headers = resolved.requestHeaders,
        includeManifestHostSuffix = includeManifestHost,
      )
    }
  }

  private fun resolveProtocolBadge(video: VideoItem?): String? {
    if (video == null || video.sourceType != VideoSourceType.NETWORK_STREAM) return null
    if (video.mimeType == "video/youtube" || YouTubeUrlParser.isYouTubeUrl(video.uri)) {
      val overrideUri = streamUriOverrides[video.id]
      val overrideMime = streamMimeOverrides[video.id]
      val subBadge =
        when {
          overrideMime == MimeTypes.APPLICATION_M3U8 || overrideUri?.contains(".m3u8", true) == true -> "HLS"
          overrideMime == MimeTypes.APPLICATION_MPD || overrideUri?.contains(".mpd", true) == true -> "DASH"
          !streamAudioUriOverrides[video.id].isNullOrBlank() -> "HD"
          else -> null
        }
      return if (subBadge != null) "YouTube • $subBadge" else "YouTube"
    }
    if (video.mimeType == "video/facebook" || FacebookStreamResolver.isFacebookUrl(video.uri)) {
      val overrideUri = streamUriOverrides[video.id]
      val overrideMime = streamMimeOverrides[video.id]
      val subBadge =
        when {
          overrideMime == MimeTypes.APPLICATION_M3U8 || overrideUri?.contains(".m3u8", true) == true -> "HLS"
          overrideMime == MimeTypes.APPLICATION_MPD || overrideUri?.contains(".mpd", true) == true -> "DASH"
          !streamAudioUriOverrides[video.id].isNullOrBlank() -> "HD"
          else -> null
        }
      return if (subBadge != null) "Facebook • $subBadge" else "Facebook"
    }
    val effectiveUri = streamUriOverrides[video.id] ?: video.uri
    val effectiveMime = streamMimeOverrides[video.id] ?: video.mimeType
    return NetworkStreamUrlValidator.detectProtocolBadge(effectiveUri, effectiveMime)
  }

  private fun setQueueOnPlayer(
    player: ExoPlayer,
    videos: List<VideoItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) {
    val mediaItems = buildMediaItems(videos)
    val mediaSourceFactory = exoPlayerFactory.createMediaSourceFactory()
    val hasCompanionAudio = videos.any { !streamAudioUriOverrides[it.id].isNullOrBlank() }

    if (hasCompanionAudio && mediaSourceFactory != null) {
      val mediaSources =
        videos.mapIndexed { index, video ->
          val videoItem = mediaItems[index]
          val videoSource = mediaSourceFactory.createMediaSource(videoItem)
          val audioUri = streamAudioUriOverrides[video.id]
          if (audioUri.isNullOrBlank()) {
            videoSource
          } else {
            val audioItemBuilder =
              MediaItem.Builder()
                .setMediaId("${video.id}__audio")
                .setUri(Uri.parse(audioUri))
            streamAudioMimeOverrides[video.id]?.let { audioItemBuilder.setMimeType(it) }
            val audioSource = mediaSourceFactory.createMediaSource(audioItemBuilder.build())
            MergingMediaSource(true, true, videoSource, audioSource)
          }
        }
      player.setMediaSources(mediaSources, startIndex, startPositionMs)
    } else {
      player.setMediaItems(mediaItems, startIndex, startPositionMs)
    }
  }

  internal fun buildMediaItems(videos: List<VideoItem>): List<MediaItem> =
    videos.map { video ->
      val externals = externalSubtitlesByVideo[video.id].orEmpty()
      val subConfigs =
        externals.mapIndexed { idx, attachment ->
          MediaItem.SubtitleConfiguration.Builder(Uri.parse(attachment.subtitleUri))
            .setId(attachment.subtitleUri)
            .setMimeType(attachment.mimeType)
            .setLanguage(attachment.language)
            .setLabel(attachment.displayName)
            .setSelectionFlags(if (idx == 0) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
        }
      val effectiveUriString =
        if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
          streamUriOverrides[video.id] ?: video.uri
        } else {
          video.uri
        }
      val builder =
        MediaItem.Builder()
          .setMediaId(video.id)
          .setUri(Uri.parse(effectiveUriString))
          .setSubtitleConfigurations(subConfigs)
          .setMediaMetadata(
            MediaMetadata.Builder()
              .setTitle(video.title)
              .setArtist(video.folderName)
              .setSubtitle(video.folderName)
              .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
              .build()
          )

      if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
        val overrideMime = streamMimeOverrides[video.id]
        if (!overrideMime.isNullOrBlank()) {
          builder.setMimeType(overrideMime)
        } else {
          when (val validated = NetworkStreamUrlValidator.validate(effectiveUriString)) {
            is StreamUrlValidationResult.Valid -> {
              validated.protocol.media3MimeType?.let { builder.setMimeType(it) }
            }
            is StreamUrlValidationResult.Invalid -> {
              if (video.mimeType == MimeTypes.APPLICATION_M3U8 || video.mimeType == MimeTypes.APPLICATION_MPD) {
                builder.setMimeType(video.mimeType)
              }
            }
          }
        }
      }

      builder.build()
    }

  companion object {
    private const val MAX_CACHED_SUBTITLE_URIS = 8
    const val DIAG_LOG_TAG = "AuraVideoDiag"

    fun computeVideoRenderDiagnosis(
      diagnostics: VideoRenderDiagnostics,
      isPlaying: Boolean,
      currentPositionMs: Long,
      playerError: AppError.Playback?,
    ): VideoRenderDiagnosis {
      val isDecoderFailureCode =
        playerError?.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
          playerError?.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
          playerError?.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
          playerError?.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
          playerError?.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES

      if (diagnostics.lastDecoderException != null || isDecoderFailureCode) {
        return VideoRenderDiagnosis.C_DECODER_FAILED
      }
      if (diagnostics.tracksEvaluated && diagnostics.totalVideoTrackCount == 0) {
        return VideoRenderDiagnosis.A_VIDEO_TRACK_MISSING
      }
      if (
        diagnostics.tracksEvaluated &&
          diagnostics.totalVideoTrackCount > 0 &&
          diagnostics.selectedVideoTrackCount == 0
      ) {
        return VideoRenderDiagnosis.B_VIDEO_TRACK_DISABLED
      }
      if (diagnostics.firstFrameRendered) {
        return VideoRenderDiagnosis.HEALTHY
      }
      if (
        diagnostics.selectedVideoTrackCount > 0 &&
          (!diagnostics.surfaceAttached ||
            diagnostics.surfaceWidth <= 0 ||
            diagnostics.surfaceHeight <= 0)
      ) {
        return VideoRenderDiagnosis.E_SURFACE_DETACHED_OR_INVALID
      }
      if (
        diagnostics.selectedVideoTrackCount > 0 &&
          diagnostics.decoderInitialized &&
          diagnostics.hasValidSurface &&
          !diagnostics.firstFrameRendered &&
          (isPlaying || currentPositionMs > 0L || diagnostics.frameProcessingSamples > 0L)
      ) {
        return VideoRenderDiagnosis.D_DECODED_NOT_RENDERED
      }
      return VideoRenderDiagnosis.PENDING
    }
  }
}
