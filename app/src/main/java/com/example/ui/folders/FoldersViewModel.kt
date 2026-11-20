package com.example.ui.folders

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.FolderPreference
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoFolder
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.FolderPreferenceRepository
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.AddNetworkStreamUseCase
import com.example.domain.usecase.ImportLocalVideosUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaPermissionLevel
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

data class FoldersUiState(
  val isLoading: Boolean = true,
  val isSyncingMediaStore: Boolean = false,
  val permissionLevel: MediaPermissionLevel = MediaPermissionLevel.DENIED,
  val error: AppError? = null,
  val folders: List<VideoFolder> = emptyList(),
  val allFoldersUnfiltered: List<VideoFolder> = emptyList(),
  val hiddenFolderCount: Int = 0,
  val showHiddenFolders: Boolean = false,
  val searchQuery: String = "",
  val layoutMode: LibraryLayoutMode = LibraryLayoutMode.GRID,
  val defaultSortOption: VideoSortOption = VideoSortOption.DATE_ADDED_DESC,
  val isImporting: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FoldersViewModel
@Inject
constructor(
  private val videoRepository: VideoRepository,
  private val playlistRepository: PlaylistRepository,
  private val folderPreferenceRepository: FolderPreferenceRepository,
  private val settingsRepository: SettingsRepository,
  private val mediaLibrarySyncManager: MediaLibrarySyncManager,
  private val importLocalVideosUseCase: ImportLocalVideosUseCase,
  private val addNetworkStreamUseCase: AddNetworkStreamUseCase,
  private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
) : ViewModel() {

  private val searchQuery = MutableStateFlow("")
  private val showHiddenFolders = MutableStateFlow(false)
  private val isImporting = MutableStateFlow(false)
  private val refreshTrigger = MutableStateFlow(0)

  private val videosStream =
    refreshTrigger.flatMapLatest {
      videoRepository
        .observeAllVideos()
        .map<List<VideoItem>, Pair<List<VideoItem>, AppError?>> { it to null }
        .catch { emit(emptyList<VideoItem>() to defaultThrowableToAppError(it)) }
    }

  private val folderPreferencesFlow =
    folderPreferenceRepository.observeAllPreferences().catch { emit(emptyList()) }

  val playlists =
    playlistRepository.observePlaylists().stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = emptyList(),
    )

  private val viewParamsFlow =
    combine(searchQuery, showHiddenFolders, isImporting) { q, showHidden, importing ->
      Triple(q, showHidden, importing)
    }

  private val syncStateFlow =
    combine(mediaLibrarySyncManager.permissionLevel, mediaLibrarySyncManager.isSyncing) {
      perm,
      sync ->
      perm to sync
    }

  val uiState: StateFlow<FoldersUiState> =
    combine(
        videosStream,
        folderPreferencesFlow,
        settingsRepository.settings,
        viewParamsFlow,
        syncStateFlow,
      ) { (videos, error), folderPrefs, settings, (query, showHidden, importing), (perm, syncing) ->
        val prefsMap: Map<String, FolderPreference> = folderPrefs.associateBy { it.folderName }
        val normalized = query.trim().lowercase()

        val allBuiltFolders =
          videos
            .groupBy { it.folderName.ifBlank { "Local Media" } }
            .map { (folderName, items) ->
              val pref = prefsMap[folderName]
              val effectiveSort = pref?.sortOption ?: settings.defaultSortOption
              val sortedItems = sortFolderVideos(items, effectiveSort)
              VideoFolder(
                name = folderName,
                videos = sortedItems,
                totalSizeBytes = sortedItems.sumOf { it.sizeBytes.coerceAtLeast(0L) },
                totalDurationMs = sortedItems.sumOf { it.durationMs.coerceAtLeast(0L) },
                isPinned = pref?.isPinned == true,
                isHidden = pref?.isHidden == true,
                sortOptionOverride = pref?.sortOption,
                layoutModeOverride = pref?.layoutMode,
              )
            }
            .sortedWith(
              compareByDescending<VideoFolder> { it.isPinned }
                .thenByDescending { it.videoCount }
                .thenBy { it.name.lowercase() }
            )

        val hiddenCount = allBuiltFolders.count { it.isHidden }
        val visibleFolders =
          allBuiltFolders
            .filter { showHidden || !it.isHidden }
            .filter { normalized.isEmpty() || it.name.lowercase().contains(normalized) }

        FoldersUiState(
          isLoading = false,
          isSyncingMediaStore = syncing,
          permissionLevel = perm,
          error = error,
          folders = visibleFolders,
          allFoldersUnfiltered = allBuiltFolders,
          hiddenFolderCount = hiddenCount,
          showHiddenFolders = showHidden,
          searchQuery = query,
          layoutMode = settings.libraryLayoutMode,
          defaultSortOption = settings.defaultSortOption,
          isImporting = importing,
        )
      }
      .flowOn(Dispatchers.Default)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FoldersUiState(),
      )

  private fun sortFolderVideos(
    items: List<VideoItem>,
    sortOption: VideoSortOption,
  ): List<VideoItem> =
    when (sortOption) {
      VideoSortOption.DATE_ADDED_DESC -> items.sortedByDescending { it.dateAddedMs }
      VideoSortOption.TITLE_ASC -> items.sortedBy { it.title.lowercase() }
      VideoSortOption.DURATION_DESC -> items.sortedByDescending { it.durationMs }
      VideoSortOption.SIZE_DESC -> items.sortedByDescending { it.sizeBytes }
    }

  fun onSearchQueryChange(query: String) {
    searchQuery.value = query
  }

  fun toggleShowHiddenFolders() {
    showHiddenFolders.value = !showHiddenFolders.value
  }

  fun toggleFolderPinned(folderName: String, currentlyPinned: Boolean) {
    viewModelScope.launch {
      folderPreferenceRepository.setPinned(folderName, !currentlyPinned)
    }
  }

  fun setFolderHidden(folderName: String, hidden: Boolean) {
    viewModelScope.launch {
      folderPreferenceRepository.setHidden(folderName, hidden)
    }
  }

  fun setFolderSortOption(folderName: String, sortOption: VideoSortOption?) {
    viewModelScope.launch {
      folderPreferenceRepository.setSortOption(folderName, sortOption)
    }
  }

  fun toggleFolderLayoutMode(folderName: String, currentEffectiveMode: LibraryLayoutMode) {
    val next =
      if (currentEffectiveMode == LibraryLayoutMode.GRID) LibraryLayoutMode.LIST
      else LibraryLayoutMode.GRID
    viewModelScope.launch {
      folderPreferenceRepository.setLayoutMode(folderName, next)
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
}
