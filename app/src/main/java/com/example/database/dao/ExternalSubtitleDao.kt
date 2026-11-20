package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.database.entity.ExternalSubtitleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExternalSubtitleDao {
  @Query("SELECT * FROM external_subtitles WHERE videoId = :videoId ORDER BY addedAtMs DESC")
  suspend fun getForVideo(videoId: String): List<ExternalSubtitleEntity>

  @Query("SELECT * FROM external_subtitles WHERE videoId = :videoId ORDER BY addedAtMs DESC")
  fun observeForVideo(videoId: String): Flow<List<ExternalSubtitleEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: ExternalSubtitleEntity)

  @Query("UPDATE external_subtitles SET delayMs = :delayMs WHERE videoId = :videoId AND subtitleUri = :subtitleUri")
  suspend fun updateDelay(videoId: String, subtitleUri: String, delayMs: Long)

  @Query("DELETE FROM external_subtitles WHERE videoId = :videoId AND subtitleUri = :subtitleUri")
  suspend fun delete(videoId: String, subtitleUri: String)
}
