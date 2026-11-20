package com.example.ui.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoFilter
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.AddNetworkStreamUseCase
import com.example.domain.usecase.ImportLocalVideosUseCase
import com.example.domain.usecase.ObserveFilteredVideosUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaPermissionLevel
import com.example.utils.AppError
import com.example.utils.AppResult
import com.example.utils.defaultThrowableToAppError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LibraryUiState(
  val isLoading: Boolean = true,
  val error: AppError? = null,
  val videos: List<VideoItem> = emptyList(),
  val playlists: List<VideoPlaylist> = emptyList(),
  val searchQuery: String = "",
  val selectedFilter: VideoFilter = VideoFilter.ALL,
  val sortOption: VideoSortOption = VideoSortOption.DATE_ADDED_DESC,
  val layoutMode: LibraryLayoutMode = LibraryLayoutMode.GRID,
  val isImporting: Boolean = false,
  val isSyncingMediaStore: Boolean = false,
  val permissionLevel: MediaPermissionLevel = MediaPermissionLevel.DENIED,
  val totalLibraryCount: Int = 0,
  val totalFilteredCount: Int = 0,
  val hasMoreVideos: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel
@Inject
constructor(
  private val observeFilteredVideosUseCase: ObserveFilteredVideosUseCase,
  private val importLocalVideosUseCase: ImportLocalVideosUseCase,
  private val addNetworkStreamUseCase: AddNetworkStreamUseCase,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
  private val videoRepository: VideoRepository,
  private val playlistRepository: PlaylistRepository,
  private val settingsRepository: SettingsRepository,
  private val mediaLibrarySyncManager: MediaLibrarySyncManager,
) : ViewModel() {

  companion object {
    const val PAGE_SIZE = 24
  }

  private val searchQuery = MutableStateFlow("")
  private val selectedFilter = MutableStateFlow(VideoFilter.ALL)
  private val isImporting = MutableStateFlow(false)
  private val visibleLimit = MutableStateFlow(PAGE_SIZE)
  private val refreshTrigger = MutableStateFlow(0)

  private val persistentSortOption =
    settingsRepository.settings.map { it.defaultSortOption }

  private val filteredVideosFlow =
    combine(searchQuery, selectedFilter, persistentSortOption, refreshTrigger) {
        query,
        filter,
        sort,
        _ ->
        Triple(query, filter, sort)
      }
      .flatMapLatest { (query, filter, sort) ->
        observeFilteredVideosUseCase(query = query, filter = filter, sortOption = sort)
          .map<List<VideoItem>, Pair<List<VideoItem>, AppError?>> { it to null }
          .catch { emit(emptyList<VideoItem>() to defaultThrowableToAppError(it)) }
      }

  private val allVideosCountFlow =
    refreshTrigger.flatMapLatest {
      videoRepository
        .observeAllVideos()
        .map { it.size }
        .catch { emit(0) }
    }

  private val filterParamsFlow =
    combine(searchQuery, selectedFilter, isImporting, visibleLimit) { q, f, imp, lim ->
      FilterParams(q, f, imp, lim)
    }

  private val syncStateFlow =
    combine(mediaLibrarySyncManager.permissionLevel, mediaLibrarySyncManager.isSyncing) {
      level,
      syncing ->
      level to syncing
    }

  val uiState: StateFlow<LibraryUiState> =
    combine(
        filteredVideosFlow,
        allVideosCountFlow,
        playlistRepository.observePlaylists(),
        settingsRepository.settings,
        combine(filterParamsFlow, syncStateFlow) { params, sync -> params to sync },
      ) { (filtered, error), totalCount, playlists, settings, (params, syncState) ->
        val limit = params.visibleLimit.coerceAtLeast(PAGE_SIZE)
        val pagedVideos = if (filtered.size > limit) filtered.take(limit) else filtered
        LibraryUiState(
          isLoading = false,
          error = error,
          videos = pagedVideos,
          playlists = playlists,
          searchQuery = params.query,
          selectedFilter = params.filter,
          sortOption = settings.defaultSortOption,
          layoutMode = settings.libraryLayoutMode,
          isImporting = params.isImporting,
          isSyncingMediaStore = syncState.second,
          permissionLevel = syncState.first,
          totalLibraryCount = totalCount,
          totalFilteredCount = filtered.size,
          hasMoreVideos = filtered.size > pagedVideos.size,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue =
          LibraryUiState(permissionLevel = mediaLibrarySyncManager.permissionLevel.value),
      )

  fun onSearchQueryChange(query: String) {
    searchQuery.value = query
    visibleLimit.value = PAGE_SIZE
  }

  fun onFilterSelected(filter: VideoFilter) {
    selectedFilter.value = filter
    visibleLimit.value = PAGE_SIZE
  }

  fun onSortOptionSelected(option: VideoSortOption) {
    visibleLimit.value = PAGE_SIZE
    viewModelScope.launch { settingsRepository.setDefaultSortOption(option) }
  }

  fun loadNextPage() {
    val totalFiltered = uiState.value.totalFilteredCount
    if (visibleLimit.value < totalFiltered) {
      visibleLimit.value = (visibleLimit.value + PAGE_SIZE).coerceAtMost(totalFiltered)
    }
  }

  fun onPermissionsChanged() {
    viewModelScope.launch { mediaLibrarySyncManager.syncNowIfPermitted() }
  }

  fun retry() {
    refreshTrigger.value += 1
    onPermissionsChanged()
  }

  fun toggleLayoutMode() {
    val next =
      if (uiState.value.layoutMode == LibraryLayoutMode.GRID) LibraryLayoutMode.LIST
      else LibraryLayoutMode.GRID
    viewModelScope.launch { settingsRepository.setLibraryLayoutMode(next) }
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
      val result = playlistRepository.createPlaylist(name, "")
      if (result is AppResult.Success) {
        playlistRepository.addVideoToPlaylist(result.data, videoId)
      }
    }
  }

  private data class FilterParams(
    val query: String,
    val filter: VideoFilter,
    val isImporting: Boolean,
    val visibleLimit: Int,
  )
}
