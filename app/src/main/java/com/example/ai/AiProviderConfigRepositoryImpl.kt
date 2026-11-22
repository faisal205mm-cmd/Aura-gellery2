package com.example.ai

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState
import com.example.domain.model.ProviderCredentialEntry
import com.example.domain.model.normalizeAiEndpointUrl
import com.example.domain.repository.AiProviderConfigRepository
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

@Singleton
class AiProviderConfigRepositoryImpl
@Inject
constructor(
  @param:Named("ai_credentials_datastore") private val dataStore: DataStore<Preferences>,
  private val apiKeyCipher: ApiKeyCipher,
) : AiProviderConfigRepository {

  companion object {
    private const val TAG = "AiProviderConfigRepo"
    private val KEY_ACTIVE_PROVIDER = stringPreferencesKey("ai_active_provider")

    private fun apiKeyPref(provider: AiProvider) = stringPreferencesKey("ai_key_${provider.id}")

    private fun modelPref(provider: AiProvider) = stringPreferencesKey("ai_model_${provider.id}")

    private fun baseUrlPref(provider: AiProvider) =
      stringPreferencesKey("ai_base_url_${provider.id}")
  }

  override val state: Flow<AiProviderSettingsState> =
    dataStore.data
      .catch { exception ->
        if (exception is IOException) {
          Log.e(TAG, "Error reading AI provider preferences", exception)
          emit(emptyPreferences())
        } else {
          throw exception
        }
      }
      .map { prefs ->
        val activeProvider = AiProvider.fromId(prefs[KEY_ACTIVE_PROVIDER])
        val entries =
          AiProvider.entries.associateWith { provider ->
            val encryptedKey = prefs[apiKeyPref(provider)].orEmpty()
            val decryptedKey = apiKeyCipher.decrypt(encryptedKey)
            val storedModel = prefs[modelPref(provider)]?.trim().orEmpty()
            val storedBaseUrl = prefs[baseUrlPref(provider)]?.trim().orEmpty()
            ProviderCredentialEntry(
              provider = provider,
              apiKey = decryptedKey,
              modelName =
                com.example.domain.model.normalizeProviderModelName(provider, storedModel),
              baseUrl = normalizeAiEndpointUrl(storedBaseUrl).ifEmpty { provider.defaultBaseUrl },
            )
          }
        AiProviderSettingsState(activeProvider = activeProvider, entries = entries)
      }

  override suspend fun setActiveProvider(provider: AiProvider) {
    dataStore.edit { prefs -> prefs[KEY_ACTIVE_PROVIDER] = provider.id }
  }

  override suspend fun saveProviderConfig(
    provider: AiProvider,
    apiKey: String,
    modelName: String,
    baseUrl: String,
    activateProvider: Boolean,
  ) {
    val cleanKey = com.example.domain.model.sanitizeApiKeyInput(apiKey)
    val cleanModel =
      com.example.domain.model.normalizeProviderModelName(provider, modelName)
    val cleanBaseUrl = normalizeAiEndpointUrl(baseUrl).ifEmpty { provider.defaultBaseUrl }

    dataStore.edit { prefs ->
      if (cleanKey.isEmpty()) {
        prefs.remove(apiKeyPref(provider))
      } else {
        prefs[apiKeyPref(provider)] = apiKeyCipher.encrypt(cleanKey)
      }
      prefs[modelPref(provider)] = cleanModel
      if (provider.supportsCustomBaseUrl) {
        prefs[baseUrlPref(provider)] = cleanBaseUrl
      } else {
        prefs.remove(baseUrlPref(provider))
      }
      if (activateProvider) {
        prefs[KEY_ACTIVE_PROVIDER] = provider.id
      }
    }
  }

  override suspend fun clearProviderKey(provider: AiProvider) {
    dataStore.edit { prefs ->
      prefs.remove(apiKeyPref(provider))
      if (prefs[KEY_ACTIVE_PROVIDER] == provider.id && provider.requiresApiKey) {
        prefs[KEY_ACTIVE_PROVIDER] = AiProvider.GEMINI.id
      }
    }
  }

  override suspend fun resetAllAiConfig() {
    dataStore.edit { prefs -> prefs.clear() }
  }
}
