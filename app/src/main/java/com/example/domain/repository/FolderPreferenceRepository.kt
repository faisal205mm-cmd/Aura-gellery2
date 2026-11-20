package com.example.domain.repository

import com.example.domain.model.FolderPreference
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoSortOption
import com.example.utils.AppResult
import kotlinx.coroutines.flow.Flow

interface FolderPreferenceRepository {
  fun observeAllPreferences(): Flow<List<FolderPreference>>

  fun observePreference(folderName: String): Flow<FolderPreference?>

  suspend fun setPinned(folderName: String, pinned: Boolean): AppResult<Unit>

  suspend fun setHidden(folderName: String, hidden: Boolean): AppResult<Unit>

  suspend fun setSortOption(folderName: String, sortOption: VideoSortOption?): AppResult<Unit>

  suspend fun setLayoutMode(folderName: String, layoutMode: LibraryLayoutMode?): AppResult<Unit>

  suspend fun clearAllPreferences(): AppResult<Unit>
}
