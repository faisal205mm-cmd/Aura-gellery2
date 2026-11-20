package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.database.entity.VideoEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoDao {

  @Query("SELECT * FROM videos ORDER BY dateAddedMs DESC")
  fun observeAllVideos(): Flow<List<VideoEntity>>

  @Query("SELECT * FROM videos WHERE id = :videoId LIMIT 1")
  fun observeVideoById(videoId: String): Flow<VideoEntity?>

  @Query("SELECT * FROM videos WHERE id = :videoId LIMIT 1")
  suspend fun getVideoById(videoId: String): VideoEntity?

  @Query("SELECT * FROM videos WHERE uri = :uri LIMIT 1")
  suspend fun getVideoByUri(uri: String): VideoEntity?

  @Query("SELECT * FROM videos WHERE sourceType = 'MEDIASTORE'")
  suspend fun getAllMediaStoreVideos(): List<VideoEntity>

  @Query("SELECT COUNT(*) FROM videos")
  suspend fun getVideoCount(): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertVideos(videos: List<VideoEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertVideo(video: VideoEntity)

  @Query("UPDATE videos SET isFavorite = :isFavorite WHERE id = :videoId")
  suspend fun updateFavorite(videoId: String, isFavorite: Boolean)

  @Query(
    "UPDATE videos SET lastPlayedPositionMs = :positionMs, durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END, lastPlayedAtMs = :playedAtMs WHERE id = :videoId"
  )
  suspend fun updatePlaybackProgress(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
    playedAtMs: Long,
  )

  @Query("UPDATE videos SET title = :newTitle WHERE id = :videoId")
  suspend fun renameVideo(videoId: String, newTitle: String)

  @Query("DELETE FROM videos WHERE id = :videoId")
  suspend fun deleteVideoById(videoId: String)

  @Query("DELETE FROM videos WHERE id IN (:videoIds)")
  suspend fun deleteVideosByIds(videoIds: List<String>)

  @Query("UPDATE videos SET lastPlayedPositionMs = 0, lastPlayedAtMs = NULL WHERE id = :videoId")
  suspend fun clearVideoHistory(videoId: String)

  @Query("UPDATE videos SET lastPlayedPositionMs = 0, lastPlayedAtMs = NULL")
  suspend fun clearWatchHistory()
}
