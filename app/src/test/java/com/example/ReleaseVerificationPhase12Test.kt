package com.example

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.database.AuraDatabaseMigrations
import com.example.player.PipController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReleaseVerificationPhase12Test {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  @Test
  fun releaseBuildConfig_matchesConfiguredApplicationIdAppNameAndVersion() {
    assertEquals("com.auragellery.videoplayer", BuildConfig.APPLICATION_ID)
    assertEquals(1, BuildConfig.VERSION_CODE)
    assertEquals("1.0.0", BuildConfig.VERSION_NAME)
    assertEquals("Aura Gellery", context.getString(R.string.app_name))
    assertEquals("com.auragellery.videoplayer.action.PIP_CONTROL", PipController.ACTION_PIP_CONTROL)
  }

  @Test
  fun launcherAdaptiveIconAndMonochromeAssets_resolveCleanly() {
    val launcherDrawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
    val roundDrawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round)
    val monochromeDrawable = ContextCompat.getDrawable(context, R.drawable.ic_launcher_monochrome)

    assertNotNull(launcherDrawable)
    assertNotNull(roundDrawable)
    assertNotNull(monochromeDrawable)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      assertTrue(launcherDrawable is AdaptiveIconDrawable)
      assertTrue(roundDrawable is AdaptiveIconDrawable)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun manifestConfiguration_exposesPlayerPipAndMediaPlaybackForegroundService() {
    val pm = context.packageManager
    val pkgInfo =
      pm.getPackageInfo(
        context.packageName,
        PackageManager.GET_ACTIVITIES or
          PackageManager.GET_SERVICES or
          PackageManager.GET_PERMISSIONS,
      )

    val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
    assertTrue(permissions.contains(android.Manifest.permission.INTERNET))
    assertTrue(permissions.contains(android.Manifest.permission.FOREGROUND_SERVICE))
    assertTrue(permissions.contains(android.Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK))
    assertTrue(permissions.contains(android.Manifest.permission.READ_MEDIA_VIDEO))

    val services = pkgInfo.services?.toList().orEmpty()
    val mediaService = services.firstOrNull { it.name == "com.example.media.MediaPlaybackService" }
    assertNotNull(mediaService)
    assertEquals(
      ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
      mediaService!!.foregroundServiceType,
    )
  }

  @Test
  fun roomMigrationFromV1ToV4_preservesUserWatchHistoryFavoritesAndResumePositions() {
    val factory = FrameworkSQLiteOpenHelperFactory()
    val callback =
      object : SupportSQLiteOpenHelper.Callback(4) {
        override fun onCreate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE `videos` (
              `id` TEXT NOT NULL PRIMARY KEY,
              `title` TEXT NOT NULL,
              `uri` TEXT NOT NULL,
              `mimeType` TEXT NOT NULL,
              `durationMs` INTEGER NOT NULL,
              `sizeBytes` INTEGER NOT NULL,
              `width` INTEGER NOT NULL,
              `height` INTEGER NOT NULL,
              `folderName` TEXT NOT NULL,
              `dateAddedMs` INTEGER NOT NULL,
              `lastPlayedPositionMs` INTEGER NOT NULL,
              `lastPlayedAtMs` INTEGER,
              `isFavorite` INTEGER NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            INSERT INTO `videos` VALUES (
              'vid_preserve_1', 'Sunset Reel', 'content://media/external/video/media/99', 'video/mp4',
              120000, 4096000, 1280, 720, 'Camera', 1700000000000, 45000, 1700000500000, 1
            )
            """.trimIndent()
          )
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      }

    val helper =
      factory.create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(null)
          .callback(callback)
          .build()
      )
    val db = helper.writableDatabase
    AuraDatabaseMigrations.ALL_MIGRATIONS.forEach { it.migrate(db) }

    db.query("SELECT videoId, lastPositionMs FROM playback_history WHERE videoId = 'vid_preserve_1'").use { c ->
      assertTrue(c.moveToFirst())
      assertEquals(45000L, c.getLong(1))
    }
    db.query("SELECT videoId FROM favorites WHERE videoId = 'vid_preserve_1'").use { c ->
      assertTrue(c.moveToFirst())
    }
    db.query("SELECT positionMs FROM resume_positions WHERE videoId = 'vid_preserve_1'").use { c ->
      assertTrue(c.moveToFirst())
      assertEquals(45000L, c.getLong(0))
    }
    helper.close()
  }
}
