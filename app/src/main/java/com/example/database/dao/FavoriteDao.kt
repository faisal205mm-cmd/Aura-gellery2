package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.database.entity.FavoriteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteDao {

  @Query("SELECT * FROM favorites ORDER BY addedAtMs DESC")
  fun observeAll(): Flow<List<FavoriteEntity>>

  @Query("SELECT videoId FROM favorites ORDER BY addedAtMs DESC")
  fun observeFavoriteIds(): Flow<List<String>>

  @Query("SELECT * FROM favorites WHERE videoId = :videoId LIMIT 1")
  suspend fun getByVideoId(videoId: String): FavoriteEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entry: FavoriteEntity)

  @Query("DELETE FROM favorites WHERE videoId = :videoId")
  suspend fun deleteByVideoId(videoId: String)

  @Query("DELETE FROM favorites WHERE videoId IN (:videoIds)")
  suspend fun deleteByVideoIds(videoIds: List<String>)

  @Query("DELETE FROM favorites")
  suspend fun clearAll()
}
