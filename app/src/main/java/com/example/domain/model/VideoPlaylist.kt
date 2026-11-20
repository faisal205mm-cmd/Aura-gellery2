package com.example.domain.model

data class VideoPlaylist(
  val id: Long = 0L,
  val name: String,
  val description: String = "",
  val createdAtMs: Long = System.currentTimeMillis(),
  val videos: List<VideoItem> = emptyList(),
) {
  val videoCount: Int
    get() = videos.size

  val totalDurationMs: Long
    get() = videos.sumOf { it.durationMs.coerceAtLeast(0L) }

  val coverUri: String?
    get() = videos.firstOrNull()?.uri
}
