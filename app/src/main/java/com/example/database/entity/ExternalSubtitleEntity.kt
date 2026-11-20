package com.example.database.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
  tableName = "external_subtitles",
  primaryKeys = ["videoId", "subtitleUri"],
  indices = [Index(value = ["videoId"])],
)
data class ExternalSubtitleEntity(
  val videoId: String,
  val subtitleUri: String,
  val displayName: String,
  val mimeType: String,
  val language: String? = null,
  val delayMs: Long = 0L,
  val isAutoDiscovered: Boolean = false,
  val addedAtMs: Long = System.currentTimeMillis(),
)
