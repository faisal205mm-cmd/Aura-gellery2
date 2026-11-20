package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.database.entity.ResumePositionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ResumePositionDao {

  @Query("SELECT * FROM resume_positions ORDER BY updatedAtMs DESC")
  fun observeAll(): Flow<List<ResumePositionEntity>>

  @Query("SELECT * FROM resume_positions WHERE videoId = :videoId LIMIT 1")
  suspend fun getByVideoId(videoId: String): ResumePositionEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entry: ResumePositionEntity)

  @Query("DELETE FROM resume_positions WHERE videoId = :videoId")
  suspend fun deleteByVideoId(videoId: String)

  @Query("DELETE FROM resume_positions WHERE videoId IN (:videoIds)")
  suspend fun deleteByVideoIds(videoIds: List<String>)

  @Query("DELETE FROM resume_positions")
  suspend fun clearAll()
}
