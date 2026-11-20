package com.example.domain.repository

import com.example.domain.model.VideoPlaylist
import com.example.utils.AppResult
import kotlinx.coroutines.flow.Flow

interface PlaylistRepository {
  fun observePlaylists(): Flow<List<VideoPlaylist>>

  fun observePlaylistById(playlistId: Long): Flow<VideoPlaylist?>

  suspend fun createPlaylist(name: String, description: String): AppResult<Long>

  suspend fun renamePlaylist(playlistId: Long, name: String, description: String): AppResult<Unit>

  suspend fun deletePlaylist(playlistId: Long): AppResult<Unit>

  suspend fun addVideoToPlaylist(playlistId: Long, videoId: String): AppResult<Unit>

  suspend fun removeVideoFromPlaylist(playlistId: Long, videoId: String): AppResult<Unit>
}
