package com.example.ui.stream

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.VideoRepository
import com.example.player.ChannelFeedStore
import com.example.player.ChannelResolutionOutcome
import com.example.player.ChannelStreamResolver
import com.example.player.NetworkStreamUrlValidator
import com.example.player.StreamUrlValidationResult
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
              val firstVideo = feed.videos.firstOrNull()
              val firstVideoId =
                if (firstVideo != null) {
                  when (
                    val saved =
                      videoRepository.addNetworkStream(firstVideo.streamOrPageUrl, firstVideo.title)
                  ) {
                    is AppResult.Success -> saved.data.id
                    is AppResult.Error -> null
                  }
                } else {
                  null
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
              draft.update {
                it.copy(
                  isSubmitting = false,
                  inlineError = channelOutcome.reason,
                )
              }
              return@launch
            }
            ChannelResolutionOutcome.NotAChannel -> Unit
          }

          when (val result = videoRepository.addNetworkStream(validation.normalizedUrl, customTitle)) {
            is AppResult.Success -> {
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
}
