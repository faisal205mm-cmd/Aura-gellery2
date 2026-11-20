package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.database.entity.PlaylistEntity
import com.example.database.entity.PlaylistVideoCrossRef
import com.example.database.entity.PlaylistWithVideos
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {

  @Transaction
  @Query("SELECT * FROM playlists ORDER BY createdAtMs DESC")
  fun observePlaylistsWithVideos(): Flow<List<PlaylistWithVideos>>

  @Transaction
  @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
  fun observePlaylistWithVideos(playlistId: Long): Flow<PlaylistWithVideos?>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPlaylist(playlist: PlaylistEntity): Long

  @Query("UPDATE playlists SET name = :name, description = :description WHERE id = :playlistId")
  suspend fun updatePlaylist(playlistId: Long, name: String, description: String)

  @Query("DELETE FROM playlists WHERE id = :playlistId")
  suspend fun deletePlaylist(playlistId: Long)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertCrossRef(crossRef: PlaylistVideoCrossRef)

  @Query(
    "DELETE FROM playlist_video_cross_ref WHERE playlistId = :playlistId AND videoId = :videoId"
  )
  suspend fun deleteCrossRef(playlistId: Long, videoId: String)
}
