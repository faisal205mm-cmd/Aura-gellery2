package com.example.domain.repository

import android.net.Uri
import com.example.domain.model.VideoItem
import com.example.utils.AppResult
import kotlinx.coroutines.flow.Flow

interface VideoRepository {
  fun observeAllVideos(): Flow<List<VideoItem>>

  fun observeVideoById(videoId: String): Flow<VideoItem?>

  suspend fun getVideoById(videoId: String): VideoItem?

  suspend fun syncMediaStoreLibrary(): AppResult<Int>

  suspend fun importLocalVideos(uris: List<Uri>, persistPermission: Boolean): AppResult<List<VideoItem>>

  suspend fun addNetworkStream(url: String, title: String?): AppResult<VideoItem>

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
