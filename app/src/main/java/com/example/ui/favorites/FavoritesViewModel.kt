package com.example.ui.favorites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.utils.AppError
import com.example.utils.AppResult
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

data class FavoritesUiState(
  val isLoading: Boolean = true,
  val error: AppError? = null,
  val favorites: List<VideoItem> = emptyList(),
  val playlists: List<VideoPlaylist> = emptyList(),
  val searchQuery: String = "",
  val sortOption: VideoSortOption = VideoSortOption.DATE_ADDED_DESC,
  val layoutMode: LibraryLayoutMode = LibraryLayoutMode.GRID,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FavoritesViewModel
@Inject
constructor(
  private val videoRepository: VideoRepository,
  private val playlistRepository: PlaylistRepository,
  private val settingsRepository: SettingsRepository,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
) : ViewModel() {

  private val searchQuery = MutableStateFlow("")
  private val refreshTrigger = MutableStateFlow(0)

  private val videosStream =
    refreshTrigger.flatMapLatest {
      videoRepository
        .observeAllVideos()
        .map<List<VideoItem>, Pair<List<VideoItem>, AppError?>> { it to null }
        .catch { emit(emptyList<VideoItem>() to defaultThrowableToAppError(it)) }
    }

  val uiState: StateFlow<FavoritesUiState> =
    combine(
        videosStream,
        playlistRepository.observePlaylists(),
        settingsRepository.settings,
        searchQuery,
      ) { (allVideos, error), playlists, settings, query ->
        val normalized = query.trim().lowercase()
        val sort = settings.defaultSortOption
        val favs =
          allVideos
            .filter { it.isFavorite }
            .filter {
              normalized.isEmpty() ||
                it.title.lowercase().contains(normalized) ||
                it.folderName.lowercase().contains(normalized)
            }
            .let { list ->
              when (sort) {
                VideoSortOption.DATE_ADDED_DESC -> list.sortedByDescending { it.dateAddedMs }
                VideoSortOption.TITLE_ASC -> list.sortedBy { it.title.lowercase() }
                VideoSortOption.DURATION_DESC -> list.sortedByDescending { it.durationMs }
                VideoSortOption.SIZE_DESC -> list.sortedByDescending { it.sizeBytes }
              }
            }

        FavoritesUiState(
          isLoading = false,
          error = error,
          favorites = favs,
          playlists = playlists,
          searchQuery = query,
          sortOption = sort,
          layoutMode = settings.libraryLayoutMode,
        )
      }
      .flowOn(Dispatchers.Default)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FavoritesUiState(),
      )

  fun onSearchQueryChange(query: String) {
    searchQuery.value = query
  }

  fun onSortSelected(option: VideoSortOption) {
    viewModelScope.launch { settingsRepository.setDefaultSortOption(option) }
  }

  fun toggleLayoutMode() {
    val next =
      if (uiState.value.layoutMode == LibraryLayoutMode.GRID) LibraryLayoutMode.LIST
      else LibraryLayoutMode.GRID
    viewModelScope.launch { settingsRepository.setLibraryLayoutMode(next) }
  }

  fun retry() {
    refreshTrigger.value += 1
  }

  fun toggleFavorite(video: VideoItem) {
    viewModelScope.launch { toggleFavoriteUseCase(video.id, !video.isFavorite) }
  }

  fun renameVideo(videoId: String, newTitle: String) {
    viewModelScope.launch { videoRepository.renameVideo(videoId, newTitle) }
  }

  fun removeVideo(videoId: String) {
    viewModelScope.launch { videoRepository.removeVideo(videoId) }
  }

  fun addVideoToPlaylist(playlistId: Long, videoId: String) {
    viewModelScope.launch { playlistRepository.addVideoToPlaylist(playlistId, videoId) }
  }

  fun createPlaylistAndAddVideo(name: String, videoId: String) {
    viewModelScope.launch {
      val res = playlistRepository.createPlaylist(name, "")
      if (res is AppResult.Success) {
        playlistRepository.addVideoToPlaylist(res.data, videoId)
      }
    }
  }
}
