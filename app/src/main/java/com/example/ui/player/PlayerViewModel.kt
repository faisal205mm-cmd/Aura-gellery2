package com.example.ui.player

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.text.Cue
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.AudioTrackOption
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.SubtitleTrackOption
import com.example.domain.model.VideoQualityOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.player.AuraPlayerManager
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.NetworkStreamResolver
import com.example.player.PlayerPlaybackState
import com.example.player.SubtitleImportResult
import com.example.player.TimedTextCue
import com.example.player.VideoSurfaceMode
import com.example.player.YouTubePlaybackState
import com.example.player.YouTubeUrlParser
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlayerUiState(
  val playback: PlayerPlaybackState = PlayerPlaybackState(),
  val settings: PlaybackSettings = PlaybackSettings(),
  val isLoadingSource: Boolean = true,
  val subtitleFeedbackMessage: String? = null,
  val youTubePlayback: YouTubePlaybackState? = null,
)

@HiltViewModel
class PlayerViewModel
@Inject
constructor(
  private val playerManager: AuraPlayerManager,
  private val videoRepository: VideoRepository,
  private val playlistRepository: PlaylistRepository,
  private val settingsRepository: SettingsRepository,
  private val externalSubtitleDiscovery: ExternalSubtitleDiscovery,
  private val savePlaybackProgressUseCase: SavePlaybackProgressUseCase,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
) : ViewModel() {

  private val isLoadingSource = MutableStateFlow(true)
  private val subtitleFeedbackMessage = MutableStateFlow<String?>(null)
  private val youTubePlayback = MutableStateFlow<YouTubePlaybackState?>(null)
  private var loadedKey: String? = null
  private var lastRequestVideoId: String? = null
  private var lastRequestPlaylistId: Long? = null
  private var lastRequestForceSw: Boolean = false
  private val autoRecoveryAttempts = mutableMapOf<String, Int>()
  private var pollingJob: Job? = null
  private var loadJob: Job? = null
  private var lastPersistedAtMs: Long = 0L
  private var lastPersistedVideoId: String? = null
  private var lastPersistedPositionMs: Long = -1L

  val subtitleCues: StateFlow<List<Cue>> = playerManager.subtitleCues

  val uiState: StateFlow<PlayerUiState> =
    combine(
        playerManager.state,
        settingsRepository.settings,
        isLoadingSource,
        subtitleFeedbackMessage,
        youTubePlayback,
      ) { playback, settings, loading, subFeedback, ytPlayback ->
        PlayerUiState(
          playback = playback,
          settings = settings,
          isLoadingSource = loading,
          subtitleFeedbackMessage = subFeedback,
          youTubePlayback = ytPlayback,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PlayerUiState(),
      )

  init {
    viewModelScope.launch {
      playerManager.progressSnapshots.collect { snapshot ->
        savePlaybackProgressUseCase(snapshot.videoId, snapshot.positionMs, snapshot.durationMs)
      }
    }
    viewModelScope.launch {
      combine(playerManager.state, isLoadingSource) { playbackState, loading ->
        playbackState to loading
      }.collect { (playbackState, loading) ->
        if (loading) return@collect
        val err = playbackState.playerError ?: return@collect
        val currentVideo = playbackState.currentVideo ?: return@collect
        val isYouTubeStream = YouTubeUrlParser.isYouTubeUrl(currentVideo.uri)
        val attemptsUsed = autoRecoveryAttempts[currentVideo.id] ?: 0
        if (
          currentVideo.sourceType == VideoSourceType.NETWORK_STREAM &&
            youTubePlayback.value == null &&
            isAutoRecoverableStreamError(err.errorCode) &&
            attemptsUsed < 3
        ) {
          autoRecoveryAttempts[currentVideo.id] = attemptsUsed + 1
          if (attemptsUsed == 2) {
            playerManager.clearFailedStreamUrls(currentVideo.id)
          }
          val vid = lastRequestVideoId ?: currentVideo.id
          loadAndPlay(
            videoId = vid,
            playlistId = lastRequestPlaylistId,
            forceSoftwareDecoder = lastRequestForceSw || playerManager.isPreferringSoftwareDecoder(),
            forceReResolve = true,
            // Round 1 switches YouTube streams to proxy fallback; round 2 retries non-proxy alternate clients if proxies failed; round 3 clears cache for expired streams
            preferProxyFallback = isYouTubeStream && attemptsUsed == 0,
            resumePositionMsOverride = playbackState.currentPositionMs.takeIf { it > 1_500L },
          )
        }
      }
    }
  }

  private fun isAutoRecoverableStreamError(
    errorCode: Int?,
  ): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
      errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
      errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
      errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
      errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
      errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
      errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
      errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
      errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
      errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
      errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
      errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
      errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
      errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
      errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
      errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED

  fun onPlayerScreenEntered() {
    playerManager.setUiActive(true)
    playerManager.acquirePlayer()
  }

  fun loadAndPlay(
    videoId: String,
    playlistId: Long?,
    forceSoftwareDecoder: Boolean = false,
    forceReResolve: Boolean = false,
    preferProxyFallback: Boolean = false,
    resumePositionMsOverride: Long? = null,
  ) {
    val requestKey = "$videoId:${playlistId ?: -1L}:$forceSoftwareDecoder"
    lastRequestVideoId = videoId
    lastRequestPlaylistId = playlistId
    lastRequestForceSw = forceSoftwareDecoder
    val activePlayer = playerManager.currentPlayer
    val activeState = playerManager.state.value
    val activeYouTube = youTubePlayback.value
    if (!forceReResolve && activeYouTube != null && activeYouTube.videoItem.id == videoId && loadedKey == requestKey) {
      isLoadingSource.value = false
      return
    }
    if (
      !forceReResolve &&
        activePlayer != null &&
        activePlayer.mediaItemCount > 0 &&
        activeState.playerError == null &&
        activeState.currentVideo?.id == videoId &&
        (!forceSoftwareDecoder || playerManager.isPreferringSoftwareDecoder()) &&
        (activeState.currentVideo.sourceType != VideoSourceType.NETWORK_STREAM ||
          playerManager.isPreferringSoftwareDecoder()) &&
        (loadedKey == requestKey || playlistId == null)
    ) {
      youTubePlayback.value = null
      loadedKey = requestKey
      isLoadingSource.value = false
      startPolling()
      return
    }
    if (!forceReResolve) {
      autoRecoveryAttempts.remove(videoId)
      playerManager.clearFailedStreamUrls(videoId)
    }
    loadedKey = requestKey

    loadJob?.cancel()
    loadJob =
      viewModelScope.launch {
        isLoadingSource.value = true
        try {
          val currentSettings = settingsRepository.settings.first()
          val playlistVideos =
            if (playlistId != null && playlistId > 0L) {
              playlistRepository.observePlaylistById(playlistId).first()?.videos.orEmpty()
            } else {
              emptyList()
            }

          val targetVideo = videoRepository.getVideoById(videoId)
          val queue =
            when {
              playlistVideos.isNotEmpty() -> playlistVideos
              targetVideo?.sourceType == VideoSourceType.NETWORK_STREAM -> listOf(targetVideo)
              currentSettings.autoPlayNext -> videoRepository.observeAllVideos().first()
              else -> listOfNotNull(targetVideo)
            }

          val finalQueue = queue.ifEmpty { listOfNotNull(targetVideo) }
          val startIndex = finalQueue.indexOfFirst { it.id == videoId }.coerceAtLeast(0)

          if (finalQueue.isNotEmpty()) {
            val startVideo = finalQueue[startIndex]
            val parsedYouTube = YouTubeUrlParser.parse(startVideo.uri)
            youTubePlayback.value = null

            val failedUrls =
              if (forceReResolve) playerManager.getFailedStreamUrls(startVideo.id) else emptySet()
            val failedSourceTags =
              if (forceReResolve) playerManager.getFailedSourceTags(startVideo.id) else emptySet()
            val resolvedStream =
              if (startVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
                NetworkStreamResolver.resolve(
                  rawUrl = startVideo.uri,
                  skipUrls = failedUrls,
                  skipSourceTags = failedSourceTags,
                  preferProxyFallback = preferProxyFallback,
                )
              } else {
                null
              }

            val resolvedTitle = resolvedStream?.resolvedTitle?.trim()?.takeIf { it.isNotBlank() }
            val isFacebookUrl =
              parsedYouTube == null && com.example.player.FacebookStreamResolver.isFacebookUrl(startVideo.uri)
            val resolvedAuthorFolder =
              when {
                parsedYouTube != null && !resolvedStream?.resolvedAuthor.isNullOrBlank() ->
                  "YouTube • ${resolvedStream?.resolvedAuthor}"
                isFacebookUrl && !resolvedStream?.resolvedAuthor.isNullOrBlank() ->
                  "Facebook • ${resolvedStream?.resolvedAuthor}"
                else -> resolvedStream?.resolvedAuthor?.trim()?.takeIf { it.isNotBlank() }
              }
            val resolvedDuration =
              resolvedStream?.resolvedDurationMs?.takeIf { it > 0L } ?: startVideo.durationMs
            val resolvedMime =
              resolvedStream?.containerMimeType
                ?: resolvedStream?.media3MimeType
                ?: startVideo.mimeType

            if (
              startVideo.sourceType == VideoSourceType.NETWORK_STREAM &&
                resolvedStream != null &&
                resolvedStream.resolutionError == null
            ) {
              videoRepository.updateNetworkStreamMetadata(
                videoId = startVideo.id,
                title = resolvedTitle,
                folderName = resolvedAuthorFolder,
                durationMs = resolvedDuration,
                mimeType = resolvedMime,
              )
            }

            val effectiveTitle =
              if (
                resolvedTitle != null &&
                  (startVideo.title.startsWith("YouTube (") ||
                    startVideo.title.startsWith("Facebook Video") ||
                    startVideo.title.startsWith("Facebook Reel") ||
                    startVideo.title == startVideo.uri ||
                    startVideo.title == "Network Stream" ||
                    startVideo.title == "watch" ||
                    startVideo.title == "video")
              ) {
                resolvedTitle
              } else {
                startVideo.title
              }

            val urlStartMs = (parsedYouTube?.startSeconds ?: 0L).coerceAtLeast(0L) * 1_000L
            val preservedResumeMs =
              if (forceReResolve) (resumePositionMsOverride ?: 0L).coerceAtLeast(0L) else 0L
            val effectiveStartVideo =
              startVideo.copy(
                title = effectiveTitle,
                folderName = resolvedAuthorFolder ?: startVideo.folderName,
                durationMs = resolvedDuration,
                mimeType = resolvedMime,
                lastPlayedPositionMs =
                  when {
                    preservedResumeMs > 1_500L -> preservedResumeMs
                    urlStartMs > 0L -> urlStartMs
                    else -> startVideo.lastPlayedPositionMs
                  },
              )

            val effectiveQueue =
              finalQueue.mapIndexed { idx, item ->
                if (idx == startIndex) effectiveStartVideo else item
              }

            val repeatedFailedUrl =
              forceReResolve &&
                resolvedStream != null &&
                resolvedStream.resolutionError == null &&
                resolvedStream.resolvedUrl in failedUrls
            val isFacebookStream =
              com.example.player.FacebookStreamResolver.isFacebookUrl(effectiveStartVideo.uri)
            val resolutionError =
              resolvedStream?.resolutionError
                ?: if (repeatedFailedUrl) {
                  when {
                    parsedYouTube != null ->
                      "YouTube rejected or expired all discovered stream endpoints for this video. Tap Retry Playback to try again."
                    isFacebookStream ->
                      "Facebook rejected or expired all discovered stream endpoints for this video. Tap Retry Playback to try again."
                    else ->
                      "All discovered stream URLs for this link failed to play. Tap Retry Playback to try again."
                  }
                } else {
                  null
                }
            if (resolutionError != null) {
              pollingJob?.cancel()
              withContext(Dispatchers.Main.immediate) {
                playerManager.reportStreamResolutionError(
                  video = effectiveStartVideo,
                  queue = effectiveQueue,
                  startIndex = startIndex,
                  title =
                    when {
                      parsedYouTube != null -> "YouTube Stream Unavailable"
                      isFacebookStream -> "Facebook Stream Unavailable"
                      else -> "Stream Unavailable"
                    },
                  message = resolutionError,
                  isRetryable = true,
                )
              }
              return@launch
            }

            val resolvedStreamOverrides =
              if (resolvedStream != null) mapOf(effectiveStartVideo.id to resolvedStream)
              else emptyMap()

            val localSubtitles =
              if (effectiveStartVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
                emptyList()
              } else {
                externalSubtitleDiscovery.loadSubtitlesForVideo(effectiveStartVideo)
              }
            val discoveredSubtitles =
              (localSubtitles + resolvedStream?.subtitleTracks.orEmpty())
                .distinctBy { it.subtitleUri }

            val parsedCuesMap = mutableMapOf<String, List<TimedTextCue>>()
            localSubtitles.forEach { attachment ->
              if (
                attachment.mimeType == MimeTypes.APPLICATION_SUBRIP ||
                  attachment.mimeType == MimeTypes.TEXT_VTT
              ) {
                val cues =
                  externalSubtitleDiscovery.readParsedSrtOrVttCues(
                    attachment.subtitleUri,
                    attachment.mimeType,
                  )
                if (cues.isNotEmpty()) {
                  parsedCuesMap[attachment.subtitleUri] = cues
                }
              }
            }
            val effectivePreferSw =
              forceSoftwareDecoder ||
                currentSettings.preferSoftwareDecoder ||
                effectiveStartVideo.sourceType == VideoSourceType.NETWORK_STREAM
            withContext(Dispatchers.Main.immediate) {
              playerManager.cacheParsedExternalSubtitles(
                videoId = effectiveStartVideo.id,
                attachments = discoveredSubtitles,
                parsedByUri = parsedCuesMap,
              )

              playerManager.playQueue(
                videos = effectiveQueue,
                startIndex = startIndex,
                resumeSavedPosition =
                  currentSettings.resumePlayback || urlStartMs > 0L || preservedResumeMs > 1_500L,
                initialSpeed = currentSettings.defaultPlaybackSpeed,
                aspectMode = currentSettings.defaultAspectMode,
                subtitlesEnabled = currentSettings.subtitlesEnabled,
                preferredAudioLanguage = currentSettings.preferredAudioLanguage,
                initialExternalSubtitles =
                  if (discoveredSubtitles.isNotEmpty()) {
                    mapOf(effectiveStartVideo.id to discoveredSubtitles)
                  } else {
                    emptyMap()
                  },
                preferSoftwareDecoder = effectivePreferSw,
                streamOverrides = resolvedStreamOverrides,
                strictSoftwareDecoder =
                  effectivePreferSw && effectiveStartVideo.sourceType == VideoSourceType.NETWORK_STREAM,
              )
            }
            startPolling()
          } else {
            val missingPlaceholder =
              com.example.domain.model.VideoItem(
                id = videoId,
                uri = "",
                title = "Stream Unavailable",
                folderName = "Network",
                durationMs = 0L,
                width = 0,
                height = 0,
                sizeBytes = 0L,
                mimeType = "video/mp4",
                sourceType = VideoSourceType.NETWORK_STREAM,
                dateAddedMs = 0L,
              )
            withContext(Dispatchers.Main.immediate) {
              playerManager.reportStreamResolutionError(
                video = missingPlaceholder,
                queue = listOf(missingPlaceholder),
                startIndex = 0,
                title = "Video Not Found",
                message = "This video or stream entry is no longer available.",
                isRetryable = false,
              )
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (e: Exception) {
          val fallbackVideo =
            playerManager.state.value.currentVideo
              ?: com.example.domain.model.VideoItem(
                id = videoId,
                uri = "",
                title = "Stream Unavailable",
                folderName = "Network",
                durationMs = 0L,
                width = 0,
                height = 0,
                sizeBytes = 0L,
                mimeType = "video/mp4",
                sourceType = VideoSourceType.NETWORK_STREAM,
                dateAddedMs = 0L,
              )
          withContext(Dispatchers.Main.immediate) {
            playerManager.reportStreamResolutionError(
              video = fallbackVideo,
              queue = listOf(fallbackVideo),
              startIndex = 0,
              title = "Stream Unavailable",
              message = e.localizedMessage ?: "Failed to prepare stream for playback.",
              isRetryable = true,
            )
          }
        } finally {
          isLoadingSource.value = false
        }
      }
  }

  private fun startPolling() {
    pollingJob?.cancel()
    pollingJob =
      viewModelScope.launch {
        while (isActive) {
          playerManager.pollPosition()
          val now = System.currentTimeMillis()
          if (now - lastPersistedAtMs >= 2_500L) {
            persistCurrentProgress(onlyIfMoved = true)
            lastPersistedAtMs = now
          }
          val activeState = playerManager.state.value
          val intervalMs =
            when {
              activeState.subtitlesEnabled && activeState.subtitleDelayMs != 0L -> 150L
              activeState.isPlaying || activeState.isBuffering -> 450L
              else -> 1_000L
            }
          delay(intervalMs)
        }
      }
  }

  fun persistCurrentProgress(onlyIfMoved: Boolean = false) {
    val activeYt = youTubePlayback.value
    if (activeYt != null) {
      val videoId = activeYt.videoItem.id
      val posMs = activeYt.currentPositionMs
      val durMs = activeYt.durationMs
      if (
        onlyIfMoved &&
          videoId == lastPersistedVideoId &&
          kotlin.math.abs(posMs - lastPersistedPositionMs) < 500L
      ) {
        return
      }
      lastPersistedVideoId = videoId
      lastPersistedPositionMs = posMs
      viewModelScope.launch { savePlaybackProgressUseCase(videoId, posMs, durMs) }
      return
    }
    val snapshot = playerManager.currentProgressSnapshot() ?: return
    if (
      onlyIfMoved &&
        snapshot.videoId == lastPersistedVideoId &&
        kotlin.math.abs(snapshot.positionMs - lastPersistedPositionMs) < 500L
    ) {
      return
    }
    lastPersistedVideoId = snapshot.videoId
    lastPersistedPositionMs = snapshot.positionMs
    viewModelScope.launch {
      savePlaybackProgressUseCase(snapshot.videoId, snapshot.positionMs, snapshot.durationMs)
    }
  }

  fun onAppBackgrounded(isInPipMode: Boolean = false) {
    pollingJob?.cancel()
    persistCurrentProgress()
    if (!isInPipMode && !uiState.value.settings.backgroundAudioPlayback) {
      playerManager.pause()
    }
  }

  fun onAppForegrounded() {
    if (loadedKey != null && youTubePlayback.value == null) {
      startPolling()
    }
  }

  fun onLeavePlayer(preservePlayer: Boolean = false) {
    pollingJob?.cancel()
    persistCurrentProgress()
    if (youTubePlayback.value != null) {
      if (!preservePlayer) {
        youTubePlayback.value = null
        loadedKey = null
      }
      playerManager.setUiActive(false)
      return
    }
    if (preservePlayer) {
      playerManager.setUiActive(false)
      loadedKey = null
      return
    }
    playerManager.setUiActive(false)
    val shouldKeepBackgroundAudio =
      uiState.value.settings.backgroundAudioPlayback &&
        (playerManager.state.value.isPlaying || playerManager.currentPlayer?.playWhenReady == true)
    if (!shouldKeepBackgroundAudio) {
      playerManager.releasePlayer()
      loadedKey = null
    }
  }

  fun importExternalSubtitle(uri: Uri) {
    val videoId = playerManager.state.value.currentVideo?.id ?: return
    viewModelScope.launch {
      when (val result = externalSubtitleDiscovery.registerSafSubtitle(videoId, uri)) {
        is SubtitleImportResult.Success -> {
          val attachment = result.attachment
          val parsed =
            if (
              attachment.mimeType == MimeTypes.APPLICATION_SUBRIP ||
                attachment.mimeType == MimeTypes.TEXT_VTT
            ) {
              externalSubtitleDiscovery.readParsedSrtOrVttCues(
                attachment.subtitleUri,
                attachment.mimeType,
              )
            } else {
              emptyList()
            }
          playerManager.attachExternalSubtitle(
            videoId = videoId,
            attachment = attachment,
            parsedCues = parsed,
            autoSelect = true,
          )
          settingsRepository.setSubtitlesEnabled(true)
          subtitleFeedbackMessage.value = "Loaded subtitle: ${attachment.displayName}"
        }
        is SubtitleImportResult.UnsupportedFormat -> {
          subtitleFeedbackMessage.value = result.message
        }
        is SubtitleImportResult.Error -> {
          subtitleFeedbackMessage.value = result.message
        }
      }
    }
  }

  fun dismissSubtitleFeedback() {
    subtitleFeedbackMessage.value = null
  }

  fun selectAudioTrack(option: AudioTrackOption) = playerManager.selectAudioTrack(option)

  fun resetAudioTrackToAuto() = playerManager.resetAudioTrackToAuto()

  fun selectVideoQuality(option: VideoQualityOption) = playerManager.selectVideoQuality(option)

  fun resetVideoQualityToAuto() = playerManager.resetVideoQualityToAuto()

  fun selectSubtitleTrack(option: SubtitleTrackOption) {
    playerManager.selectSubtitleTrack(option)
    viewModelScope.launch { settingsRepository.setSubtitlesEnabled(true) }
  }

  fun setSubtitlesEnabled(enabled: Boolean) {
    playerManager.setSubtitlesEnabled(enabled)
    viewModelScope.launch { settingsRepository.setSubtitlesEnabled(enabled) }
  }

  fun adjustSubtitleDelayMs(deltaMs: Long) {
    val current = playerManager.state.value.subtitleDelayMs
    val selected = playerManager.state.value.subtitleTracks.firstOrNull { it.isSelected }
    val target = current + deltaMs
    if (selected != null && !selected.supportsNegativeDelay && target < 0L) {
      playerManager.setSubtitleDelayMs(0L)
      subtitleFeedbackMessage.value =
        "Negative subtitle advance is supported for external SRT/WebVTT files; embedded streams support 0.0s to +10.0s delay."
      return
    }
    playerManager.setSubtitleDelayMs(target)
    persistActiveExternalSubtitleDelay()
  }

  fun resetSubtitleDelay() {
    playerManager.setSubtitleDelayMs(0L)
    persistActiveExternalSubtitleDelay()
  }

  private fun persistActiveExternalSubtitleDelay() {
    val state = playerManager.state.value
    val videoId = state.currentVideo?.id ?: return
    val activeUri = state.subtitleTracks.firstOrNull { it.isSelected }?.externalUri ?: return
    val delay = state.subtitleDelayMs
    viewModelScope.launch {
      externalSubtitleDiscovery.saveSubtitleDelay(videoId, activeUri, delay)
    }
  }

  fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    viewModelScope.launch { settingsRepository.setSubtitleFontSize(fontSize) }
  }

  fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    viewModelScope.launch { settingsRepository.setSubtitleTextColor(textColor) }
  }

  fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    viewModelScope.launch { settingsRepository.setSubtitleBackgroundStyle(style) }
  }

  fun savePreferredBrightness(brightness: Float) {
    viewModelScope.launch {
      if (uiState.value.settings.rememberBrightness) {
        settingsRepository.setPreferredBrightness(brightness)
      }
    }
  }

  fun togglePlayPause() = playerManager.togglePlayPause()

  fun seekTo(positionMs: Long) = playerManager.seekTo(positionMs)

  fun seekForward() {
    val seconds = uiState.value.settings.doubleTapSeekSeconds
    playerManager.seekBy(seconds * 1_000L)
  }

  fun seekBackward() {
    val seconds = uiState.value.settings.doubleTapSeekSeconds
    playerManager.seekBy(-seconds * 1_000L)
  }

  fun setPlaybackSpeed(speed: Float) = playerManager.setPlaybackSpeed(speed)

  fun cycleRepeatMode() = playerManager.cycleRepeatMode()

  fun setAspectMode(mode: AspectResizeMode) = playerManager.setAspectMode(mode)

  fun cycleAspectMode() {
    val entries = AspectResizeMode.entries
    val current = playerManager.state.value.aspectMode
    val next = entries[(entries.indexOf(current) + 1) % entries.size]
    playerManager.setAspectMode(next)
  }

  fun next() = playerManager.next()

  fun previous() = playerManager.previous()

  fun retry() {
    val activeVideo = playerManager.state.value.currentVideo
    val isNetworkStream = activeVideo?.sourceType == VideoSourceType.NETWORK_STREAM
    val isYouTubeStream = activeVideo != null && YouTubeUrlParser.isYouTubeUrl(activeVideo.uri)
    val err = playerManager.state.value.playerError
    val needsReResolution =
      isNetworkStream &&
        (playerManager.currentPlayer?.mediaItemCount == 0 ||
          (err != null && (isYouTubeStream || isAutoRecoverableStreamError(err.errorCode))))
    val vid = lastRequestVideoId ?: activeVideo?.id
    if (needsReResolution && vid != null) {
      loadedKey = null
      autoRecoveryAttempts.remove(vid)
      playerManager.clearFailedStreamUrls(vid)
      loadAndPlay(
        videoId = vid,
        playlistId = lastRequestPlaylistId,
        forceSoftwareDecoder = lastRequestForceSw || playerManager.isPreferringSoftwareDecoder(),
        forceReResolve = true,
        preferProxyFallback = false,
        resumePositionMsOverride = playerManager.state.value.currentPositionMs.takeIf { it > 1_500L },
      )
    } else {
      playerManager.retry()
    }
  }

  fun openYouTubeWebFallback() {
    val video = playerManager.state.value.currentVideo ?: return
    val parsed = YouTubeUrlParser.parse(video.uri) ?: return
    pollingJob?.cancel()
    playerManager.releasePlayer()
    val resumeSec =
      when {
        parsed.startSeconds > 0L -> parsed.startSeconds
        video.lastPlayedPositionMs > 1_000L -> video.lastPlayedPositionMs / 1_000L
        else -> 0L
      }
    val effectiveRef = YouTubeUrlParser.withStartSeconds(parsed, resumeSec)
    youTubePlayback.value =
      YouTubePlaybackState(
        videoItem = video,
        videoRef = effectiveRef,
        fallbackToMobileWeb = true,
        isPlaying = true,
        isBuffering = true,
        isReady = false,
        currentPositionMs = resumeSec * 1_000L,
        durationMs = video.durationMs,
        resolvedTitle = video.title,
      )
    isLoadingSource.value = false
  }

  fun retryWithSoftwareDecoder() = playerManager.retryWithSoftwareDecoder()

  fun setPreferSoftwareDecoder(enabled: Boolean) {
    playerManager.setPreferSoftwareDecoder(enabled)
    viewModelScope.launch { settingsRepository.setPreferSoftwareDecoder(enabled) }
  }

  fun switchToTextureViewFallback(reason: String) =
    playerManager.switchToTextureViewFallback(reason)

  fun tryAutoSoftwareFallbackOnBlackFrames(): Boolean =
    playerManager.tryAutoSoftwareFallbackOnBlackFrames()

  fun setSurfaceMode(mode: VideoSurfaceMode) = playerManager.setSurfaceMode(mode, "user_or_sheet")

  fun reportVideoSurfaceState(
    attached: Boolean,
    width: Int,
    height: Int,
    mode: VideoSurfaceMode,
    reason: String? = null,
  ) = playerManager.updateVideoSurfaceState(attached, width, height, mode, reason)

  fun toggleCurrentFavorite() {
    val activeYt = youTubePlayback.value
    if (activeYt != null) {
      val nextFav = !activeYt.videoItem.isFavorite
      youTubePlayback.update { current ->
        current?.copy(videoItem = current.videoItem.copy(isFavorite = nextFav))
      }
      viewModelScope.launch { toggleFavoriteUseCase(activeYt.videoItem.id, nextFav) }
      return
    }
    val video = playerManager.state.value.currentVideo ?: return
    viewModelScope.launch { toggleFavoriteUseCase(video.id, !video.isFavorite) }
  }

  fun onYouTubeReady() {
    youTubePlayback.update { current ->
      current?.copy(
        isReady = true,
        isBuffering = false,
        errorCode = null,
        errorMessage = null,
      )
    }
  }

  fun onYouTubeStateChanged(isPlaying: Boolean, isBuffering: Boolean) {
    youTubePlayback.update { current ->
      current?.copy(
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        isReady = true,
      )
    }
  }

  fun onYouTubeProgress(positionMs: Long, durationMs: Long, title: String?) {
    val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }
    val currentBefore = youTubePlayback.value ?: return
    val renameTarget = cleanTitle?.takeIf { currentBefore.videoItem.title.startsWith("YouTube (") }

    youTubePlayback.update { current ->
      if (current == null) return@update null
      val updatedTitle =
        if (cleanTitle != null && current.videoItem.title.startsWith("YouTube (")) cleanTitle
        else current.videoItem.title
      current.copy(
        currentPositionMs = positionMs.coerceAtLeast(0L),
        durationMs = if (durationMs > 0L) durationMs else current.durationMs,
        resolvedTitle = current.resolvedTitle ?: cleanTitle,
        videoItem =
          if (updatedTitle != current.videoItem.title || (durationMs > 0L && current.videoItem.durationMs <= 0L)) {
            current.videoItem.copy(
              title = updatedTitle,
              durationMs = if (durationMs > 0L) durationMs else current.videoItem.durationMs,
            )
          } else {
            current.videoItem
          },
      )
    }

    if (renameTarget != null) {
      viewModelScope.launch { videoRepository.renameVideo(currentBefore.videoItem.id, renameTarget) }
    }

    val now = System.currentTimeMillis()
    if (now - lastPersistedAtMs >= 2_500L) {
      persistCurrentProgress(onlyIfMoved = true)
      lastPersistedAtMs = now
    }
  }

  fun onYouTubeEmbedError(errorCode: Int) {
    val current = youTubePlayback.value ?: return
    val autoFallbackCodes = setOf(5, 101, 150, 152, 153, -1)
    if (!current.fallbackToMobileWeb && errorCode in autoFallbackCodes) {
      youTubePlayback.update { state ->
        state?.copy(
          fallbackToMobileWeb = true,
          isBuffering = true,
          isReady = false,
          errorCode = null,
          errorMessage = null,
          reloadToken = state.reloadToken + 1,
        )
      }
      return
    }
    val reason =
      when (errorCode) {
        2 -> "Invalid YouTube video ID. Check the link and try again."
        100 -> "This YouTube video was removed or marked private."
        101,
        150,
        152,
        153 -> "This video restricts embedded playback. Try Web Mode or open it in YouTube."
        else -> "YouTube playback could not start (error $errorCode)."
      }
    youTubePlayback.update { state ->
      state?.copy(
        isPlaying = false,
        isBuffering = false,
        errorCode = errorCode,
        errorMessage = reason,
      )
    }
  }

  fun onYouTubeWebError(message: String) {
    youTubePlayback.update { state ->
      state?.copy(
        isPlaying = false,
        isBuffering = false,
        errorMessage = message,
      )
    }
  }

  fun retryYouTubePlayback() {
    youTubePlayback.update { state ->
      state?.copy(
        isBuffering = true,
        isReady = false,
        errorCode = null,
        errorMessage = null,
        reloadToken = state.reloadToken + 1,
      )
    }
  }

  fun switchYouTubeToMobileWeb() {
    youTubePlayback.update { state ->
      state?.copy(
        fallbackToMobileWeb = !state.fallbackToMobileWeb,
        isBuffering = true,
        isReady = false,
        errorCode = null,
        errorMessage = null,
        reloadToken = state.reloadToken + 1,
      )
    }
  }

  override fun onCleared() {
    loadJob?.cancel()
    pollingJob?.cancel()
    super.onCleared()
  }
}
