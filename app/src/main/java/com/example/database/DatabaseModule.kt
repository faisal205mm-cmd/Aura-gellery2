package com.example.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.example.database.dao.ExternalSubtitleDao
import com.example.database.dao.FavoriteDao
import com.example.database.dao.FolderPreferenceDao
import com.example.database.dao.PlaybackHistoryDao
import com.example.database.dao.PlaylistDao
import com.example.database.dao.ResumePositionDao
import com.example.database.dao.VideoDao
import com.example.utils.ErrorHandler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

  const val DATABASE_NAME = "aura_gallery.db"

  @Provides
  @Singleton
  fun provideAuraDatabase(
    @ApplicationContext context: Context,
    errorHandler: ErrorHandler,
  ): AuraDatabase {
    AuraDatabaseRecovery.prepareDatabaseBeforeOpen(context, DATABASE_NAME, errorHandler)
    val recoveringFactory =
      CorruptionRecoveringOpenHelperFactory(
        delegate = FrameworkSQLiteOpenHelperFactory(),
        errorHandler = errorHandler,
      )
    return Room.databaseBuilder(context, AuraDatabase::class.java, DATABASE_NAME)
      .openHelperFactory(recoveringFactory)
      .addMigrations(*AuraDatabaseMigrations.ALL_MIGRATIONS)
      .build()
  }

  @Provides fun provideVideoDao(database: AuraDatabase): VideoDao = database.videoDao()

  @Provides fun providePlaylistDao(database: AuraDatabase): PlaylistDao = database.playlistDao()

  @Provides
  fun provideExternalSubtitleDao(database: AuraDatabase): ExternalSubtitleDao =
    database.externalSubtitleDao()

  @Provides
  fun providePlaybackHistoryDao(database: AuraDatabase): PlaybackHistoryDao =
    database.playbackHistoryDao()

  @Provides fun provideFavoriteDao(database: AuraDatabase): FavoriteDao = database.favoriteDao()

  @Provides
  fun provideResumePositionDao(database: AuraDatabase): ResumePositionDao =
    database.resumePositionDao()

  @Provides
  fun provideFolderPreferenceDao(database: AuraDatabase): FolderPreferenceDao =
    database.folderPreferenceDao()
}
