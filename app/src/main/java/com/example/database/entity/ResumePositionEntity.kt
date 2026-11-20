package com.example.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "resume_positions")
data class ResumePositionEntity(
  @PrimaryKey val videoId: String,
  val positionMs: Long,
  val durationMs: Long,
  val updatedAtMs: Long = System.currentTimeMillis(),
)
