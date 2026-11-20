package com.example.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.model.VideoSourceType

@Entity(
  tableName = "videos",
  indices = [
    Index(value = ["uri"], unique = true),
    Index(value = ["sourceType"]),
    Index(value = ["folderName"]),
  ],
)
data class VideoEntity(
  @PrimaryKey val id: String,
  val uri: String,
  val title: String,
  val folderName: String,
  val durationMs: Long,
  val width: Int,
  val height: Int,
  val sizeBytes: Long,
  val mimeType: String,
  val sourceType: String = VideoSourceType.LOCAL_URI.name,
  val dateAddedMs: Long,
  val mediaStoreId: Long? = null,
  val volumeName: String? = null,
  val lastPlayedPositionMs: Long = 0L,
  val lastPlayedAtMs: Long? = null,
  val isFavorite: Boolean = false,
)
