package com.example.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.example.utils.AppError
import com.example.utils.ErrorHandler
import java.io.File
import java.io.RandomAccessFile

object AuraDatabaseMigrations {

  val MIGRATION_1_2: Migration =
    object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        val existingCols = readTableColumns(db, "videos")
        if ("sourceType" !in existingCols) {
          db.execSQL("ALTER TABLE `videos` ADD COLUMN `sourceType` TEXT NOT NULL DEFAULT 'LOCAL_URI'")
        }
        if ("mediaStoreId" !in existingCols) {
          db.execSQL("ALTER TABLE `videos` ADD COLUMN `mediaStoreId` INTEGER")
        }
        if ("volumeName" !in existingCols) {
          db.execSQL("ALTER TABLE `videos` ADD COLUMN `volumeName` TEXT")
        }
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_videos_uri` ON `videos` (`uri`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_sourceType` ON `videos` (`sourceType`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_folderName` ON `videos` (`folderName`)")
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `playlists` (
            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            `name` TEXT NOT NULL,
            `description` TEXT NOT NULL DEFAULT '',
            `createdAtMs` INTEGER NOT NULL DEFAULT 0
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `playlist_video_cross_ref` (
            `playlistId` INTEGER NOT NULL,
            `videoId` TEXT NOT NULL,
            `addedAtMs` INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(`playlistId`, `videoId`),
            FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(`videoId`) REFERENCES `videos`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
          )
          """.trimIndent()
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_playlist_video_cross_ref_videoId` ON `playlist_video_cross_ref` (`videoId`)"
        )
      }
    }

  val MIGRATION_2_3: Migration =
    object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `external_subtitles` (
            `videoId` TEXT NOT NULL,
            `subtitleUri` TEXT NOT NULL,
            `displayName` TEXT NOT NULL,
            `mimeType` TEXT NOT NULL,
            `language` TEXT,
            `delayMs` INTEGER NOT NULL DEFAULT 0,
            `isAutoDiscovered` INTEGER NOT NULL DEFAULT 0,
            `addedAtMs` INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(`videoId`, `subtitleUri`)
          )
          """.trimIndent()
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_external_subtitles_videoId` ON `external_subtitles` (`videoId`)"
        )
      }
    }

  val MIGRATION_3_4: Migration =
    object : Migration(3, 4) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `playback_history` (
            `videoId` TEXT NOT NULL,
            `playedAtMs` INTEGER NOT NULL,
            `lastPositionMs` INTEGER NOT NULL,
            `durationMs` INTEGER NOT NULL,
            `playCount` INTEGER NOT NULL DEFAULT 1,
            PRIMARY KEY(`videoId`)
          )
          """.trimIndent()
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_playback_history_playedAtMs` ON `playback_history` (`playedAtMs`)"
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `favorites` (
            `videoId` TEXT NOT NULL,
            `addedAtMs` INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(`videoId`)
          )
          """.trimIndent()
        )
        db.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_favorites_addedAtMs` ON `favorites` (`addedAtMs`)"
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `resume_positions` (
            `videoId` TEXT NOT NULL,
            `positionMs` INTEGER NOT NULL,
            `durationMs` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(`videoId`)
          )
          """.trimIndent()
        )

        db.execSQL(
          """
          CREATE TABLE IF NOT EXISTS `folder_preferences` (
            `folderName` TEXT NOT NULL,
            `sortOption` TEXT,
            `layoutMode` TEXT,
            `isPinned` INTEGER NOT NULL DEFAULT 0,
            `isHidden` INTEGER NOT NULL DEFAULT 0,
            `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(`folderName`)
          )
          """.trimIndent()
        )

        // Backfill existing watch history, favorites, and resume timestamps without deleting data
        db.execSQL(
          """
          INSERT OR IGNORE INTO `playback_history` (`videoId`, `playedAtMs`, `lastPositionMs`, `durationMs`, `playCount`)
          SELECT `id`, `lastPlayedAtMs`, `lastPlayedPositionMs`, `durationMs`, 1
          FROM `videos`
          WHERE `lastPlayedAtMs` IS NOT NULL
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT OR IGNORE INTO `favorites` (`videoId`, `addedAtMs`)
          SELECT `id`, `dateAddedMs`
          FROM `videos`
          WHERE `isFavorite` = 1
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT OR IGNORE INTO `resume_positions` (`videoId`, `positionMs`, `durationMs`, `updatedAtMs`)
          SELECT `id`, `lastPlayedPositionMs`, `durationMs`, COALESCE(`lastPlayedAtMs`, `dateAddedMs`)
          FROM `videos`
          WHERE `lastPlayedPositionMs` > 0
          """.trimIndent()
        )
      }
    }

  val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

  private fun readTableColumns(db: SupportSQLiteDatabase, tableName: String): Set<String> {
    val cols = mutableSetOf<String>()
    db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
      val nameIndex = cursor.getColumnIndex("name")
      while (cursor.moveToNext()) {
        if (nameIndex >= 0) {
          cols += cursor.getString(nameIndex)
        }
      }
    }
    return cols
  }
}

object AuraDatabaseRecovery {
  private val SQLITE_MAGIC_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

  fun isValidSqliteHeader(dbFile: File): Boolean {
    if (!dbFile.exists() || dbFile.length() == 0L) return true
    if (dbFile.length() < SQLITE_MAGIC_HEADER.size) return false
    return runCatching {
        RandomAccessFile(dbFile, "r").use { raf ->
          val header = ByteArray(SQLITE_MAGIC_HEADER.size)
          val read = raf.read(header)
          read == SQLITE_MAGIC_HEADER.size && header.contentEquals(SQLITE_MAGIC_HEADER)
        }
      }
      .getOrDefault(false)
  }

  fun quarantineDatabaseFiles(dbFile: File): File? {
    if (!dbFile.exists()) {
      deleteSidecarFiles(dbFile)
      return null
    }
    val backupFile = File("${dbFile.path}.corrupt.${System.currentTimeMillis()}")
    val moved = runCatching { dbFile.renameTo(backupFile) }.getOrDefault(false)
    if (!moved) {
      runCatching { SQLiteDatabase.deleteDatabase(dbFile) }
      runCatching { dbFile.delete() }
    }
    deleteSidecarFiles(dbFile)
    return if (moved) backupFile else null
  }

  fun prepareDatabaseBeforeOpen(
    context: Context,
    dbName: String,
    errorHandler: ErrorHandler,
  ): Boolean {
    val dbFile = context.getDatabasePath(dbName)
    if (dbFile.exists() && dbFile.length() > 0L && !isValidSqliteHeader(dbFile)) {
      quarantineDatabaseFiles(dbFile)
      errorHandler.report(
        AppError.Unexpected(
          "Corrupted local database detected and rebuilt cleanly. Preferences in DataStore remain intact."
        )
      )
      return true
    }
    return false
  }

  private fun deleteSidecarFiles(dbFile: File) {
    listOf("-wal", "-shm", "-journal").forEach { suffix ->
      runCatching { File("${dbFile.path}$suffix").delete() }
    }
  }
}

class CorruptionRecoveringOpenHelperFactory(
  private val delegate: SupportSQLiteOpenHelper.Factory,
  private val errorHandler: ErrorHandler,
) : SupportSQLiteOpenHelper.Factory {

  override fun create(
    configuration: SupportSQLiteOpenHelper.Configuration
  ): SupportSQLiteOpenHelper {
    val originalCallback = configuration.callback
    val wrappedCallback =
      object : SupportSQLiteOpenHelper.Callback(originalCallback.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) {
          originalCallback.onConfigure(db)
        }

        override fun onCreate(db: SupportSQLiteDatabase) {
          originalCallback.onCreate(db)
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
          originalCallback.onUpgrade(db, oldVersion, newVersion)
        }

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
          originalCallback.onDowngrade(db, oldVersion, newVersion)
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
          originalCallback.onOpen(db)
        }

        override fun onCorruption(db: SupportSQLiteDatabase) {
          val path = db.path
          runCatching { db.close() }
          if (!path.isNullOrBlank()) {
            AuraDatabaseRecovery.quarantineDatabaseFiles(File(path))
          }
          errorHandler.report(
            AppError.Unexpected(
              "A damaged SQLite database file was quarantined and rebuilt cleanly."
            )
          )
        }
      }

    val wrappedConfig =
      SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
        .name(configuration.name)
        .callback(wrappedCallback)
        .noBackupDirectory(configuration.useNoBackupDirectory)
        .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
        .build()

    return delegate.create(wrappedConfig)
  }
}
