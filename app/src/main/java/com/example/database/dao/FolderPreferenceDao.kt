package com.example.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.database.entity.FolderPreferenceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderPreferenceDao {

  @Query("SELECT * FROM folder_preferences ORDER BY isPinned DESC, folderName ASC")
  fun observeAll(): Flow<List<FolderPreferenceEntity>>

  @Query("SELECT * FROM folder_preferences WHERE folderName = :folderName LIMIT 1")
  fun observeByFolderName(folderName: String): Flow<FolderPreferenceEntity?>

  @Query("SELECT * FROM folder_preferences WHERE folderName = :folderName LIMIT 1")
  suspend fun getByFolderName(folderName: String): FolderPreferenceEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: FolderPreferenceEntity)

  @Query("DELETE FROM folder_preferences WHERE folderName = :folderName")
  suspend fun deleteByFolderName(folderName: String)

  @Query("DELETE FROM folder_preferences")
  suspend fun clearAll()
}
