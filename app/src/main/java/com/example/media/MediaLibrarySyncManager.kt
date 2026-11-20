package com.example.media

import android.content.Context
import android.os.SystemClock
import com.example.domain.repository.VideoRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce

@Singleton
class MediaLibrarySyncManager
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val videoRepository: VideoRepository,
  private val mediaStoreDataSource: MediaStoreVideoDataSource,
) {

  private val _permissionLevel = MutableStateFlow(MediaPermissionHelper.getPermissionLevel(context))
  val permissionLevel: StateFlow<MediaPermissionLevel> = _permissionLevel.asStateFlow()

  private val _isSyncing = MutableStateFlow(false)
  val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

  @Volatile private var lastCompletedSyncElapsedMs: Long = 0L

  fun refreshPermissionState(): MediaPermissionLevel {
    val level = MediaPermissionHelper.getPermissionLevel(context)
    _permissionLevel.value = level
    return level
  }

  suspend fun syncNowIfPermitted(force: Boolean = false) {
    val level = refreshPermissionState()
    if (level == MediaPermissionLevel.DENIED) return
    val now = SystemClock.elapsedRealtime()
    if (!force && lastCompletedSyncElapsedMs > 0L && now - lastCompletedSyncElapsedMs < SYNC_COOLDOWN_MS) {
      return
    }
    _isSyncing.value = true
    try {
      videoRepository.syncMediaStoreLibrary()
      lastCompletedSyncElapsedMs = SystemClock.elapsedRealtime()
    } finally {
      _isSyncing.value = false
    }
  }

  @OptIn(FlowPreview::class)
  suspend fun observeAndSyncChanges() {
    mediaStoreDataSource.observeMediaStoreChanges().debounce(750L).collect {
      syncNowIfPermitted(force = true)
    }
  }

  companion object {
    private const val SYNC_COOLDOWN_MS = 10_000L
  }
}
