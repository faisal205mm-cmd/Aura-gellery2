package com.example.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
  tableName = "playlist_video_cross_ref",
  primaryKeys = ["playlistId", "videoId"],
  foreignKeys = [
    ForeignKey(
      entity = PlaylistEntity::class,
      parentColumns = ["id"],
      childColumns = ["playlistId"],
      onDelete = ForeignKey.CASCADE,
    ),
    ForeignKey(
      entity = VideoEntity::class,
      parentColumns = ["id"],
      childColumns = ["videoId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index(value = ["videoId"])],
)
data class PlaylistVideoCrossRef(
  val playlistId: Long,
  val videoId: String,
  val addedAtMs: Long = System.currentTimeMillis(),
)
