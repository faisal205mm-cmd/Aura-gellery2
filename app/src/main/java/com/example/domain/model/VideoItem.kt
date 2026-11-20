package com.example.domain.model

enum class VideoSourceType {
  MEDIASTORE,
  LOCAL_URI,
  NETWORK_STREAM,
}

enum class VideoSortOption(val label: String) {
  DATE_ADDED_DESC("Newest First"),
  TITLE_ASC("Title A–Z"),
  DURATION_DESC("Longest"),
  SIZE_DESC("Largest"),
}

enum class VideoFilter(val label: String) {
  ALL("All Videos"),
  FAVORITES("Favorites"),
  RECENT("Recently Played"),
  STREAMS("Streams"),
}

data class VideoItem(
  val id: String,
  val uri: String,
  val title: String,
  val folderName: String,
  val durationMs: Long,
  val width: Int,
  val height: Int,
  val sizeBytes: Long,
  val mimeType: String,
  val sourceType: VideoSourceType,
  val dateAddedMs: Long,
  val mediaStoreId: Long? = null,
  val volumeName: String? = null,
  val lastPlayedPositionMs: Long = 0L,
  val lastPlayedAtMs: Long? = null,
  val isFavorite: Boolean = false,
) {
  val progressFraction: Float
    get() =
      if (durationMs > 0L && lastPlayedPositionMs > 0L) {
        (lastPlayedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
      } else {
        0f
      }
}
