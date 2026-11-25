package com.example.ui.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.text.Cue
import com.example.ai.AiPromptBuilder
import com.example.ai.GeminiStreamEvent
import com.example.ai.GeminiVideoContext
import com.example.ai.VideoAiAssistant
import com.example.ai.VideoFrameSampler
import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.AudioTrackOption
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.SubtitleTrackOption
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoQualityOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.AiProviderConfigRepository
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaPermissionLevel
import com.example.player.AuraPlayerManager
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.NetworkStreamResolver
import com.example.player.PlayerPlaybackState
import com.example.player.SubtitleImportResult
import com.example.player.TimedTextCue
import com.example.player.VideoSurfaceMode
import com.example.player.YouTubePlaybackState
import com.example.player.YouTubeUrlParser
import com.example.ui.HomePlaybackRequest
import com.example.ui.player.WebVideoPlaybackState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs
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

data class GeminiChatMessage(
  val id: String,
  val isUser: Boolean,
  val text: String,
  val isStreaming: Boolean = false,
  val timestampMs: Long = System.currentTimeMillis(),
)

private data class HomeChatState(
  val isOpen: Boolean = false,
  val messages: List<GeminiChatMessage> = emptyList(),
  val isStreaming: Boolean = false,
  val error: String? = null,
  val lastFailedQuestion: String? = null,
)

private data class HomeAuxState(
  val hasSession: Boolean = false,
  val isLoadingSource: Boolean = false,
  val subtitleFeedbackMessage: String? = null,
  val chat: HomeChatState = HomeChatState(),
  val aiConfig: AiProviderSettingsState = AiProviderSettingsState(),
)

data class HomeUiState(
  val isSyncingMediaStore: Boolean = false,
  val permissionLevel: MediaPermissionLevel = MediaPermissionLevel.DENIED,
  val activeVideo: VideoItem? = null,
  val playback: PlayerPlaybackState = PlayerPlaybackState(),
  val settings: PlaybackSettings = PlaybackSettings(),
  val isLoadingSource: Boolean = false,
  val subtitleFeedbackMessage: String? = null,
  val isGeminiOpen: Boolean = false,
  val geminiMessages: List<GeminiChatMessage> = emptyList(),
  val isGeminiStreaming: Boolean = false,
  val geminiError: String? = null,
  val canRetryGemini: Boolean = false,
  val activeAiProvider: AiProvider = AiProvider.GEMINI,
  val activeAiLabel: String = "Gemini (Built-in AI)",
  val configuredAiProviders: List<AiProvider> = listOf(AiProvider.GEMINI),
  val youTubePlayback: YouTubePlaybackState? = null,
  val webPlayback: WebVideoPlaybackState? = null,
)

