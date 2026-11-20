package com.example.data.repository

import com.example.database.dao.FolderPreferenceDao
import com.example.database.entity.FolderPreferenceEntity
import com.example.domain.model.FolderPreference
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoSortOption
import com.example.domain.repository.FolderPreferenceRepository
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import com.example.utils.IoDispatcher
import com.example.utils.safeCall
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class FolderPreferenceRepositoryImpl
@Inject
constructor(
  private val folderPreferenceDao: FolderPreferenceDao,
  private val errorHandler: ErrorHandler,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : FolderPreferenceRepository {

  override fun observeAllPreferences(): Flow<List<FolderPreference>> =
    folderPreferenceDao.observeAll().map { entities -> entities.map { it.toDomain() } }

  override fun observePreference(folderName: String): Flow<FolderPreference?> =
    folderPreferenceDao.observeByFolderName(folderName).map { it?.toDomain() }

  override suspend fun setPinned(folderName: String, pinned: Boolean): AppResult<Unit> =
    updateFolder(folderName) { current -> current.copy(isPinned = pinned) }

  override suspend fun setHidden(folderName: String, hidden: Boolean): AppResult<Unit> =
    updateFolder(folderName) { current ->
      current.copy(
        isHidden = hidden,
        isPinned = if (hidden) false else current.isPinned,
      )
    }

  override suspend fun setSortOption(
    folderName: String,
    sortOption: VideoSortOption?,
  ): AppResult<Unit> =
    updateFolder(folderName) { current -> current.copy(sortOption = sortOption?.name) }

  override suspend fun setLayoutMode(
    folderName: String,
    layoutMode: LibraryLayoutMode?,
  ): AppResult<Unit> =
    updateFolder(folderName) { current -> current.copy(layoutMode = layoutMode?.name) }

  override suspend fun clearAllPreferences(): AppResult<Unit> {
    val result = withContext(ioDispatcher) { safeCall { folderPreferenceDao.clearAll() } }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  private suspend fun updateFolder(
    folderName: String,
    transform: (FolderPreferenceEntity) -> FolderPreferenceEntity,
  ): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          val existing =
            folderPreferenceDao.getByFolderName(folderName)
              ?: FolderPreferenceEntity(folderName = folderName)
          val updated = transform(existing).copy(updatedAtMs = System.currentTimeMillis())
          folderPreferenceDao.upsert(updated)
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  private fun FolderPreferenceEntity.toDomain(): FolderPreference =
    FolderPreference(
      folderName = folderName,
      sortOption = sortOption?.let { runCatching { VideoSortOption.valueOf(it) }.getOrNull() },
      layoutMode = layoutMode?.let { runCatching { LibraryLayoutMode.valueOf(it) }.getOrNull() },
      isPinned = isPinned,
      isHidden = isHidden,
      updatedAtMs = updatedAtMs,
    )
}
