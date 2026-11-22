package com.example.ai

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.repository.AiProviderConfigRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton
import okhttp3.OkHttpClient

private val Context.auraAiCredentialsDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "aura_ai_credentials")

@Module
@InstallIn(SingletonComponent::class)
abstract class AiModule {

  @Binds
  @Singleton
  abstract fun bindVideoAiAssistant(impl: GeminiVideoAssistant): VideoAiAssistant

  @Binds
  @Singleton
  abstract fun bindAiProviderConfigRepository(
    impl: AiProviderConfigRepositoryImpl
  ): AiProviderConfigRepository

  companion object {
    @Provides
    @Singleton
    @Named("ai_credentials_datastore")
    fun provideAiCredentialsDataStore(
      @ApplicationContext context: Context
    ): DataStore<Preferences> = context.auraAiCredentialsDataStore

    @Provides
    @Singleton
    fun provideAiOkHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
  }
}
