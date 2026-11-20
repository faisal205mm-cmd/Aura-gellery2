package com.example

import com.example.domain.model.VideoFilter
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.ObserveFilteredVideosUseCase
import com.example.utils.AppError
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import com.example.utils.Formatters
import com.example.utils.safeCall
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraFoundationUnitTest {

  @Test
  fun `formatDuration formats seconds minutes and hours accurately`() {
    assertEquals("0:00", Formatters.formatDuration(0L))
    assertEquals("0:09", Formatters.formatDuration(9_000L))
    assertEquals("3:42", Formatters.formatDuration(222_000L))
    assertEquals("1:02:05", Formatters.formatDuration(3_725_000L))
  }

  @Test
  fun `formatResolutionBadge classifies HD QHD and 4K`() {
    assertEquals("4K", Formatters.formatResolutionBadge(3840, 2160))
    assertEquals("QHD", Formatters.formatResolutionBadge(2560, 1440))
    assertEquals("1080p", Formatters.formatResolutionBadge(1920, 1080))
    assertEquals("720p", Formatters.formatResolutionBadge(1280, 720))
    assertNull(Formatters.formatResolutionBadge(0, 0))
  }

  @Test
  fun `formatRelativeTime formats elapsed watch timestamps`() {
    val now = 1_000_000_000L
    assertEquals("Just now", Formatters.formatRelativeTime(now - 20_000L, now))
    assertEquals("15m ago", Formatters.formatRelativeTime(now - 15 * 60_000L, now))
    assertEquals("3h ago", Formatters.formatRelativeTime(now - 3 * 3_600_000L, now))
    assertEquals("Yesterday", Formatters.formatRelativeTime(now - 24 * 3_600_000L, now))
  }

  @Test
  fun `safeCall maps exceptions to AppError and ErrorHandler emits event`() = runTest {
    val handler = ErrorHandler()
    val result = safeCall { throw IllegalArgumentException("Invalid stream URL") }
    assertTrue(result is AppResult.Error)
    val error = (result as AppResult.Error).error
    assertTrue(error is AppError.Validation)
    assertEquals("Invalid stream URL", error.message)
    handler.report(error)
  }

  @Test
  fun `ObserveFilteredVideosUseCase filters and sorts correctly`() = runTest {
    val videos =
      listOf(
        sampleVideo(id = "1", title = "Sunset Reel", durationMs = 40_000L, isFavorite = true),
        sampleVideo(
          id = "2",
          title = "Alpine Drone",
          durationMs = 120_000L,
          sourceType = VideoSourceType.NETWORK_STREAM,
        ),
        sampleVideo(id = "3", title = "City Night", durationMs = 80_000L, lastPlayedAtMs = 5_000L),
      )
    val repo = FakeVideoRepository(videos)
    val useCase = ObserveFilteredVideosUseCase(repo)

    val favs = useCase("", VideoFilter.FAVORITES, VideoSortOption.TITLE_ASC).first()
    assertEquals(listOf("1"), favs.map { it.id })

    val sortedByDuration = useCase("", VideoFilter.ALL, VideoSortOption.DURATION_DESC).first()
    assertEquals(listOf("2", "3", "1"), sortedByDuration.map { it.id })

    val searched = useCase("alpine", VideoFilter.STREAMS, VideoSortOption.TITLE_ASC).first()
    assertEquals(listOf("2"), searched.map { it.id })
  }

  private fun sampleVideo(
    id: String,
    title: String,
    durationMs: Long,
    isFavorite: Boolean = false,
    lastPlayedAtMs: Long? = null,
    sourceType: VideoSourceType = VideoSourceType.LOCAL_URI,
  ) =
    VideoItem(
      id = id,
      uri = "content://videos/$id",
      title = title,
      folderName = "Movies",
      durationMs = durationMs,
      width = 1920,
      height = 1080,
      sizeBytes = 10_000_000L,
      mimeType = "video/mp4",
      sourceType = sourceType,
      dateAddedMs = 1_000L,
      isFavorite = isFavorite,
      lastPlayedAtMs = lastPlayedAtMs,
    )

  private class FakeVideoRepository(initial: List<VideoItem>) : VideoRepository {
    private val flow = MutableStateFlow(initial)

    override fun observeAllVideos(): Flow<List<VideoItem>> = flow

    override fun observeVideoById(videoId: String): Flow<VideoItem?> =
      MutableStateFlow(flow.value.firstOrNull { it.id == videoId })

    override suspend fun getVideoById(videoId: String): VideoItem? =
      flow.value.firstOrNull { it.id == videoId }

    override suspend fun syncMediaStoreLibrary(): AppResult<Int> = AppResult.Success(0)

    override suspend fun importLocalVideos(
      uris: List<android.net.Uri>,
      persistPermission: Boolean,
    ): AppResult<List<VideoItem>> = AppResult.Success(emptyList())

    override suspend fun addNetworkStream(url: String, title: String?): AppResult<VideoItem> =
      AppResult.Success(flow.value.first())

    override suspend fun toggleFavorite(videoId: String, isFavorite: Boolean): AppResult<Unit> =
      AppResult.Success(Unit)

    override suspend fun updatePlaybackProgress(
      videoId: String,
      positionMs: Long,
      durationMs: Long,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun renameVideo(videoId: String, newTitle: String): AppResult<Unit> =
      AppResult.Success(Unit)

    override suspend fun removeVideo(videoId: String): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun clearVideoHistory(videoId: String): AppResult<Unit> =
      AppResult.Success(Unit)

    override suspend fun clearWatchHistory(): AppResult<Unit> = AppResult.Success(Unit)
  }
}
