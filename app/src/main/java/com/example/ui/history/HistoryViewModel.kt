package com.example.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.VideoItem
import com.example.domain.repository.VideoRepository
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

data class HistoryUiState(
  val isLoading: Boolean = true,
  val error: AppError? = null,
  val historyItems: List<VideoItem> = emptyList(),
  val searchQuery: String = "",
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HistoryViewModel
@Inject
constructor(
  private val videoRepository: VideoRepository,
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

  val uiState: StateFlow<HistoryUiState> =
    combine(videosStream, searchQuery) { (videos, error), query ->
        val normalized = query.trim().lowercase()
        val history =
          videos
            .filter { it.lastPlayedAtMs != null }
            .sortedByDescending { it.lastPlayedAtMs ?: 0L }
            .filter {
              normalized.isEmpty() ||
                it.title.lowercase().contains(normalized) ||
                it.folderName.lowercase().contains(normalized)
            }
        HistoryUiState(
          isLoading = false,
          error = error,
          historyItems = history,
          searchQuery = query,
        )
      }
      .flowOn(Dispatchers.Default)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryUiState(),
      )

  fun onSearchQueryChange(query: String) {
    searchQuery.value = query
  }

  fun retry() {
    refreshTrigger.value += 1
  }

  fun removeFromHistory(videoId: String) {
    viewModelScope.launch { videoRepository.clearVideoHistory(videoId) }
  }

  fun clearAllHistory() {
    viewModelScope.launch { videoRepository.clearWatchHistory() }
  }
}
