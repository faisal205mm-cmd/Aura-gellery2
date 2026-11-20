package com.example.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.database.dao.ExternalSubtitleDao
import com.example.database.dao.FavoriteDao
import com.example.database.dao.FolderPreferenceDao
import com.example.database.dao.PlaybackHistoryDao
import com.example.database.dao.PlaylistDao
import com.example.database.dao.ResumePositionDao
import com.example.database.dao.VideoDao
import com.example.database.entity.ExternalSubtitleEntity
import com.example.database.entity.FavoriteEntity
import com.example.database.entity.FolderPreferenceEntity
import com.example.database.entity.PlaybackHistoryEntity
import com.example.database.entity.PlaylistEntity
import com.example.database.entity.PlaylistVideoCrossRef
import com.example.database.entity.ResumePositionEntity
import com.example.database.entity.VideoEntity

@Database(
  entities = [
    VideoEntity::class,
    PlaylistEntity::class,
    PlaylistVideoCrossRef::class,
    ExternalSubtitleEntity::class,
    PlaybackHistoryEntity::class,
    FavoriteEntity::class,
    ResumePositionEntity::class,
    FolderPreferenceEntity::class,
  ],
  version = 4,
  exportSchema = false,
)
abstract class AuraDatabase : RoomDatabase() {
  abstract fun videoDao(): VideoDao

  abstract fun playlistDao(): PlaylistDao

  abstract fun externalSubtitleDao(): ExternalSubtitleDao

  abstract fun playbackHistoryDao(): PlaybackHistoryDao

  abstract fun favoriteDao(): FavoriteDao

  abstract fun resumePositionDao(): ResumePositionDao

  abstract fun folderPreferenceDao(): FolderPreferenceDao
}
