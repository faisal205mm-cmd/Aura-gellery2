package com.example.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "playback_history",
  indices = [Index(value = ["playedAtMs"])],
)
data class PlaybackHistoryEntity(
  @PrimaryKey val videoId: String,
  val playedAtMs: Long,
  val lastPositionMs: Long,
  val durationMs: Long,
  val playCount: Int = 1,
)
