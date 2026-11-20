package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.database.entity.PlaybackHistoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaybackHistoryDao {

  @Query("SELECT * FROM playback_history ORDER BY playedAtMs DESC")
  fun observeAll(): Flow<List<PlaybackHistoryEntity>>

  @Query("SELECT * FROM playback_history WHERE videoId = :videoId LIMIT 1")
  suspend fun getByVideoId(videoId: String): PlaybackHistoryEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entry: PlaybackHistoryEntity)

  @Transaction
  suspend fun recordPlayback(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
    playedAtMs: Long,
  ) {
    val existing = getByVideoId(videoId)
    val shouldIncrementCount =
      existing == null || (playedAtMs - existing.playedAtMs) > 60_000L
    val nextCount =
      when {
        existing == null -> 1
        shouldIncrementCount -> existing.playCount + 1
        else -> existing.playCount
      }
    upsert(
      PlaybackHistoryEntity(
        videoId = videoId,
        playedAtMs = playedAtMs,
        lastPositionMs = positionMs.coerceAtLeast(0L),
        durationMs =
          if (durationMs > 0L) durationMs else existing?.durationMs ?: 0L,
        playCount = nextCount,
      )
    )
  }

  @Query("DELETE FROM playback_history WHERE videoId = :videoId")
  suspend fun deleteByVideoId(videoId: String)

  @Query("DELETE FROM playback_history WHERE videoId IN (:videoIds)")
  suspend fun deleteByVideoIds(videoIds: List<String>)

  @Query("DELETE FROM playback_history")
  suspend fun clearAll()
}
