package com.example.domain.repository

import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState
import kotlinx.coroutines.flow.Flow

interface AiProviderConfigRepository {
  val state: Flow<AiProviderSettingsState>

  suspend fun setActiveProvider(provider: AiProvider)

  suspend fun saveProviderConfig(
    provider: AiProvider,
    apiKey: String,
    modelName: String,
    baseUrl: String,
    activateProvider: Boolean = true,
  )

  suspend fun clearProviderKey(provider: AiProvider)

  suspend fun resetAllAiConfig()
}
