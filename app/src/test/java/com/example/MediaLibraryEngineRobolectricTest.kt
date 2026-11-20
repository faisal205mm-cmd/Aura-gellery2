package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.mapper.toEntity
import com.example.database.AuraDatabase
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaLibraryEngineRobolectricTest {

  private lateinit var context: Context
  private lateinit var database: AuraDatabase

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    database =
      Room.inMemoryDatabaseBuilder(context, AuraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  @Config(sdk = [32])
  fun `MediaPermissionHelper uses READ_EXTERNAL_STORAGE on API 32 and below`() {
    assertArrayEquals(
      arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
      MediaPermissionHelper.requiredPermissions(),
    )
    assertEquals(MediaPermissionLevel.DENIED, MediaPermissionHelper.getPermissionLevel(context))

    shadowOf(context as Application).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
    assertEquals(MediaPermissionLevel.FULL, MediaPermissionHelper.getPermissionLevel(context))
    assertTrue(MediaPermissionHelper.hasAnyMediaAccess(context))
  }

  @Test
  @Config(sdk = [33])
  fun `MediaPermissionHelper uses READ_MEDIA_VIDEO on API 33`() {
    assertArrayEquals(
      arrayOf(Manifest.permission.READ_MEDIA_VIDEO),
      MediaPermissionHelper.requiredPermissions(),
    )
    assertEquals(MediaPermissionLevel.DENIED, MediaPermissionHelper.getPermissionLevel(context))

    shadowOf(context as Application).grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)
    assertEquals(MediaPermissionLevel.FULL, MediaPermissionHelper.getPermissionLevel(context))
  }

  @Test
  @Config(sdk = [36])
  fun `MediaPermissionHelper distinguishes partial vs full access on Android 14+`() {
    assertArrayEquals(
      arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
      ),
      MediaPermissionHelper.requiredPermissions(),
    )
    assertEquals(MediaPermissionLevel.DENIED, MediaPermissionHelper.getPermissionLevel(context))

    val appShadow = shadowOf(context as Application)
    appShadow.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    assertEquals(MediaPermissionLevel.PARTIAL, MediaPermissionHelper.getPermissionLevel(context))
    assertTrue(MediaPermissionHelper.hasAnyMediaAccess(context))

    appShadow.grantPermissions(Manifest.permission.READ_MEDIA_VIDEO)
    assertEquals(MediaPermissionLevel.FULL, MediaPermissionHelper.getPermissionLevel(context))
  }

  @Test
  fun `Room VideoDao tracks MediaStore videos, preserves user state, and prunes deletions`() =
    runTest {
      val dao = database.videoDao()
      val initialVideo =
        VideoItem(
          id = "ms-101",
          uri = "content://media/external/video/media/101",
          title = "Travel Drone",
          folderName = "Camera",
          durationMs = 90_000L,
          width = 3840,
          height = 2160,
          sizeBytes = 42_000_000L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.MEDIASTORE,
          dateAddedMs = 1_700_000_000_000L,
          mediaStoreId = 101L,
          volumeName = "external_primary",
        )
      val secondVideo =
        initialVideo.copy(
          id = "ms-102",
          uri = "content://media/1a2b/video/media/102",
          title = "SD Clip",
          folderName = "SD • Movies",
          mediaStoreId = 102L,
          volumeName = "1a2b-3c4d",
        )

      dao.upsertVideos(listOf(initialVideo.toEntity(), secondVideo.toEntity()))
      dao.updateFavorite("ms-101", true)
      dao.updatePlaybackProgress("ms-101", positionMs = 34_500L, durationMs = 90_000L, playedAtMs = 9_999L)

      val savedMap = dao.getAllMediaStoreVideos().associateBy { it.uri }
      assertEquals(2, savedMap.size)
      assertTrue(savedMap[initialVideo.uri]?.isFavorite == true)
      assertEquals(34_500L, savedMap[initialVideo.uri]?.lastPlayedPositionMs)

      // Prune ms-102 as if deleted from storage
      dao.deleteVideosByIds(listOf("ms-102"))
      val remaining = dao.observeAllVideos().first()
      assertEquals(1, remaining.size)
      assertEquals("ms-101", remaining.first().id)
      assertFalse(remaining.any { it.id == "ms-102" })
    }
}
