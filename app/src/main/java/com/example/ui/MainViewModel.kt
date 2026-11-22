package com.example.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.PlaybackSettings
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.ImportLocalVideosUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.player.AuraPlayerManager
import com.example.utils.AppResult
import com.example.utils.ErrorEvent
import com.example.utils.ErrorHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomePlaybackRequest(
  val videoId: String,
  val folderName: String? = null,
  val playlistId: Long? = null,
  val requestId: Long = System.nanoTime(),
)

@HiltViewModel
class MainViewModel
@Inject
constructor(
  settingsRepository: SettingsRepository,
  val errorHandler: ErrorHandler,
  val playerManager: AuraPlayerManager,
  private val importLocalVideosUseCase: ImportLocalVideosUseCase,
  private val mediaLibrarySyncManager: MediaLibrarySyncManager,
) : ViewModel() {

  val settings: StateFlow<PlaybackSettings> =
    settingsRepository.settings.stateIn(
      scope = viewModelScope,
      started = SharingStarted.Eagerly,
      initialValue = PlaybackSettings(),
    )

  val errorEvents: SharedFlow<ErrorEvent> = errorHandler.errors

  private val _externalVideoOpen = MutableSharedFlow<String>(extraBufferCapacity = 4)
  val externalVideoOpen: SharedFlow<String> = _externalVideoOpen.asSharedFlow()

  private val _homePlaybackRequest = MutableStateFlow<HomePlaybackRequest?>(null)
  val homePlaybackRequest: StateFlow<HomePlaybackRequest?> = _homePlaybackRequest.asStateFlow()

  init {
    viewModelScope.launch { mediaLibrarySyncManager.syncNowIfPermitted() }
    viewModelScope.launch { mediaLibrarySyncManager.observeAndSyncChanges() }
  }

  fun onAppResumed() {
    viewModelScope.launch { mediaLibrarySyncManager.syncNowIfPermitted() }
  }

  fun syncMediaAfterPermissionGrant() {
    viewModelScope.launch {
      try {
        mediaLibrarySyncManager.syncNowIfPermitted(force = true)
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (e: Exception) {
        errorHandler.reportThrowable(
          throwable = e,
          fallbackMessage = "Failed to scan videos from device storage.",
          onRetry = { syncMediaAfterPermissionGrant() },
        )
      }
    }
  }

  fun openVideoOnHome(
    videoId: String,
    folderName: String? = null,
    playlistId: Long? = null,
  ) {
    _homePlaybackRequest.value =
      HomePlaybackRequest(
        videoId = videoId,
        folderName = folderName,
        playlistId = playlistId,
      )
  }

  fun clearHomePlaybackRequest() {
    _homePlaybackRequest.value = null
  }

  fun isAnyPlaybackActive(): Boolean =
    playerManager.state.value.isPlaying || playerManager.currentPlayer?.playWhenReady == true

  fun handleExternalVideoUri(uri: Uri) {
    viewModelScope.launch {
      when (val result = importLocalVideosUseCase(listOf(uri), persistPermission = false)) {
        is AppResult.Success -> {
          result.data.firstOrNull()?.let { imported -> _externalVideoOpen.tryEmit(imported.id) }
            ?: errorHandler.report(
              com.example.utils.AppError.MediaAccess("Could not open the selected video file.")
            )
        }
        is AppResult.Error -> {
          errorHandler.report(result.error)
        }
      }
    }
  }

  fun openActivePlaybackSession() {
    val activeVideoId = playerManager.state.value.currentVideo?.id ?: return
    _externalVideoOpen.tryEmit(activeVideoId)
  }

  fun onBackgroundedWithoutPip() {
    if (!settings.value.backgroundAudioPlayback) {
      playerManager.pause()
    }
  }

  fun releasePlayerOnExit() {
    val keepBackgroundAudio =
      settings.value.backgroundAudioPlayback &&
        (playerManager.state.value.isPlaying || playerManager.currentPlayer?.playWhenReady == true) &&
        !playerManager.isUiActive
    if (!keepBackgroundAudio) {
      playerManager.releasePlayer()
    }
  }
}
