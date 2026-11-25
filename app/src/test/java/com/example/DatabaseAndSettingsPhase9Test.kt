package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.FolderPreferenceRepositoryImpl
import com.example.data.repository.VideoRepositoryImpl
import com.example.database.AuraDatabase
import com.example.database.AuraDatabaseMigrations
import com.example.database.AuraDatabaseRecovery
import com.example.database.CorruptionRecoveringOpenHelperFactory
import com.example.database.entity.VideoEntity
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import com.example.domain.model.VideoSourceType
import com.example.media.MediaMetadataExtractor
import com.example.media.MediaStoreVideoDataSource
import com.example.settings.SettingsRepositoryImpl
import com.example.utils.AppResult
import com.example.utils.ErrorEvent
import com.example.utils.ErrorHandler
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DatabaseAndSettingsPhase9Test {

  private lateinit var context: Context
  private lateinit var tempFiles: MutableList<File>

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    tempFiles = mutableListOf()
  }

  @After
  fun tearDown() {
    tempFiles.forEach { file ->
      runCatching { file.deleteRecursively() }
    }
  }

  @Test
  fun `Room MIGRATION_3_4 preserves all videos and backfills favorites, history, and resume tables`() =
    runBlocking {
      val dbName = "migration_v3_v4_test_${System.nanoTime()}.db"
      val dbFile = context.getDatabasePath(dbName)
      tempFiles += dbFile
      dbFile.parentFile?.mkdirs()

      // Seed a realistic Room v3 database on disk before upgrading to v4
      val helper =
        FrameworkSQLiteOpenHelperFactory()
          .create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
              .name(dbName)
              .callback(
                object : SupportSQLiteOpenHelper.Callback(3) {
                  override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                      """
                      CREATE TABLE IF NOT EXISTS `videos` (
                        `id` TEXT NOT NULL,
                        `uri` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `folderName` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `width` INTEGER NOT NULL,
                        `height` INTEGER NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `dateAddedMs` INTEGER NOT NULL,
                        `mediaStoreId` INTEGER,
                        `volumeName` TEXT,
                        `lastPlayedPositionMs` INTEGER NOT NULL,
                        `lastPlayedAtMs` INTEGER,
                        `isFavorite` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                      )
                      """.trimIndent()
                    )
                    db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_videos_uri` ON `videos` (`uri`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_sourceType` ON `videos` (`sourceType`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_folderName` ON `videos` (`folderName`)")
                    db.execSQL(
                      """
                      CREATE TABLE IF NOT EXISTS `playlists` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                      )
                      """.trimIndent()
                    )
                    db.execSQL(
                      """
                      CREATE TABLE IF NOT EXISTS `playlist_video_cross_ref` (
                        `playlistId` INTEGER NOT NULL,
                        `videoId` TEXT NOT NULL,
                        `addedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`playlistId`, `videoId`),
                        FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`videoId`) REFERENCES `videos`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                      )
                      """.trimIndent()
                    )
                    db.execSQL(
                      "CREATE INDEX IF NOT EXISTS `index_playlist_video_cross_ref_videoId` ON `playlist_video_cross_ref` (`videoId`)"
                    )
                    db.execSQL(
                      """
                      CREATE TABLE IF NOT EXISTS `external_subtitles` (
                        `videoId` TEXT NOT NULL,
                        `subtitleUri` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `language` TEXT,
                        `delayMs` INTEGER NOT NULL,
                        `isAutoDiscovered` INTEGER NOT NULL,
                        `addedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`videoId`, `subtitleUri`)
                      )
                      """.trimIndent()
                    )
                    db.execSQL(
                      "CREATE INDEX IF NOT EXISTS `index_external_subtitles_videoId` ON `external_subtitles` (`videoId`)"
                    )

                    db.execSQL(
                      """
                      INSERT INTO `videos` VALUES (
                        'vid-fav-watched',
                        'content://media/external/video/media/101',
                        'Orbital Dawn.mkv',
                        'Cinema',
                        180000,
                        1920,
                        1080,
                        42000000,
                        'video/x-matroska',
                        'MEDIASTORE',
                        1700000000000,
                        101,
                        'external_primary',
                        65000,
                        1700005000000,
                        1
                      )
                      """.trimIndent()
                    )
                  }

                  override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }
              )
              .build()
          )
      helper.writableDatabase.close()
      helper.close()

      val upgradedDb =
        Room.databaseBuilder(context, AuraDatabase::class.java, dbName)
          .addMigrations(*AuraDatabaseMigrations.ALL_MIGRATIONS)
          .allowMainThreadQueries()
          .build()

      try {
        val migratedVideo = upgradedDb.videoDao().getVideoById("vid-fav-watched")
        assertNotNull(migratedVideo)
        assertEquals("Orbital Dawn.mkv", migratedVideo?.title)
        assertTrue(migratedVideo?.isFavorite == true)

        val favorites = upgradedDb.favoriteDao().observeAll().first()
        assertEquals(1, favorites.size)
        assertEquals("vid-fav-watched", favorites.first().videoId)

        val history = upgradedDb.playbackHistoryDao().observeAll().first()
        assertEquals(1, history.size)
        assertEquals(65_000L, history.first().lastPositionMs)
        assertEquals(1_700_005_000_000L, history.first().playedAtMs)

        val resumes = upgradedDb.resumePositionDao().observeAll().first()
        assertEquals(1, resumes.size)
        assertEquals(65_000L, resumes.first().positionMs)
        assertEquals(180_000L, resumes.first().durationMs)
      } finally {
        upgradedDb.close()
      }
    }

  @Test
  fun `AuraDatabaseRecovery quarantines corrupted database file and rebuilds cleanly without crashing`() =
    runBlocking {
      val dbName = "corrupt_recovery_test_${System.nanoTime()}.db"
      val dbFile = context.getDatabasePath(dbName)
      tempFiles += dbFile
      dbFile.parentFile?.mkdirs()
      dbFile.writeText("NOT_A_VALID_SQLITE_FILE_CORRUPTED_HEADER_BYTES")
      File("${dbFile.path}-wal").writeText("corrupt-wal-junk")

      val errorHandler = ErrorHandler()
      val emittedErrors = mutableListOf<ErrorEvent>()
      val collectorJob =
        launch(start = CoroutineStart.UNDISPATCHED) {
          errorHandler.errors.collect { emittedErrors += it }
        }

      val recovered = AuraDatabaseRecovery.prepareDatabaseBeforeOpen(context, dbName, errorHandler)
      assertTrue(recovered)
      assertFalse(dbFile.exists())
      assertFalse(File("${dbFile.path}-wal").exists())

      // Check quarantined backup file exists
      val backups =
        dbFile.parentFile?.listFiles { _, name -> name.startsWith("$dbName.corrupt.") }.orEmpty()
      backups.forEach { tempFiles += it }
      assertTrue(backups.isNotEmpty())

      val db =
        Room.databaseBuilder(context, AuraDatabase::class.java, dbName)
          .openHelperFactory(
            CorruptionRecoveringOpenHelperFactory(
              delegate = FrameworkSQLiteOpenHelperFactory(),
              errorHandler = errorHandler,
            )
          )
          .addMigrations(*AuraDatabaseMigrations.ALL_MIGRATIONS)
          .allowMainThreadQueries()
          .build()

      try {
        db.videoDao()
          .upsertVideo(
            VideoEntity(
              id = "post-recovery-1",
              uri = "https://cdn.example.com/recovered.m3u8",
              title = "Recovered Stream",
              folderName = "Network Streams",
              durationMs = 120_000L,
              width = 1920,
              height = 1080,
              sizeBytes = 0L,
              mimeType = "application/x-mpegURL",
              sourceType = VideoSourceType.NETWORK_STREAM.name,
              dateAddedMs = 1_700_000_000_000L,
            )
          )
        val count = db.videoDao().getVideoCount()
        assertEquals(1, count)
      } finally {
        db.close()
        collectorJob.cancel()
      }
      assertTrue(emittedErrors.isNotEmpty())
    }

  @Test
  fun `VideoRepositoryImpl avoids duplicate URIs and observes normalized tables with Flow`() =
    runBlocking {
      val db =
        Room.inMemoryDatabaseBuilder(context, AuraDatabase::class.java)
          .allowMainThreadQueries()
          .build()
      try {
        val repo =
          VideoRepositoryImpl(
            videoDao = db.videoDao(),
            playbackHistoryDao = db.playbackHistoryDao(),
            favoriteDao = db.favoriteDao(),
            resumePositionDao = db.resumePositionDao(),
            metadataExtractor = MediaMetadataExtractor(context, Dispatchers.Unconfined),
            mediaStoreDataSource = MediaStoreVideoDataSource(context, Dispatchers.Unconfined),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )

        val streamUrl = "https://stream.example.com/live/master.m3u8"
        val firstAdd = repo.addNetworkStream(streamUrl, "First Title")
        assertTrue(firstAdd is AppResult.Success)
        val id = (firstAdd as AppResult.Success).data.id

        assertTrue(repo.toggleFavorite(id, true) is AppResult.Success)
        assertTrue(repo.updatePlaybackProgress(id, 42_000L, 120_000L) is AppResult.Success)

        // Adding same stream URI again must NOT create a duplicate record or wipe favorite/progress
        val secondAdd = repo.addNetworkStream(streamUrl, "Updated Title")
        assertTrue(secondAdd is AppResult.Success)
        val allVideos = repo.observeAllVideos().first()
        assertEquals(1, allVideos.size)
        assertEquals(id, allVideos.first().id)
        assertTrue(allVideos.first().isFavorite)
        assertEquals(42_000L, allVideos.first().lastPlayedPositionMs)

        // Clear history must clear playback_history & resume_positions while keeping favorite + video
        assertTrue(repo.clearWatchHistory() is AppResult.Success)
        assertTrue(db.playbackHistoryDao().observeAll().first().isEmpty())
        assertTrue(db.resumePositionDao().observeAll().first().isEmpty())
        assertEquals(1, db.favoriteDao().observeAll().first().size)
      } finally {
        db.close()
      }
    }

  @Test
  fun `FolderPreferenceRepositoryImpl persists pin, hide, sort, and layout preferences across DB restart`() =
    runBlocking {
      val dbName = "folder_prefs_persist_${System.nanoTime()}.db"
      val dbFile = context.getDatabasePath(dbName)
      tempFiles += dbFile

      val firstDb =
        Room.databaseBuilder(context, AuraDatabase::class.java, dbName)
          .addMigrations(*AuraDatabaseMigrations.ALL_MIGRATIONS)
          .allowMainThreadQueries()
          .build()
      try {
        val repo =
          FolderPreferenceRepositoryImpl(
            folderPreferenceDao = firstDb.folderPreferenceDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        repo.setPinned("Movies", true)
        repo.setSortOption("Movies", VideoSortOption.DURATION_DESC)
        repo.setLayoutMode("Movies", LibraryLayoutMode.LIST)
        repo.setHidden("TempClips", true)

        val snapshot = repo.observeAllPreferences().first()
        assertEquals(2, snapshot.size)
      } finally {
        firstDb.close()
      }

      val reopenedDb =
        Room.databaseBuilder(context, AuraDatabase::class.java, dbName)
          .addMigrations(*AuraDatabaseMigrations.ALL_MIGRATIONS)
          .allowMainThreadQueries()
          .build()
      try {
        val repo =
          FolderPreferenceRepositoryImpl(
            folderPreferenceDao = reopenedDb.folderPreferenceDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val moviesPref = repo.observePreference("Movies").first()
        assertNotNull(moviesPref)
        assertTrue(moviesPref?.isPinned == true)
        assertEquals(VideoSortOption.DURATION_DESC, moviesPref?.sortOption)
        assertEquals(LibraryLayoutMode.LIST, moviesPref?.layoutMode)

        val hiddenPref = repo.observePreference("TempClips").first()
        assertTrue(hiddenPref?.isHidden == true)
      } finally {
        reopenedDb.close()
      }
    }

  @Test
  fun `SettingsRepositoryImpl persists all Phase 9 user settings across restart and supports reset`() =
    runBlocking {
      val dsFile = File(context.filesDir, "datastore_test_${System.nanoTime()}.preferences_pb")
      tempFiles += dsFile

      val job1 = SupervisorJob()
      val scope1 = CoroutineScope(job1 + Dispatchers.IO)
      try {
        val ds1 = PreferenceDataStoreFactory.create(scope = scope1) { dsFile }
        val repo1 = SettingsRepositoryImpl(ds1, ErrorHandler())

        repo1.setThemeMode(ThemeMode.LIGHT)
        repo1.setDefaultPlaybackSpeed(1.5f)
        repo1.setGestureSensitivity(GestureSensitivity.HIGH)
        repo1.setDoubleTapSeekSeconds(15)
        repo1.setControlsAutoHideSeconds(6)
        repo1.setRememberBrightness(true)
        repo1.setPreferredBrightness(0.72f)
        repo1.setSubtitlesEnabled(false)
        repo1.setSubtitleFontSize(SubtitleFontSize.LARGE)
        repo1.setSubtitleTextColor(SubtitleTextColor.YELLOW)
        repo1.setSubtitleBackgroundStyle(SubtitleBackgroundStyle.SOLID_BLACK)
        repo1.setPreferredAudioLanguage("ja")
        repo1.setLibraryLayoutMode(LibraryLayoutMode.LIST)
        repo1.setDefaultSortOption(VideoSortOption.SIZE_DESC)
        repo1.setPreferSoftwareDecoder(false)
      } finally {
        withContext(NonCancellable) { job1.cancelAndJoin() }
      }

      // Recreate DataStore pointing at same file to verify persistence after app restart
      val job2 = SupervisorJob()
      val scope2 = CoroutineScope(job2 + Dispatchers.IO)
      try {
        val ds2 = PreferenceDataStoreFactory.create(scope = scope2) { dsFile }
        val repo2 = SettingsRepositoryImpl(ds2, ErrorHandler())
        val restored = repo2.settings.first()

        assertEquals(ThemeMode.LIGHT, restored.themeMode)
        assertEquals(1.5f, restored.defaultPlaybackSpeed, 0.001f)
        assertEquals(GestureSensitivity.HIGH, restored.gestureSensitivity)
        assertEquals(15, restored.doubleTapSeekSeconds)
        assertEquals(6, restored.controlsAutoHideSeconds)
        assertTrue(restored.rememberBrightness)
        assertEquals(0.72f, restored.preferredBrightness, 0.001f)
        assertFalse(restored.subtitlesEnabled)
        assertEquals(SubtitleFontSize.LARGE, restored.subtitleFontSize)
        assertEquals(SubtitleTextColor.YELLOW, restored.subtitleTextColor)
        assertEquals(SubtitleBackgroundStyle.SOLID_BLACK, restored.subtitleBackgroundStyle)
        assertEquals("ja", restored.preferredAudioLanguage)
        assertEquals(LibraryLayoutMode.LIST, restored.libraryLayoutMode)
        assertEquals(VideoSortOption.SIZE_DESC, restored.defaultSortOption)
        assertFalse(restored.preferSoftwareDecoder)

        repo2.resetToDefaults()
        val cleared = repo2.settings.first()
        assertEquals(ThemeMode.DARK, cleared.themeMode)
        assertEquals(VideoSortOption.DATE_ADDED_DESC, cleared.defaultSortOption)
        assertEquals(-1f, cleared.preferredBrightness, 0.001f)
        assertNull(cleared.preferredAudioLanguage)
        assertTrue(cleared.preferSoftwareDecoder)
      } finally {
        withContext(NonCancellable) { job2.cancelAndJoin() }
      }
    }
}
