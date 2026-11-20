package com.example.domain.model

data class VideoFolder(
  val name: String,
  val videos: List<VideoItem>,
  val totalSizeBytes: Long,
  val totalDurationMs: Long,
  val isPinned: Boolean = false,
  val isHidden: Boolean = false,
  val sortOptionOverride: VideoSortOption? = null,
  val layoutModeOverride: LibraryLayoutMode? = null,
) {
  val videoCount: Int
    get() = videos.size

  val thumbnailUri: String?
    get() = videos.firstOrNull()?.uri

  val isStreamFolder: Boolean
    get() = videos.isNotEmpty() && videos.all { it.sourceType == VideoSourceType.NETWORK_STREAM }
}
