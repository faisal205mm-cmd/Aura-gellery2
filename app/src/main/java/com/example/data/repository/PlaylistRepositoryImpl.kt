package com.example.data.repository

import com.example.data.mapper.toDomain
import com.example.database.dao.PlaylistDao
import com.example.database.entity.PlaylistEntity
import com.example.database.entity.PlaylistVideoCrossRef
import com.example.domain.model.VideoPlaylist
import com.example.domain.repository.PlaylistRepository
import com.example.utils.AppError
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import com.example.utils.IoDispatcher
import com.example.utils.safeCall
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class PlaylistRepositoryImpl
@Inject
constructor(
  private val playlistDao: PlaylistDao,
  private val errorHandler: ErrorHandler,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PlaylistRepository {

  override fun observePlaylists(): Flow<List<VideoPlaylist>> =
    playlistDao.observePlaylistsWithVideos().map { list -> list.map { it.toDomain() } }

  override fun observePlaylistById(playlistId: Long): Flow<VideoPlaylist?> =
    playlistDao.observePlaylistWithVideos(playlistId).map { it?.toDomain() }

  override suspend fun createPlaylist(name: String, description: String): AppResult<Long> {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) {
      val err = AppError.Validation("Playlist name cannot be empty.")
      errorHandler.report(err)
      return AppResult.Error(err)
    }
    val result =
      withContext(ioDispatcher) {
        safeCall {
          playlistDao.insertPlaylist(
            PlaylistEntity(name = cleanName, description = description.trim())
          )
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun renamePlaylist(
    playlistId: Long,
    name: String,
    description: String,
  ): AppResult<Unit> {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) {
      val err = AppError.Validation("Playlist name cannot be empty.")
      errorHandler.report(err)
      return AppResult.Error(err)
    }
    val result =
      withContext(ioDispatcher) {
        safeCall { playlistDao.updatePlaylist(playlistId, cleanName, description.trim()) }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun deletePlaylist(playlistId: Long): AppResult<Unit> {
    val result = withContext(ioDispatcher) { safeCall { playlistDao.deletePlaylist(playlistId) } }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun addVideoToPlaylist(playlistId: Long, videoId: String): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          playlistDao.insertCrossRef(PlaylistVideoCrossRef(playlistId = playlistId, videoId = videoId))
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun removeVideoFromPlaylist(playlistId: Long, videoId: String): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall { playlistDao.deleteCrossRef(playlistId = playlistId, videoId = videoId) }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }
}
