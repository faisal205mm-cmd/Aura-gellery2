package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.ExternalAiProviderClient
import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoSortOption
import com.example.domain.model.isValidAiEndpointUrl
import com.example.domain.model.isValidHttpHeaderSecret
import com.example.domain.model.normalizeAiEndpointUrl
import com.example.domain.model.sanitizeApiKeyInput
import com.example.domain.repository.AiProviderConfigRepository
import com.example.domain.repository.FolderPreferenceRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.player.ResolutionSupportReport
import com.example.utils.AppResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel
@Inject
constructor(
  private val settingsRepository: SettingsRepository,
  private val videoRepository: VideoRepository,
  private val folderPreferenceRepository: FolderPreferenceRepository,
  private val aiProviderConfigRepository: AiProviderConfigRepository,
  private val externalAiProviderClient: ExternalAiProviderClient,
  val capabilityReport: ResolutionSupportReport,
) : ViewModel() {

  val settings: StateFlow<PlaybackSettings> =
    settingsRepository.settings.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = PlaybackSettings(),
    )

  val aiConfigState: StateFlow<AiProviderSettingsState> =
    aiProviderConfigRepository.state.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = AiProviderSettingsState(),
    )

  private val _aiFeedbackMessage = MutableStateFlow<String?>(null)
  val aiFeedbackMessage: StateFlow<String?> = _aiFeedbackMessage.asStateFlow()

  private val _aiFeedbackIsError = MutableStateFlow(false)
  val aiFeedbackIsError: StateFlow<Boolean> = _aiFeedbackIsError.asStateFlow()

  private val _ollamaModels = MutableStateFlow<List<String>>(emptyList())
  val ollamaModels: StateFlow<List<String>> = _ollamaModels.asStateFlow()

  private val _isFetchingOllamaModels = MutableStateFlow(false)
  val isFetchingOllamaModels: StateFlow<Boolean> = _isFetchingOllamaModels.asStateFlow()

  private val _isTestingAiConnection = MutableStateFlow(false)
  val isTestingAiConnection: StateFlow<Boolean> = _isTestingAiConnection.asStateFlow()

  private val _historyClearedBanner = MutableStateFlow(false)
  val historyClearedBanner: StateFlow<Boolean> = _historyClearedBanner.asStateFlow()

  private val _settingsResetBanner = MutableStateFlow(false)
  val settingsResetBanner: StateFlow<Boolean> = _settingsResetBanner.asStateFlow()

  fun selectActiveAiProvider(provider: AiProvider) {
    viewModelScope.launch {
      aiProviderConfigRepository.setActiveProvider(provider)
      _aiFeedbackIsError.value = false
      val entry = aiConfigState.value.entryFor(provider)
      _aiFeedbackMessage.value =
        when {
          provider == AiProvider.GEMINI && !entry.hasApiKey ->
            "Active AI: Gemini (${entry.effectiveModelName()} • Built-in AI ready)"
          entry.isConfigured ->
            "Active AI: ${provider.displayName} (${entry.effectiveModelName()})"
          else ->
            "${provider.displayName} selected — enter API key below to activate."
        }
    }
  }

  fun saveAiProviderConfig(
    provider: AiProvider,
    apiKey: String,
    modelName: String,
    baseUrl: String,
  ) {
    val cleanKey = sanitizeApiKeyInput(apiKey)
    val cleanBaseUrl = normalizeAiEndpointUrl(baseUrl).ifEmpty { provider.defaultBaseUrl }
    val cleanModel =
      com.example.domain.model.normalizeProviderModelName(provider, modelName)

    if (provider.requiresApiKey && cleanKey.isEmpty()) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value = "Please enter an API key for ${provider.displayName}."
      return
    }
    if (!isValidHttpHeaderSecret(cleanKey)) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value =
        "The ${provider.displayName} API key contains invalid spaces or control characters."
      return
    }
    if (provider.supportsCustomBaseUrl && !isValidAiEndpointUrl(cleanBaseUrl)) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value =
        "Please enter a valid http:// or https:// URL for ${provider.displayName}."
      return
    }

    viewModelScope.launch {
      aiProviderConfigRepository.saveProviderConfig(
        provider = provider,
        apiKey = cleanKey,
        modelName = cleanModel,
        baseUrl = cleanBaseUrl,
        activateProvider = true,
      )
      _aiFeedbackIsError.value = false
      _aiFeedbackMessage.value =
        when {
          provider == AiProvider.GEMINI && cleanKey.isEmpty() ->
            "Gemini ($cleanModel) active using built-in AI (no API key needed)."
          else ->
            "${provider.displayName} ($cleanModel) saved & activated — ready in the video Gemini chat bar."
        }
    }
  }

  fun testAiConnection(
    provider: AiProvider,
    apiKey: String,
    modelName: String,
    baseUrl: String,
  ) {
    val cleanKey = sanitizeApiKeyInput(apiKey)
    val cleanBaseUrl = normalizeAiEndpointUrl(baseUrl).ifEmpty { provider.defaultBaseUrl }
    val cleanModel =
      com.example.domain.model.normalizeProviderModelName(provider, modelName)

    if (provider == AiProvider.GEMINI && cleanKey.isEmpty()) {
      _aiFeedbackIsError.value = false
      _aiFeedbackMessage.value =
        "Built-in Gemini AI ($cleanModel) is active. Enter an AIza key above if you want to test a custom key."
      return
    }
    if (provider.requiresApiKey && cleanKey.isEmpty()) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value = "Enter your ${provider.displayName} API key first to test it."
      return
    }
    if (!isValidHttpHeaderSecret(cleanKey)) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value =
        "The ${provider.displayName} API key contains invalid characters."
      return
    }
    if (provider.supportsCustomBaseUrl && !isValidAiEndpointUrl(cleanBaseUrl)) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value =
        "Please enter a valid http:// or https:// URL for ${provider.displayName}."
      return
    }

    viewModelScope.launch {
      _isTestingAiConnection.value = true
      val result =
        externalAiProviderClient.testConnection(
          com.example.domain.model.ProviderCredentialEntry(
            provider = provider,
            apiKey = cleanKey,
            modelName = cleanModel,
            baseUrl = cleanBaseUrl,
          )
        )
      _isTestingAiConnection.value = false
      result.fold(
        onSuccess = { message ->
          _aiFeedbackIsError.value = false
          _aiFeedbackMessage.value = message
        },
        onFailure = { err ->
          _aiFeedbackIsError.value = true
          _aiFeedbackMessage.value =
            err.localizedMessage ?: "Failed to verify ${provider.displayName} connection."
        },
      )
    }
  }

  fun clearAiProviderKey(provider: AiProvider) {
    viewModelScope.launch {
      aiProviderConfigRepository.clearProviderKey(provider)
      _aiFeedbackIsError.value = false
      _aiFeedbackMessage.value =
        if (provider == AiProvider.GEMINI) {
          "Custom Gemini key cleared — reverted to built-in Gemini AI."
        } else {
          "Cleared ${provider.displayName} API key."
        }
    }
  }

  fun fetchOllamaModels(baseUrl: String, apiKey: String) {
    val targetUrl = normalizeAiEndpointUrl(baseUrl).ifEmpty { AiProvider.OLLAMA.defaultBaseUrl }
    if (!isValidAiEndpointUrl(targetUrl)) {
      _aiFeedbackIsError.value = true
      _aiFeedbackMessage.value = "Enter a valid Ollama URL (e.g. http://192.168.1.10:11434)."
      return
    }
    viewModelScope.launch {
      _isFetchingOllamaModels.value = true
      val result = externalAiProviderClient.fetchOllamaModels(targetUrl, apiKey)
      _isFetchingOllamaModels.value = false
      result.fold(
        onSuccess = { models ->
          _ollamaModels.value = models
          _aiFeedbackIsError.value = false
          _aiFeedbackMessage.value =
            if (models.isEmpty()) {
              "Connected to Ollama, but no downloaded models were found."
            } else {
              "Connected to Ollama (${models.size} model${if (models.size == 1) "" else "s"} found)."
            }
        },
        onFailure = { error ->
          _aiFeedbackIsError.value = true
          _aiFeedbackMessage.value =
            error.localizedMessage ?: "Could not connect to Ollama server at $targetUrl."
        },
      )
    }
  }

  fun dismissAiFeedback() {
    _aiFeedbackMessage.value = null
  }

  fun setThemeMode(mode: ThemeMode) {
    viewModelScope.launch { settingsRepository.setThemeMode(mode) }
  }

  fun setDynamicColor(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
  }

  fun setResumePlayback(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setResumePlayback(enabled) }
  }

  fun setAutoPlayNext(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setAutoPlayNext(enabled) }
  }

  fun setBackgroundAudioPlayback(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setBackgroundAudioPlayback(enabled) }
  }

  fun setAutoEnterPipOnHome(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setAutoEnterPipOnHome(enabled) }
  }

  fun setDefaultPlaybackSpeed(speed: Float) {
    viewModelScope.launch { settingsRepository.setDefaultPlaybackSpeed(speed) }
  }

  fun setDefaultAspectMode(mode: AspectResizeMode) {
    viewModelScope.launch { settingsRepository.setDefaultAspectMode(mode) }
  }

  fun setDoubleTapSeekSeconds(seconds: Int) {
    viewModelScope.launch { settingsRepository.setDoubleTapSeekSeconds(seconds) }
  }

  fun setControlsAutoHideSeconds(seconds: Int) {
    viewModelScope.launch { settingsRepository.setControlsAutoHideSeconds(seconds) }
  }

  fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
    viewModelScope.launch { settingsRepository.setLibraryLayoutMode(mode) }
  }

  fun setDefaultSortOption(option: VideoSortOption) {
    viewModelScope.launch { settingsRepository.setDefaultSortOption(option) }
  }

  fun setGestureControlsEnabled(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setGestureControlsEnabled(enabled) }
  }

  fun setGestureSensitivity(sensitivity: GestureSensitivity) {
    viewModelScope.launch { settingsRepository.setGestureSensitivity(sensitivity) }
  }

  fun setLongPressSpeed(speed: Float) {
    viewModelScope.launch { settingsRepository.setLongPressSpeed(speed) }
  }

  fun setRememberBrightness(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setRememberBrightness(enabled) }
  }

  fun resetPreferredBrightness() {
    viewModelScope.launch { settingsRepository.setPreferredBrightness(-1f) }
  }

  fun setSubtitlesEnabled(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setSubtitlesEnabled(enabled) }
  }

  fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    viewModelScope.launch { settingsRepository.setSubtitleFontSize(fontSize) }
  }

  fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    viewModelScope.launch { settingsRepository.setSubtitleTextColor(textColor) }
  }

  fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    viewModelScope.launch { settingsRepository.setSubtitleBackgroundStyle(style) }
  }

  fun setPreferredAudioLanguage(languageCode: String?) {
    viewModelScope.launch { settingsRepository.setPreferredAudioLanguage(languageCode) }
  }

  fun setPreferSoftwareDecoder(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setPreferSoftwareDecoder(enabled) }
  }

  fun clearWatchHistory() {
    viewModelScope.launch {
      if (videoRepository.clearWatchHistory() is AppResult.Success) {
        _historyClearedBanner.value = true
      }
    }
  }

  fun resetAllSettingsToDefaults() {
    viewModelScope.launch {
      settingsRepository.resetToDefaults()
      folderPreferenceRepository.clearAllPreferences()
      _settingsResetBanner.value = true
    }
  }

  fun dismissHistoryClearedBanner() {
    _historyClearedBanner.value = false
  }
}
