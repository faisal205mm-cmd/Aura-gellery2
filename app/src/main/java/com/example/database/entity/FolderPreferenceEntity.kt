package com.example.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "folder_preferences")
data class FolderPreferenceEntity(
  @PrimaryKey val folderName: String,
  val sortOption: String? = null,
  val layoutMode: String? = null,
  val isPinned: Boolean = false,
  val isHidden: Boolean = false,
  val updatedAtMs: Long = System.currentTimeMillis(),
)
