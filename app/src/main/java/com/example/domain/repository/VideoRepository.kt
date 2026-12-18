package com.example.domain.repository

import android.net.Uri
import com.example.domain.model.VideoItem
import com.example.utils.AppResult
import kotlinx.coroutines.flow.Flow

data class NetworkStreamSeed(
  val url: String,
  val title: String? = null,
  val folderName: String? = null,
  val durationMs: Long = 0L,
  val mimeType: String? = null,
)

interface VideoRepository {
  fun observeAllVideos(): Flow<List<VideoItem>>

  fun observeVideoById(videoId: String): Flow<VideoItem?>

  suspend fun getVideoById(videoId: String): VideoItem?

  suspend fun syncMediaStoreLibrary(): AppResult<Int>

  suspend fun importLocalVideos(uris: List<Uri>, persistPermission: Boolean): AppResult<List<VideoItem>>

  suspend fun addNetworkStream(url: String, title: String?): AppResult<VideoItem>

  suspend fun addNetworkStreamBatch(items: List<NetworkStreamSeed>): AppResult<List<VideoItem>> {
    val saved = mutableListOf<VideoItem>()
    for (seed in items) {
      when (val res = addNetworkStream(seed.url, seed.title)) {
        is AppResult.Success -> {
          val enriched =
            res.data.copy(
              folderName = seed.folderName?.takeIf { it.isNotBlank() } ?: res.data.folderName,
              durationMs = seed.durationMs.takeIf { it > 0L } ?: res.data.durationMs,
              mimeType = seed.mimeType?.takeIf { it.isNotBlank() } ?: res.data.mimeType,
            )
          updateNetworkStreamMetadata(
            videoId = enriched.id,
            title = enriched.title,
            folderName = enriched.folderName,
            durationMs = enriched.durationMs,
            mimeType = enriched.mimeType,
          )
          saved.add(enriched)
        }
        is AppResult.Error -> if (saved.isEmpty()) return res
      }
    }
    return AppResult.Success(saved)
  }

  suspend fun updateNetworkStreamMetadata(
    videoId: String,
    title: String?,
    folderName: String?,
    durationMs: Long,
    mimeType: String?,
  ): AppResult<Unit> {
    val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
    return if (cleanTitle != null) renameVideo(videoId, cleanTitle) else AppResult.Success(Unit)
  }

  suspend fun toggleFavorite(videoId: String, isFavorite: Boolean): AppResult<Unit>

  suspend fun updatePlaybackProgress(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
  ): AppResult<Unit>

  suspend fun renameVideo(videoId: String, newTitle: String): AppResult<Unit>

  suspend fun removeVideo(videoId: String): AppResult<Unit>

  suspend fun clearVideoHistory(videoId: String): AppResult<Unit>

  suspend fun clearWatchHistory(): AppResult<Unit>
}