@HiltViewModel
class HomeViewModel
@Inject
constructor(
  private val playerManager: AuraPlayerManager,
  private val videoRepository: VideoRepository,
  private val playlistRepository: PlaylistRepository,
  private val settingsRepository: SettingsRepository,
  private val mediaLibrarySyncManager: MediaLibrarySyncManager,
  private val externalSubtitleDiscovery: ExternalSubtitleDiscovery,
  private val savePlaybackProgressUseCase: SavePlaybackProgressUseCase,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
  private val videoFrameSampler: VideoFrameSampler,
  private val videoAiAssistant: VideoAiAssistant,
  private val aiProviderConfigRepository: AiProviderConfigRepository,
) : ViewModel() {

  private val hasHomeSession = MutableStateFlow(false)
  private val isLoadingSource = MutableStateFlow(false)
  private val subtitleFeedbackMessage = MutableStateFlow<String?>(null)
  private val chatState = MutableStateFlow(HomeChatState())
  private val youTubePlayback = MutableStateFlow<YouTubePlaybackState?>(null)
  private val webPlayback = MutableStateFlow<WebVideoPlaybackState?>(null)

  private var pollingJob: Job? = null
  private var loadJob: Job? = null
  private var geminiJob: Job? = null
  private var activeGeminiVideoId: String? = null
  private var lastHomeRequest: HomePlaybackRequest? = null
  private val autoRecoveredYouTubeIds = mutableSetOf<String>()
  private val autoRecoveredWebStreamIds = mutableSetOf<String>()
  private var lastPersistedAtMs: Long = 0L
  private var lastPersistedVideoId: String? = null
  private var lastPersistedPositionMs: Long = -1L

  val subtitleCues: StateFlow<List<Cue>> = playerManager.subtitleCues

  private val coreMediaFlow =
    combine(
      playerManager.state,
      settingsRepository.settings,
      mediaLibrarySyncManager.permissionLevel,
      mediaLibrarySyncManager.isSyncing,
      videoRepository.observeAllVideos(),
    ) { playback, settings, permissionLevel, isSyncing, allVideos ->
      CoreMediaSnapshot(
        playback = playback,
        settings = settings,
        permissionLevel = permissionLevel,
        isSyncing = isSyncing,
        allVideos = allVideos,
      )
    }

  private val auxFlow =
    combine(
      hasHomeSession,
      isLoadingSource,
      subtitleFeedbackMessage,
      chatState,
      aiProviderConfigRepository.state,
    ) { hasSession, loading, subFeedback, chat, aiConfig ->
      HomeAuxState(
        hasSession = hasSession,
        isLoadingSource = loading,
        subtitleFeedbackMessage = subFeedback,
        chat = chat,
        aiConfig = aiConfig,
      )
    }

  private val webPlayersFlow =
    combine(youTubePlayback, webPlayback) { yt, web -> yt to web }

  val uiState: StateFlow<HomeUiState> =
    combine(coreMediaFlow, auxFlow, webPlayersFlow) { core, aux, (yt, web) ->
      val currentPlaybackVideo = core.playback.currentVideo
      val resolvedActiveVideo =
        when {
          !aux.hasSession -> null
          yt != null -> core.allVideos.firstOrNull { it.id == yt.videoItem.id } ?: yt.videoItem
          web != null -> core.allVideos.firstOrNull { it.id == web.videoItem.id } ?: web.videoItem
          currentPlaybackVideo != null ->
            core.allVideos.firstOrNull { it.id == currentPlaybackVideo.id } ?: currentPlaybackVideo
          else -> null
        }
      HomeUiState(
        isSyncingMediaStore = core.isSyncing,
        permissionLevel = core.permissionLevel,
        activeVideo = resolvedActiveVideo,
        playback = core.playback,
        settings = core.settings,
        isLoadingSource = aux.isLoadingSource,
        subtitleFeedbackMessage = aux.subtitleFeedbackMessage,
        isGeminiOpen = aux.chat.isOpen,
        geminiMessages = aux.chat.messages,
        isGeminiStreaming = aux.chat.isStreaming,
        geminiError = aux.chat.error,
        canRetryGemini = aux.chat.lastFailedQuestion != null && !aux.chat.isStreaming,
        activeAiProvider = aux.aiConfig.activeProvider,
        activeAiLabel = aux.aiConfig.activeModeBadge(),
        configuredAiProviders = aux.aiConfig.configuredProviders(),
        youTubePlayback = yt,
        webPlayback = web,
      )
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = HomeUiState(),
      )

  init {
    viewModelScope.launch {
      playerManager.progressSnapshots.collect { snapshot ->
        savePlaybackProgressUseCase(snapshot.videoId, snapshot.positionMs, snapshot.durationMs)
      }
    }
    viewModelScope.launch {
      combine(playerManager.state, isLoadingSource, hasHomeSession) { playbackState, loading, hasSession ->
        Triple(playbackState, loading, hasSession)
      }.collect { (playbackState, loading, hasSession) ->
        if (!hasSession || loading) return@collect
        val err = playbackState.playerError ?: return@collect
        val currentVideo = playbackState.currentVideo ?: return@collect
        if (
          currentVideo.sourceType == VideoSourceType.NETWORK_STREAM &&
            youTubePlayback.value == null &&
            webPlayback.value == null &&
            isAutoRecoverableStreamError(err.errorCode)
        ) {
          val isYt = YouTubeUrlParser.isYouTubeUrl(currentVideo.uri)
          val req =
            lastHomeRequest?.takeIf { it.videoId == currentVideo.id }
              ?: HomePlaybackRequest(videoId = currentVideo.id)
          if (isYt && autoRecoveredYouTubeIds.add(currentVideo.id)) {
            loadVideoForHome(
              request = req,
              forceReResolve = true,
              preferProxyFallback = true,
            )
          } else if (!isYt) {
            if (autoRecoveredWebStreamIds.add(currentVideo.id)) {
              loadVideoForHome(
                request = req,
                forceReResolve = true,
                preferProxyFallback = false,
                preferWebSniff = true,
              )
            } else if (
              currentVideo.uri.startsWith("http", ignoreCase = true) &&
                (err.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                  err.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                  err.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                  err.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                  err.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
            ) {
              openWebPlayerFallback(currentVideo)
            }
          }
        }
      }
    }
  }

  private fun isAutoRecoverableStreamError(errorCode: Int?): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
      errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
      errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

  fun onPermissionsUpdated() {
    viewModelScope.launch { mediaLibrarySyncManager.syncNowIfPermitted(force = true) }
  }

  fun onHomeForegrounded() {
    mediaLibrarySyncManager.refreshPermissionState()
    if (youTubePlayback.value != null || webPlayback.value != null) {
      hasHomeSession.value = true
    } else if (playerManager.currentPlayer != null && playerManager.state.value.currentVideo != null) {
      playerManager.setUiActive(true)
      hasHomeSession.value = true
      startPolling()
    } else if (hasHomeSession.value && playerManager.state.value.currentVideo == null) {
      hasHomeSession.value = false
    }
  }

  fun onHomePausedOrHidden() {
    pollingJob?.cancel()
    persistCurrentProgress(onlyIfMoved = false)
  }

  fun loadVideoForHome(
    request: HomePlaybackRequest,
    forceReResolve: Boolean = false,
    preferProxyFallback: Boolean = false,
    preferWebSniff: Boolean = false,
  ) {
    lastHomeRequest = request
    val activeVideoChanged = activeGeminiVideoId != null && activeGeminiVideoId != request.videoId
    if (activeVideoChanged) {
      geminiJob?.cancel()
      videoAiAssistant.resetSession()
      chatState.update {
        it.copy(
          messages = emptyList(),
          isStreaming = false,
          error = null,
          lastFailedQuestion = null,
        )
      }
    }
    activeGeminiVideoId = request.videoId

    hasHomeSession.value = true

    loadJob?.cancel()
    loadJob =
      viewModelScope.launch(Dispatchers.Main.immediate) {
        playerManager.setUiActive(true)
        playerManager.acquirePlayer()

        val currentPlayer = playerManager.currentPlayer
        val currentState = playerManager.state.value
        val currentVideo = currentState.currentVideo
        if (
          !forceReResolve &&
            currentPlayer != null &&
            currentPlayer.mediaItemCount > 0 &&
            currentState.playerError == null &&
            currentVideo?.id == request.videoId &&
            (currentVideo.sourceType != VideoSourceType.NETWORK_STREAM ||
              playerManager.isPreferringSoftwareDecoder()) &&
            currentVideo.folderName == (request.folderName ?: currentVideo.folderName)
        ) {
          isLoadingSource.value = false
          startPolling()
          return@launch
        }
        if (!forceReResolve) {
          autoRecoveredYouTubeIds.remove(request.videoId)
          autoRecoveredWebStreamIds.remove(request.videoId)
          playerManager.clearFailedStreamUrls(request.videoId)
        }

        isLoadingSource.value = true
        try {
          val currentSettings = settingsRepository.settings.first()
          val playlistVideos =
            if (request.playlistId != null && request.playlistId > 0L) {
              playlistRepository.observePlaylistById(request.playlistId).first()?.videos.orEmpty()
            } else {
              emptyList()
            }
          val folderVideos =
            if (!request.folderName.isNullOrBlank()) {
              videoRepository.observeAllVideos().first().filter { it.folderName == request.folderName }
            } else {
              emptyList()
            }
          val targetVideo = videoRepository.getVideoById(request.videoId)

          val queue =
            when {
              playlistVideos.isNotEmpty() -> playlistVideos
              targetVideo?.sourceType == VideoSourceType.NETWORK_STREAM -> listOf(targetVideo)
              folderVideos.isNotEmpty() -> folderVideos
              currentSettings.autoPlayNext -> videoRepository.observeAllVideos().first()
              else -> listOfNotNull(targetVideo)
            }

          val finalQueue = queue.ifEmpty { listOfNotNull(targetVideo) }
          val startIndex = finalQueue.indexOfFirst { it.id == request.videoId }.coerceAtLeast(0)

        if (finalQueue.isNotEmpty()) {
          val startVideo = finalQueue[startIndex]
          val parsedYouTube = YouTubeUrlParser.parse(startVideo.uri)
          youTubePlayback.value = null
          webPlayback.value = null

          val failedUrls =
            if (forceReResolve) playerManager.getFailedStreamUrls(startVideo.id) else emptySet()
          val resolvedStream =
            if (startVideo.sourceType == VideoSourceType.NETWORK_STREAM) {
              NetworkStreamResolver.resolve(
                rawUrl = startVideo.uri,
                skipUrls = failedUrls,
                preferProxyFallback = preferProxyFallback,
                preferWebSniff = preferWebSniff,
              )
            } else {
              null
            }

          val resolvedTitle = resolvedStream?.resolvedTitle?.trim()?.takeIf { it.isNotBlank() }
          val renameTarget = resolvedTitle?.takeIf { startVideo.title.startsWith("YouTube (") }
          if (renameTarget != null) {
            videoRepository.renameVideo(startVideo.id, renameTarget)
          }

          val urlStartMs = (parsedYouTube?.startSeconds ?: 0L).coerceAtLeast(0L) * 1_000L
          val effectiveStartVideo =
            startVideo.copy(
              title = renameTarget ?: startVideo.title,
              folderName =
                if (parsedYouTube != null && !resolvedStream?.resolvedAuthor.isNullOrBlank()) {
                  "YouTube • ${resolvedStream?.resolvedAuthor}"
                } else {
                  startVideo.folderName
                },
              durationMs =
                resolvedStream?.resolvedDurationMs?.takeIf { it > 0L } ?: startVideo.durationMs,
              lastPlayedPositionMs =
                if (urlStartMs > 0L) urlStartMs else startVideo.lastPlayedPositionMs,
            )

          if (resolvedStream?.requiresWebPlayerFallback == true && parsedYouTube == null) {
            withContext(Dispatchers.Main.immediate) {
              openWebPlayerFallback(effectiveStartVideo)
            }
            return@launch
          }

          val effectiveQueue =
            finalQueue.mapIndexed { idx, item ->
              if (idx == startIndex) effectiveStartVideo else item
            }

          val repeatedFailedUrl =
            forceReResolve &&
              resolvedStream != null &&
              resolvedStream.resolutionError == null &&
              resolvedStream.resolvedUrl in failedUrls
          val resolutionError =
            resolvedStream?.resolutionError
              ?: if (repeatedFailedUrl) {
                "YouTube denied access to all available stream endpoints (HTTP 403). Tap Retry or open Web Fallback."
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
                title = if (parsedYouTube != null) "YouTube Stream Unavailable" else "Stream Unavailable",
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
          withContext(Dispatchers.Main.immediate) {
            playerManager.cacheParsedExternalSubtitles(
              videoId = effectiveStartVideo.id,
              attachments = discoveredSubtitles,
              parsedByUri = parsedCuesMap,
            )

            playerManager.playQueue(
              videos = effectiveQueue,
              startIndex = startIndex,
              resumeSavedPosition = currentSettings.resumePlayback || urlStartMs > 0L,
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
              preferSoftwareDecoder =
                currentSettings.preferSoftwareDecoder ||
                  effectiveStartVideo.sourceType == VideoSourceType.NETWORK_STREAM,
              streamOverrides = resolvedStreamOverrides,
            )
          }
          startPolling()
        } else {
          hasHomeSession.value = false
          subtitleFeedbackMessage.value = "Video could not be found in your library."
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        hasHomeSession.value = false
        subtitleFeedbackMessage.value =
          e.localizedMessage ?: "Failed to load video for playback."
      } finally {
        isLoadingSource.value = false
      }
    }
  }

  fun closeActiveVideo() {
    loadJob?.cancel()
    isLoadingSource.value = false
    pollingJob?.cancel()
    geminiJob?.cancel()
    persistCurrentProgress(onlyIfMoved = false)
    videoAiAssistant.resetSession()
    activeGeminiVideoId = null
    hasHomeSession.value = false
    youTubePlayback.value = null
    webPlayback.value = null
    chatState.value = HomeChatState()
    playerManager.setUiActive(false)
    playerManager.releasePlayer()
  }

  fun toggleGeminiBar() {
    chatState.update { it.copy(isOpen = !it.isOpen) }
  }

  fun closeGeminiBar() {
    chatState.update { it.copy(isOpen = false) }
  }

  fun clearGeminiChat() {
    geminiJob?.cancel()
    videoAiAssistant.resetSession()
    chatState.update {
      it.copy(
        messages = emptyList(),
        isStreaming = false,
        error = null,
        lastFailedQuestion = null,
      )
    }
  }

  fun dismissGeminiError() {
    chatState.update { it.copy(error = null) }
  }

  fun retryLastGeminiQuestion() {
    val failed = chatState.value.lastFailedQuestion ?: return
    if (chatState.value.isStreaming) return
    sendGeminiQuestion(failed)
  }

  fun selectAiProvider(provider: AiProvider) {
    viewModelScope.launch {
      aiProviderConfigRepository.setActiveProvider(provider)
      videoAiAssistant.resetSession()
      chatState.update { it.copy(error = null) }
    }
  }

  fun switchToBuiltInGeminiAndRetry() {
    val failedQuestion = chatState.value.lastFailedQuestion
    viewModelScope.launch {
      aiProviderConfigRepository.setActiveProvider(AiProvider.GEMINI)
      videoAiAssistant.resetSession()
      chatState.update { it.copy(error = null) }
      if (!failedQuestion.isNullOrBlank()) {
        sendGeminiQuestion(failedQuestion)
      }
    }
  }

  fun sendGeminiQuestion(rawQuestion: String) {
    val cleanQuestion = rawQuestion.trim()
    if (cleanQuestion.isEmpty() || chatState.value.isStreaming) return

    val userMessage =
      GeminiChatMessage(
        id = "user_${System.nanoTime()}",
        isUser = true,
        text = cleanQuestion,
        isStreaming = false,
      )
    val assistantId = "ai_${System.nanoTime()}"
    val streamingPlaceholder =
      GeminiChatMessage(
        id = assistantId,
        isUser = false,
        text = "",
        isStreaming = true,
      )

    chatState.update {
      it.copy(
        isOpen = true,
        isStreaming = true,
        error = null,
        lastFailedQuestion = null,
        messages = it.messages + userMessage + streamingPlaceholder,
      )
    }

    geminiJob?.cancel()
    geminiJob =
      viewModelScope.launch {
        try {
          val playbackSnapshot = playerManager.state.value
          val currentVideo = uiState.value.activeVideo ?: playbackSnapshot.currentVideo
          val activeCaptions =
            subtitleCues.value
              .mapNotNull { it.text?.toString()?.trim() }
              .filter { it.isNotEmpty() }
              .joinToString(" | ")
              .takeIf { it.isNotBlank() }

          val activeYt = youTubePlayback.value
          val effectivePositionMs = activeYt?.currentPositionMs ?: playbackSnapshot.currentPositionMs
          val effectiveDurationMs =
            activeYt?.durationMs?.takeIf { it > 0L }
              ?: playbackSnapshot.durationMs.takeIf { it > 0L }
              ?: currentVideo?.durationMs
              ?: 0L
          val isDetailedSummary = AiPromptBuilder.isSummaryOrDetailQuery(cleanQuestion)
          val visualSample =
            videoFrameSampler.captureVisualSample(
              video = currentVideo,
              positionMs = effectivePositionMs,
              durationMs = effectiveDurationMs,
              maxFrames = if (isDetailedSummary) 6 else 4,
              includeStoryboard = true,
            )

          val transcriptSummary = playerManager.getVideoTranscriptSummaryForAi()
          val audioTracksSummary =
            if (playbackSnapshot.audioTracks.isEmpty()) {
              null
            } else {
              playbackSnapshot.audioTracks.joinToString(", ") { track ->
                val details =
                  listOf(track.languageDisplay, track.codecLabel, track.channelLabel)
                    .filter { it.isNotBlank() }
                    .joinToString("/")
                val selectedMark = if (track.isSelected) "*" else ""
                if (details.isNotEmpty()) "${track.title}$selectedMark ($details)"
                else "${track.title}$selectedMark"
              }
            }
          val subtitleTracksSummary =
            if (playbackSnapshot.subtitleTracks.isEmpty()) {
              null
            } else {
              playbackSnapshot.subtitleTracks.joinToString(", ") { track ->
                val badge =
                  if (track.externalUri != null) " [External ${track.formatLabel}]"
                  else " [${track.formatLabel}]"
                "${track.title} (${track.languageDisplay})$badge"
              }
            }
          val resolvedBitrateKbps =
            playbackSnapshot.activeVideoBitrateKbps.takeIf { it > 0 }
              ?: visualSample.extractedBitrateKbps

          val context =
            currentVideo?.let { video ->
              GeminiVideoContext(
                video = video,
                positionMs = playbackSnapshot.currentPositionMs,
                durationMs = effectiveDurationMs,
                videoWidth = playbackSnapshot.videoWidth,
                videoHeight = playbackSnapshot.videoHeight,
                codecMime = playbackSnapshot.videoCodecMime,
                codecFourCc = playbackSnapshot.videoCodecFourCc,
                activeSubtitles = activeCaptions,
                capturedFrame = visualSample.currentFrameBitmap ?: visualSample.frames.firstOrNull()?.bitmap,
                capturedFrames = visualSample.frames,
                storyboardSheet = visualSample.storyboardBitmap,
                transcriptSummary = transcriptSummary,
                audioTracksSummary = audioTracksSummary,
                subtitleTracksSummary = subtitleTracksSummary,
                activeBitrateKbps = resolvedBitrateKbps,
                frameRateFps = visualSample.frameRateFps,
              )
            }

          videoAiAssistant.askQuestionStream(cleanQuestion, context).collect { event ->
            when (event) {
              is GeminiStreamEvent.Streaming -> {
                chatState.update { state ->
                  state.copy(
                    messages =
                      state.messages.map { msg ->
                        if (msg.id == assistantId) {
                          msg.copy(text = event.accumulatedText, isStreaming = true)
                        } else {
                          msg
                        }
                      }
                  )
                }
              }
              is GeminiStreamEvent.Completed -> {
                chatState.update { state ->
                  state.copy(
                    isStreaming = false,
                    error = null,
                    lastFailedQuestion = null,
                    messages =
                      state.messages.map { msg ->
                        if (msg.id == assistantId) {
                          msg.copy(text = event.finalText, isStreaming = false)
                        } else {
                          msg
                        }
                      },
                  )
                }
              }
              is GeminiStreamEvent.Error -> {
                chatState.update { state ->
                  state.copy(
                    isStreaming = false,
                    error = event.message,
                    lastFailedQuestion = cleanQuestion,
                    messages = state.messages.filterNot { it.id == assistantId && it.text.isBlank() },
                  )
                }
              }
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          chatState.update { state ->
            state.copy(
              isStreaming = false,
              error = e.localizedMessage ?: "Failed to get response from AI assistant.",
              lastFailedQuestion = cleanQuestion,
              messages = state.messages.filterNot { it.id == assistantId && it.text.isBlank() },
            )
          }
        } finally {
          chatState.update { it.copy(isStreaming = false) }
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

  private fun persistCurrentProgress(onlyIfMoved: Boolean) {
    val activeYt = youTubePlayback.value
    if (activeYt != null) {
      val videoId = activeYt.videoItem.id
      val posMs = activeYt.currentPositionMs
      val durMs = activeYt.durationMs
      if (
        onlyIfMoved &&
          videoId == lastPersistedVideoId &&
          abs(posMs - lastPersistedPositionMs) < 500L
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
        abs(snapshot.positionMs - lastPersistedPositionMs) < 500L
    ) {
      return
    }
    lastPersistedVideoId = snapshot.videoId
    lastPersistedPositionMs = snapshot.positionMs
    viewModelScope.launch {
      savePlaybackProgressUseCase(snapshot.videoId, snapshot.positionMs, snapshot.durationMs)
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

  fun next() = playerManager.next()

  fun previous() = playerManager.previous()

  fun retry() {
    if (webPlayback.value != null) {
      retryWebPlayback()
      return
    }
    val activeVideo = playerManager.state.value.currentVideo ?: uiState.value.activeVideo
    val isNetworkStream = activeVideo?.sourceType == VideoSourceType.NETWORK_STREAM
    val isYouTubeStream = activeVideo != null && YouTubeUrlParser.isYouTubeUrl(activeVideo.uri)
    val needsReResolution =
      isNetworkStream &&
        (playerManager.currentPlayer?.mediaItemCount == 0 ||
          playerManager.state.value.playerError != null)
    val req = lastHomeRequest
    if (needsReResolution && req != null) {
      loadVideoForHome(
        request = req,
        forceReResolve = true,
        preferProxyFallback = isYouTubeStream,
        preferWebSniff = !isYouTubeStream,
      )
    } else {
      playerManager.retry()
    }
  }

  fun openWebPlayerFallback(explicitVideo: VideoItem? = null) {
    val video = explicitVideo ?: uiState.value.activeVideo ?: playerManager.state.value.currentVideo ?: return
    val parsed = YouTubeUrlParser.parse(video.uri)
    if (parsed != null) {
      openYouTubeWebFallback()
      return
    }
    val pageUrl = video.uri.trim().takeIf { it.startsWith("http", ignoreCase = true) } ?: return
    pollingJob?.cancel()
    playerManager.setUiActive(false)
    playerManager.releasePlayer()
    youTubePlayback.value = null
    webPlayback.value =
      WebVideoPlaybackState(
        videoItem = video,
        pageUrl = pageUrl,
        isBuffering = true,
        isReady = false,
        resolvedTitle = video.title,
      )
    hasHomeSession.value = true
    isLoadingSource.value = false
  }

  fun onWebVideoReady(title: String?) {
    val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }
    webPlayback.update { current ->
      current?.copy(
        isReady = true,
        isBuffering = false,
        errorMessage = null,
        resolvedTitle = cleanTitle ?: current.resolvedTitle,
      )
    }
  }

  fun onWebVideoError(message: String) {
    webPlayback.update { current ->
      current?.copy(
        isBuffering = false,
        errorMessage = message,
      )
    }
  }

  fun retryWebPlayback() {
    webPlayback.update { current ->
      current?.copy(
        isBuffering = true,
        isReady = false,
        errorMessage = null,
        reloadToken = current.reloadToken + 1,
      )
    }
  }

  fun retryNativeFromWebPlayer() {
    val activeWeb = webPlayback.value ?: return
    val vid = activeWeb.videoItem.id
    val req = lastHomeRequest ?: HomePlaybackRequest(videoId = vid)
    webPlayback.value = null
    autoRecoveredWebStreamIds.remove(vid)
    loadVideoForHome(
      request = req,
      forceReResolve = true,
      preferProxyFallback = false,
      preferWebSniff = true,
    )
  }

  fun openYouTubeWebFallback() {
    val video = uiState.value.activeVideo ?: playerManager.state.value.currentVideo ?: return
    val parsed = YouTubeUrlParser.parse(video.uri) ?: return
    pollingJob?.cancel()
    playerManager.setUiActive(false)
    playerManager.releasePlayer()
    webPlayback.value = null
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
    hasHomeSession.value = true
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

  fun setSurfaceMode(mode: VideoSurfaceMode) = playerManager.setSurfaceMode(mode, "home_user_or_sheet")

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
    val activeWeb = webPlayback.value
    if (activeWeb != null) {
      val nextFav = !activeWeb.videoItem.isFavorite
      webPlayback.update { current ->
        current?.copy(videoItem = current.videoItem.copy(isFavorite = nextFav))
      }
      viewModelScope.launch { toggleFavoriteUseCase(activeWeb.videoItem.id, nextFav) }
      return
    }
    val video = uiState.value.activeVideo ?: playerManager.state.value.currentVideo ?: return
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

  fun importExternalSubtitle(uri: Uri) {
    val videoId = playerManager.state.value.currentVideo?.id ?: return
    viewModelScope.launch {
      try {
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
            withContext(Dispatchers.Main.immediate) {
              playerManager.attachExternalSubtitle(
                videoId = videoId,
                attachment = attachment,
                parsedCues = parsed,
                autoSelect = true,
              )
            }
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
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        subtitleFeedbackMessage.value = e.localizedMessage ?: "Failed to load subtitle file."
      }
    }
  }

  fun dismissSubtitleFeedback() {
    subtitleFeedbackMessage.value = null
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
  }

  fun resetSubtitleDelay() = playerManager.setSubtitleDelayMs(0L)

  fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    viewModelScope.launch { settingsRepository.setSubtitleFontSize(fontSize) }
  }

  fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    viewModelScope.launch { settingsRepository.setSubtitleTextColor(textColor) }
  }

  fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    viewModelScope.launch { settingsRepository.setSubtitleBackgroundStyle(style) }
  }

  fun setAspectMode(mode: AspectResizeMode) = playerManager.setAspectMode(mode)

  override fun onCleared() {
    loadJob?.cancel()
    pollingJob?.cancel()
    geminiJob?.cancel()
    super.onCleared()
  }

  private data class CoreMediaSnapshot(
    val playback: PlayerPlaybackState,
    val settings: PlaybackSettings,
    val permissionLevel: MediaPermissionLevel,
    val isSyncing: Boolean,
    val allVideos: List<VideoItem>,
  )
}
