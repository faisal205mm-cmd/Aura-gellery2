package com.example.domain.model

data class FolderPreference(
  val folderName: String,
  val sortOption: VideoSortOption? = null,
  val layoutMode: LibraryLayoutMode? = null,
  val isPinned: Boolean = false,
  val isHidden: Boolean = false,
  val updatedAtMs: Long = System.currentTimeMillis(),
)
