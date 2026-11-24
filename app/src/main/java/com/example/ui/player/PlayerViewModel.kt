package com.example.ui.player

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MimeTypes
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
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
  val playback: PlayerPlaybackState = PlayerPlaybackState(),
  val settings: PlaybackSettings = PlaybackSettings(),
  val isLoadingSource: Boolean = true,
  val subtitleFeedbackMessage: String? = null,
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
  private var loadedKey: String? = null
  private var pollingJob: Job? = null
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
      ) { playback, settings, loading, subFeedback ->
        PlayerUiState(
          playback = playback,
          settings = settings,
          isLoadingSource = loading,
          subtitleFeedbackMessage = subFeedback,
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
  }

  fun onPlayerScreenEntered() {
    playerManager.setUiActive(true)
    playerManager.acquirePlayer()
  }

  fun loadAndPlay(
    videoId: String,
    playlistId: Long?,
    forceSoftwareDecoder: Boolean = false,
  ) {
    val requestKey = "$videoId:${playlistId ?: -1L}:$forceSoftwareDecoder"
    val activePlayer = playerManager.currentPlayer
    val activeState = playerManager.state.value
    if (
      activePlayer != null &&
        activePlayer.mediaItemCount > 0 &&
        activeState.currentVideo?.id == videoId &&
        (!forceSoftwareDecoder || playerManager.isPreferringSoftwareDecoder()) &&
        (loadedKey == requestKey || playlistId == null)
    ) {
      loadedKey = requestKey
      isLoadingSource.value = false
      startPolling()
      return
    }
    loadedKey = requestKey

    viewModelScope.launch {
      isLoadingSource.value = true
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
        val resolvedStreamOverrides =
          if (startVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
            mapOf(startVideo.id to NetworkStreamResolver.resolve(startVideo.uri))
          } else {
            emptyMap()
          }
        val discoveredSubtitles =
          if (startVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
            emptyList()
          } else {
            externalSubtitleDiscovery.loadSubtitlesForVideo(startVideo)
          }
        val parsedCuesMap = mutableMapOf<String, List<TimedTextCue>>()
        discoveredSubtitles.forEach { attachment ->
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
        playerManager.cacheParsedExternalSubtitles(
          videoId = startVideo.id,
          attachments = discoveredSubtitles,
          parsedByUri = parsedCuesMap,
        )

        val effectivePreferSw = forceSoftwareDecoder || currentSettings.preferSoftwareDecoder
        playerManager.playQueue(
          videos = finalQueue,
          startIndex = startIndex,
          resumeSavedPosition = currentSettings.resumePlayback,
          initialSpeed = currentSettings.defaultPlaybackSpeed,
          aspectMode = currentSettings.defaultAspectMode,
          subtitlesEnabled = currentSettings.subtitlesEnabled,
          preferredAudioLanguage = currentSettings.preferredAudioLanguage,
          initialExternalSubtitles =
            if (discoveredSubtitles.isNotEmpty()) {
              mapOf(startVideo.id to discoveredSubtitles)
            } else {
              emptyMap()
            },
          preferSoftwareDecoder = effectivePreferSw,
          streamOverrides = resolvedStreamOverrides,
        )
      }
      isLoadingSource.value = false
      startPolling()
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
    if (loadedKey != null) {
      startPolling()
    }
  }

  fun onLeavePlayer(preservePlayer: Boolean = false) {
    pollingJob?.cancel()
    persistCurrentProgress()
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

  fun retry() = playerManager.retry()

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
    val video = playerManager.state.value.currentVideo ?: return
    viewModelScope.launch { toggleFavoriteUseCase(video.id, !video.isFavorite) }
  }

  override fun onCleared() {
    pollingJob?.cancel()
    super.onCleared()
  }
}
