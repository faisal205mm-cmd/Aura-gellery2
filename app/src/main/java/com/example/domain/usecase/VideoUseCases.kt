package com.example.domain.usecase

import android.net.Uri
import com.example.domain.model.VideoFilter
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.VideoRepository
import com.example.utils.AppResult
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class ObserveFilteredVideosUseCase @Inject constructor(
  private val videoRepository: VideoRepository
) {
  operator fun invoke(
    query: String,
    filter: VideoFilter,
    sortOption: VideoSortOption,
  ): Flow<List<VideoItem>> {
    return videoRepository.observeAllVideos().map { videos ->
      val normalizedQuery = query.trim().lowercase()
      val filtered =
        videos.filter { video ->
          val matchesQuery =
            normalizedQuery.isEmpty() ||
              video.title.lowercase().contains(normalizedQuery) ||
              video.folderName.lowercase().contains(normalizedQuery)
          val matchesFilter =
            when (filter) {
              VideoFilter.ALL -> true
              VideoFilter.FAVORITES -> video.isFavorite
              VideoFilter.RECENT -> video.lastPlayedAtMs != null
              VideoFilter.STREAMS -> video.sourceType == VideoSourceType.NETWORK_STREAM
            }
          matchesQuery && matchesFilter
        }
      when (sortOption) {
        VideoSortOption.DATE_ADDED_DESC -> filtered.sortedByDescending { it.dateAddedMs }
        VideoSortOption.TITLE_ASC -> filtered.sortedBy { it.title.lowercase() }
        VideoSortOption.DURATION_DESC -> filtered.sortedByDescending { it.durationMs }
        VideoSortOption.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
      }
    }.flowOn(Dispatchers.Default)
  }
}

class ImportLocalVideosUseCase @Inject constructor(
  private val videoRepository: VideoRepository
) {
  suspend operator fun invoke(
    uris: List<Uri>,
    persistPermission: Boolean,
  ): AppResult<List<VideoItem>> = videoRepository.importLocalVideos(uris, persistPermission)
}

class AddNetworkStreamUseCase @Inject constructor(
  private val videoRepository: VideoRepository
) {
  suspend operator fun invoke(url: String, title: String?): AppResult<VideoItem> =
    videoRepository.addNetworkStream(url, title)
}

class ToggleFavoriteUseCase @Inject constructor(
  private val videoRepository: VideoRepository
) {
  suspend operator fun invoke(videoId: String, isFavorite: Boolean): AppResult<Unit> =
    videoRepository.toggleFavorite(videoId, isFavorite)
}

class SavePlaybackProgressUseCase @Inject constructor(
  private val videoRepository: VideoRepository
) {
  suspend operator fun invoke(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
  ): AppResult<Unit> = videoRepository.updatePlaybackProgress(videoId, positionMs, durationMs)
}
