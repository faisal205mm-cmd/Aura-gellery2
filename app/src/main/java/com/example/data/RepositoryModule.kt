package com.example.data

import com.example.data.repository.FolderPreferenceRepositoryImpl
import com.example.data.repository.PlaylistRepositoryImpl
import com.example.data.repository.VideoRepositoryImpl
import com.example.domain.repository.FolderPreferenceRepository
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.VideoRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

  @Binds
  @Singleton
  abstract fun bindVideoRepository(impl: VideoRepositoryImpl): VideoRepository

  @Binds
  @Singleton
  abstract fun bindPlaylistRepository(impl: PlaylistRepositoryImpl): PlaylistRepository

  @Binds
  @Singleton
  abstract fun bindFolderPreferenceRepository(
    impl: FolderPreferenceRepositoryImpl
  ): FolderPreferenceRepository
}
