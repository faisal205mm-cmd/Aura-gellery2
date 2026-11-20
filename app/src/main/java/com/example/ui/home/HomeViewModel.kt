package com.example.ui.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.VideoItem
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.AddNetworkStreamUseCase
import com.example.domain.usecase.ImportLocalVideosUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaPermissionLevel
import com.example.utils.AppError
import com.example.utils.defaultThrowableToAppError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
  val isLoading: Boolean = true,
  val isSyncingMediaStore: Boolean = false,
  val permissionLevel: MediaPermissionLevel = MediaPermissionLevel.DENIED,
  val error: AppError? = null,
  val searchQuery: String = "",
  val searchResults: List<VideoItem> = emptyList(),
  val continueWatching: VideoItem? = null,
  val recentlyPlayed: List<VideoItem> = emptyList(),
  val recentlyAdded: List<VideoItem> = emptyList(),
  val favoriteVideos: List<VideoItem> = emptyList(),
  val totalVideoCount: Int = 0,
  val isImporting: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel
@Inject
constructor(
  private val videoRepository: VideoRepository,
  private val mediaLibrarySyncManager: MediaLibrarySyncManager,
  private val importLocalVideosUseCase: ImportLocalVideosUseCase,
  private val addNetworkStreamUseCase: AddNetworkStreamUseCase,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
) : ViewModel() {

  private val searchQuery = MutableStateFlow("")
  private val isImporting = MutableStateFlow(false)
  private val refreshTrigger = MutableStateFlow(0)

  private val videosStream =
    refreshTrigger.flatMapLatest {
      videoRepository
        .observeAllVideos()
        .map<List<VideoItem>, Pair<List<VideoItem>, AppError?>> { it to null }
        .catch { emit(emptyList<VideoItem>() to defaultThrowableToAppError(it)) }
    }

  val uiState: StateFlow<HomeUiState> =
    combine(
        videosStream,
        searchQuery,
        isImporting,
        mediaLibrarySyncManager.permissionLevel,
        mediaLibrarySyncManager.isSyncing,
      ) { (allVideos, error), query, importing, permissionLevel, syncing ->
        val normalizedQuery = query.trim().lowercase()
        val searchResults =
          if (normalizedQuery.isEmpty()) emptyList()
          else
            allVideos
              .filter {
                it.title.lowercase().contains(normalizedQuery) ||
                  it.folderName.lowercase().contains(normalizedQuery)
              }
              .take(24)

        val recentlyPlayed =
          allVideos
            .filter { it.lastPlayedAtMs != null }
            .sortedByDescending { it.lastPlayedAtMs ?: 0L }
            .take(12)

        val continueWatching =
          recentlyPlayed.firstOrNull { video ->
            video.lastPlayedPositionMs > 1_500L &&
              (video.durationMs <= 0L || video.lastPlayedPositionMs < video.durationMs - 2_000L)
          } ?: recentlyPlayed.firstOrNull()

        val recentlyAdded = allVideos.sortedByDescending { it.dateAddedMs }.take(12)
        val favoriteVideos =
          allVideos.filter { it.isFavorite }.sortedByDescending { it.dateAddedMs }.take(12)

        HomeUiState(
          isLoading = false,
          isSyncingMediaStore = syncing,
          permissionLevel = permissionLevel,
          error = error,
          searchQuery = query,
          searchResults = searchResults,
          continueWatching = continueWatching,
          recentlyPlayed = recentlyPlayed,
          recentlyAdded = recentlyAdded,
          favoriteVideos = favoriteVideos,
          totalVideoCount = allVideos.size,
          isImporting = importing,
        )
      }
      .flowOn(Dispatchers.Default)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
      )

  fun onSearchQueryChange(query: String) {
    searchQuery.value = query
  }

  fun onPermissionsChanged() {
    viewModelScope.launch { mediaLibrarySyncManager.syncNowIfPermitted() }
  }

  fun retry() {
    refreshTrigger.value += 1
    onPermissionsChanged()
  }

  fun importVideos(uris: List<Uri>, persistPermission: Boolean) {
    if (uris.isEmpty()) return
    viewModelScope.launch {
      isImporting.value = true
      try {
        importLocalVideosUseCase(uris, persistPermission)
      } finally {
        isImporting.value = false
      }
    }
  }

  fun addNetworkStream(url: String, title: String?) {
    viewModelScope.launch {
      isImporting.value = true
      try {
        addNetworkStreamUseCase(url, title)
      } finally {
        isImporting.value = false
      }
    }
  }

  fun toggleFavorite(video: VideoItem) {
    viewModelScope.launch { toggleFavoriteUseCase(video.id, !video.isFavorite) }
  }
}
