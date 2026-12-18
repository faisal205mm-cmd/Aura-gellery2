package com.example.ui.stream

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.NetworkStreamSeed
import com.example.domain.repository.VideoRepository
import com.example.player.ChannelFeedStore
import com.example.player.ChannelResolutionOutcome
import com.example.player.ChannelStreamResolver
import com.example.player.NetworkStreamResolver
import com.example.player.NetworkStreamUrlValidator
import com.example.player.StreamUrlValidationResult
import com.example.player.YouTubeUrlParser
import com.example.utils.AppResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class NetworkStreamUiState(
  val urlInput: String = "",
  val titleInput: String = "",
  val useSoftwareDecoder: Boolean = true,
  val validation: StreamUrlValidationResult? = null,
  val inlineError: String? = null,
  val isSubmitting: Boolean = false,
  val recentStreams: List<VideoItem> = emptyList(),
)

@HiltViewModel
class NetworkStreamViewModel
@Inject
constructor(
  private val videoRepository: VideoRepository,
  private val channelFeedStore: ChannelFeedStore = ChannelFeedStore(),
) : ViewModel() {

  private data class DraftState(
    val urlInput: String = "",
    val titleInput: String = "",
    val useSoftwareDecoder: Boolean = true,
    val inlineError: String? = null,
    val isSubmitting: Boolean = false,
  )

  private val draft = MutableStateFlow(DraftState())

  private val recentStreamsFlow =
    videoRepository.observeAllVideos().map { videos ->
      videos
        .filter { it.sourceType == VideoSourceType.NETWORK_STREAM }
        .sortedWith(
          compareByDescending<VideoItem> { it.lastPlayedAtMs != null }
            .thenByDescending { it.lastPlayedAtMs ?: 0L }
            .thenByDescending { it.dateAddedMs }
        )
    }

  val uiState: StateFlow<NetworkStreamUiState> =
    combine(draft, recentStreamsFlow) { form, streams ->
      val liveValidation =
        if (form.urlInput.isBlank()) null
        else NetworkStreamUrlValidator.validate(form.urlInput)
      NetworkStreamUiState(
        urlInput = form.urlInput,
        titleInput = form.titleInput,
        useSoftwareDecoder = form.useSoftwareDecoder,
        validation = liveValidation,
        inlineError = form.inlineError,
        isSubmitting = form.isSubmitting,
        recentStreams = streams,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = NetworkStreamUiState(),
    )

  fun onUrlChanged(value: String) {
    draft.update { it.copy(urlInput = value, inlineError = null) }
  }

  fun onTitleChanged(value: String) {
    draft.update { it.copy(titleInput = value) }
  }

  fun onUseSoftwareDecoderChanged(enabled: Boolean) {
    draft.update { it.copy(useSoftwareDecoder = enabled) }
  }

  fun clearUrl() {
    draft.update { it.copy(urlInput = "", inlineError = null) }
  }

  fun submitAndPlay(onStreamReady: (videoId: String) -> Unit) {
    submitUrl(onStreamReady = onStreamReady, onChannelReady = {})
  }

  fun submitUrl(
    onStreamReady: (videoId: String) -> Unit,
    onChannelReady: (channelId: String) -> Unit,
    onChannelFirstVideoReady: (videoId: String) -> Unit = {},
  ) {
    val snapshot = draft.value
    when (val validation = NetworkStreamUrlValidator.validate(snapshot.urlInput)) {
      is StreamUrlValidationResult.Invalid -> {
        draft.update { it.copy(inlineError = validation.reason) }
      }
      is StreamUrlValidationResult.Valid -> {
        if (snapshot.isSubmitting) return
        viewModelScope.launch {
          draft.update { it.copy(isSubmitting = true, inlineError = null) }
          val customTitle = snapshot.titleInput.trim().takeIf { it.isNotEmpty() }

          when (
            val channelOutcome =
              ChannelStreamResolver.resolveChannelOrPlaylist(validation.normalizedUrl, customTitle)
          ) {
            is ChannelResolutionOutcome.ChannelFound -> {
              val feed = channelOutcome.feed
              val channelFolderLabel =
                if (feed.sourceHost.contains("youtube", ignoreCase = true)) {
                  "YouTube • ${feed.channelTitle}"
                } else {
                  feed.channelTitle
                }
              val seeds =
                feed.videos.map { item ->
                  NetworkStreamSeed(
                    url = item.streamOrPageUrl,
                    title = item.title,
                    folderName = channelFolderLabel,
                    durationMs = item.durationMs,
                  )
                }
              val firstVideoId =
                when (val savedBatch = videoRepository.addNetworkStreamBatch(seeds)) {
                  is AppResult.Success -> savedBatch.data.firstOrNull()?.id
                  is AppResult.Error -> null
                }
              channelFeedStore.setChannelFeed(feed)
              draft.value = DraftState(useSoftwareDecoder = snapshot.useSoftwareDecoder)
              if (firstVideoId != null) {
                onChannelFirstVideoReady(firstVideoId)
              }
              onChannelReady(feed.channelId)
              return@launch
            }
            is ChannelResolutionOutcome.Failed -> {
              val looksLikeChannelOrPlaylist =
                YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl(validation.normalizedUrl) ||
                  CHANNEL_OR_PLAYLIST_PATH_REGEX.containsMatchIn(validation.normalizedUrl)
              if (looksLikeChannelOrPlaylist) {
                draft.update {
                  it.copy(
                    isSubmitting = false,
                    inlineError = channelOutcome.reason,
                  )
                }
                return@launch
              }
            }
            ChannelResolutionOutcome.NotAChannel -> Unit
          }

          val shouldPreResolve =
            YouTubeUrlParser.parse(validation.normalizedUrl) != null ||
              !NetworkStreamResolver.hasDirectMediaExtension(validation.normalizedUrl) ||
              NetworkStreamResolver.resolverOverrideForTest != null
          val preResolved =
            if (shouldPreResolve) {
              withTimeoutOrNull(7_000L) {
                runCatching { NetworkStreamResolver.resolve(validation.normalizedUrl) }.getOrNull()
              }?.takeIf { it.resolutionError == null }
            } else {
              null
            }
          val resolvedTitleForDb =
            customTitle ?: preResolved?.resolvedTitle?.trim()?.takeIf { it.isNotBlank() }

          when (
            val result =
              videoRepository.addNetworkStream(validation.normalizedUrl, resolvedTitleForDb)
          ) {
            is AppResult.Success -> {
              if (preResolved != null) {
                val isFacebookUrl =
                  com.example.player.FacebookStreamResolver.isFacebookUrl(validation.normalizedUrl)
                val folderForDb =
                  when {
                    YouTubeUrlParser.parse(validation.normalizedUrl) != null && !preResolved.resolvedAuthor.isNullOrBlank() ->
                      "YouTube • ${preResolved.resolvedAuthor}"
                    isFacebookUrl && !preResolved.resolvedAuthor.isNullOrBlank() ->
                      "Facebook • ${preResolved.resolvedAuthor}"
                    else -> preResolved.resolvedAuthor?.trim()?.takeIf { it.isNotBlank() }
                  }
                videoRepository.updateNetworkStreamMetadata(
                  videoId = result.data.id,
                  title = resolvedTitleForDb,
                  folderName = folderForDb,
                  durationMs = preResolved.resolvedDurationMs,
                  mimeType = preResolved.containerMimeType ?: preResolved.media3MimeType,
                )
              }
              draft.value = DraftState(useSoftwareDecoder = snapshot.useSoftwareDecoder)
              onStreamReady(result.data.id)
            }
            is AppResult.Error -> {
              draft.update {
                it.copy(
                  isSubmitting = false,
                  inlineError = result.error.message,
                )
              }
            }
          }
        }
      }
    }
  }

  fun removeStream(videoId: String) {
    viewModelScope.launch { videoRepository.removeVideo(videoId) }
  }

  private companion object {
    val CHANNEL_OR_PLAYLIST_PATH_REGEX =
      Regex(
        """(?i)(?:/(?:channel|channels|playlist|playlists|user|users|video-channels|accounts|c|a)/|/@[^/?#]+|[?&]list=)""",
      )
  }
}
