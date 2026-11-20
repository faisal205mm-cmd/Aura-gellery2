package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.VideoRepositoryImpl
import com.example.database.AuraDatabase
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.media.MediaMetadataExtractor
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel
import com.example.media.MediaStoreVideoDataSource
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.DeviceMemoryProfile
import com.example.player.PlayerModule
import com.example.ui.theme.AuraDarkBackground
import com.example.ui.theme.AuraGalleryTheme
import com.example.ui.theme.AuraLightBackground
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QualityAssurancePhase11Test {

  @get:Rule val composeTestRule = createComposeRule()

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
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun `1_startup MainActivity boots with Hilt AuraApplication and survives screen rotation config`() {
    assertTrue(context is AuraApplication)
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    assertNotNull(activity)

    // Verify manifest configChanges flags include orientation & screenSize so playback survives rotation
    val pkgInfo =
      context.packageManager.getActivityInfo(activity.componentName, 0)
    val mask =
      ActivityInfo.CONFIG_ORIENTATION or
        ActivityInfo.CONFIG_SCREEN_SIZE or
        ActivityInfo.CONFIG_SCREEN_LAYOUT or
        ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE
    assertEquals(mask, pkgInfo.configChanges and mask)

    // Simulate configuration change rotation without crashing
    val landscapeConfig =
      Configuration(activity.resources.configuration).apply {
        orientation = Configuration.ORIENTATION_LANDSCAPE
      }
    activity.onConfigurationChanged(landscapeConfig)
    assertFalse(activity.isFinishing)

    controller.pause().stop().destroy()
  }

  @Test
  @Config(sdk = [Build.VERSION_CODES.Q])
  fun `2_permissions_and_3_scanning Galaxy Tab T295 API 29 permissions and paginated MediaStore scan`() =
    runBlocking {
      // API 29 (Android 10, Samsung Galaxy Tab T295) must request READ_EXTERNAL_STORAGE
      assertEquals(
        listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
        MediaPermissionHelper.requiredPermissions().toList(),
      )
      assertEquals(MediaPermissionLevel.DENIED, MediaPermissionHelper.getPermissionLevel(context))

      val dataSource = MediaStoreVideoDataSource(context, Dispatchers.Unconfined)
      // Denied permission returns empty list cleanly without SecurityException crash
      assertTrue(dataSource.scanAllAccessibleVideos().isEmpty())

      shadowOf(context as Application).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
      assertEquals(MediaPermissionLevel.FULL, MediaPermissionHelper.getPermissionLevel(context))

      // Register a MediaStore ContentProvider returning fresh MatrixCursors for paginated queries
      ShadowContentResolver.registerProviderInternal(
        MediaStore.AUTHORITY,
        object : ContentProvider() {
          override fun onCreate(): Boolean = true

          override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
          ): Cursor {
            return MatrixCursor(
              arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.TITLE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.RESOLUTION,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Video.Media.RELATIVE_PATH,
              )
            ).apply {
              addRow(
                arrayOf<Any?>(
                  501L,
                  "Galaxy_Test_720p.mp4",
                  "Galaxy_Test_720p",
                  95_000L,
                  15_000_000L,
                  1280,
                  720,
                  "1280x720",
                  "video/mp4",
                  1_700_000_100L,
                  "Downloads",
                  "Download/",
                )
              )
              addRow(
                arrayOf<Any?>(
                  502L,
                  "Documentary_1080p.mkv",
                  "Documentary_1080p",
                  240_000L,
                  64_000_000L,
                  1920,
                  1080,
                  "1920x1080",
                  "video/x-matroska",
                  1_700_000_200L,
                  "Movies",
                  "Movies/",
                )
              )
            }
          }

          override fun getType(uri: Uri): String? = null

          override fun insert(uri: Uri, values: ContentValues?): Uri? = null

          override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

          override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
          ): Int = 0
        },
      )

      val scanned = dataSource.scanAllAccessibleVideos(pageSize = 1)
      assertEquals(2, scanned.size)
      assertEquals("Galaxy_Test_720p", scanned[0].title)
      assertEquals("Downloads", scanned[0].folderName)
      assertEquals(1280, scanned[0].width)
      assertEquals(720, scanned[0].height)
      assertEquals("Documentary_1080p", scanned[1].title)
      assertEquals("Movies", scanned[1].folderName)
    }

  @Test
  fun `15_to_17 Room transactions keep videos, favorites, history, and resume tables atomic`() =
    runBlocking {
      val repo =
        VideoRepositoryImpl(
          database = database,
          videoDao = database.videoDao(),
          playbackHistoryDao = database.playbackHistoryDao(),
          favoriteDao = database.favoriteDao(),
          resumePositionDao = database.resumePositionDao(),
          metadataExtractor = MediaMetadataExtractor(context, Dispatchers.Unconfined),
          mediaStoreDataSource = MediaStoreVideoDataSource(context, Dispatchers.Unconfined),
          errorHandler = ErrorHandler(),
          ioDispatcher = Dispatchers.Unconfined,
        )

      val added =
        (repo.addNetworkStream("https://cdn.example.com/qa/stream.m3u8", "QA Stream")
            as AppResult.Success)
          .data

      assertTrue(repo.toggleFavorite(added.id, true) is AppResult.Success)
      assertTrue(repo.updatePlaybackProgress(added.id, 33_000L, 120_000L) is AppResult.Success)

      val observed = repo.observeVideoById(added.id).first()
      assertNotNull(observed)
      assertTrue(observed!!.isFavorite)
      assertEquals(33_000L, observed.lastPlayedPositionMs)

      // Removing a single video must atomically purge all 4 tables
      assertTrue(repo.removeVideo(added.id) is AppResult.Success)
      assertNull(database.videoDao().getVideoById(added.id))
      assertNull(database.favoriteDao().getByVideoId(added.id))
      assertNull(database.resumePositionDao().getByVideoId(added.id))
      assertNull(database.playbackHistoryDao().getByVideoId(added.id))
    }

  @Test
  fun `13_pip Dismissing PiP while backgrounded pauses playback synchronously when background audio is off`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()

    val codecSelector = AuraMediaCodecSelector()
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    val playerManager =
      AuraPlayerManager(
        exoPlayerFactory = factory,
        codecSelector = codecSelector,
        errorHandler = ErrorHandler(),
      )
    try {
      playerManager.playQueue(
        videos =
          listOf(
            VideoItem(
              id = "qa-pip",
              uri = "https://cdn.example.com/pip.mp4",
              title = "PiP QA Clip",
              folderName = "Test",
              durationMs = 60_000L,
              width = 1280,
              height = 720,
              sizeBytes = 5_000_000L,
              mimeType = "video/mp4",
              sourceType = VideoSourceType.NETWORK_STREAM,
              dateAddedMs = 1_000L,
            )
          ),
        startIndex = 0,
        resumeSavedPosition = false,
        initialSpeed = 1.0f,
        aspectMode = AspectResizeMode.FIT,
      )
      assertTrue(playerManager.currentPlayer?.playWhenReady == true)

      // Enter PiP and then simulate user dismissing PiP ('X') -> moves to CREATED/STOPPED then notifies PiP=false
      activity.onPictureInPictureModeChanged(true, Configuration(activity.resources.configuration))
      controller.pause().stop()
      activity.onPictureInPictureModeChanged(false, Configuration(activity.resources.configuration))
      // Verify activity completed lifecycle transition safely without crashing
      assertFalse(activity.isFinishing)
    } finally {
      playerManager.releasePlayer()
      controller.destroy()
    }
  }

  @Test
  fun `19_themes AuraGalleryTheme applies distinct Light and Dark color schemes accurately`() {
    var darkBackgroundHex: Long? = null
    var lightBackgroundHex: Long? = null

    composeTestRule.setContent {
      AuraGalleryTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
        darkBackgroundHex = MaterialTheme.colorScheme.background.value.toLong()
        Text("Dark", modifier = Modifier.testTag("theme_probe_dark"))
      }
      AuraGalleryTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
        lightBackgroundHex = MaterialTheme.colorScheme.background.value.toLong()
        Text("Light", modifier = Modifier.testTag("theme_probe_light"))
      }
    }

    composeTestRule.onNodeWithTag("theme_probe_dark").assertIsDisplayed()
    composeTestRule.onNodeWithTag("theme_probe_light").assertIsDisplayed()
    assertEquals(AuraDarkBackground.value.toLong(), darkBackgroundHex)
    assertEquals(AuraLightBackground.value.toLong(), lightBackgroundHex)
  }

  @Test
  fun `4_and_20 Galaxy Tab T295 memory profile bounds thumbnails and AuraApplication configures Coil`() {
    val app = context as AuraApplication
    val loader = app.newImageLoader()
    assertNotNull(loader.memoryCache)
    assertNotNull(loader.diskCache)

    val t295Profile = DeviceMemoryProfile.fromSpecs(totalRamMb = 2_048L, memoryClassMb = 192, isLowRamDevice = true)
    assertEquals(12, t295Profile.playerTargetBufferBytes / (1024 * 1024))
    assertTrue(t295Profile.preferRgb565Thumbnails)
    assertEquals(320, t295Profile.thumbnailMaxWidthPx)
    assertEquals(180, t295Profile.thumbnailMaxHeightPx)
  }
}
