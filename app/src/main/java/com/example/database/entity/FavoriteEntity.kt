package com.example.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "favorites",
  indices = [Index(value = ["addedAtMs"])],
)
data class FavoriteEntity(
  @PrimaryKey val videoId: String,
  val addedAtMs: Long = System.currentTimeMillis(),
)
