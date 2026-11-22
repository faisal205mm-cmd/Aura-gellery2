package com.example.domain.model

import java.net.URI

enum class AiProvider(
  val id: String,
  val displayName: String,
  val defaultModel: String,
  val defaultRestModel: String,
  val defaultBaseUrl: String,
  val suggestedModels: List<String>,
  val requiresApiKey: Boolean,
  val supportsCustomBaseUrl: Boolean,
  val supportsVision: Boolean,
  val keyHint: String,
) {
  GEMINI(
    id = "gemini",
    displayName = "Gemini",
    defaultModel = "gemini-3.8-flash",
    defaultRestModel = "gemini-2.5-flash",
    defaultBaseUrl = "https://generativelanguage.googleapis.com",
    suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
    requiresApiKey = false,
    supportsCustomBaseUrl = false,
    supportsVision = true,
    keyHint = "AIza... (optional — leave blank for built-in Gemini)",
  ),
  OPENAI(
    id = "openai",
    displayName = "ChatGPT",
    defaultModel = "gpt-4o-mini",
    defaultRestModel = "gpt-4o-mini",
    defaultBaseUrl = "https://api.openai.com/v1",
    suggestedModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "o4-mini"),
    requiresApiKey = true,
    supportsCustomBaseUrl = true,
    supportsVision = true,
    keyHint = "sk-...",
  ),
  DEEPSEEK(
    id = "deepseek",
    displayName = "DeepSeek",
    defaultModel = "deepseek-chat",
    defaultRestModel = "deepseek-chat",
    defaultBaseUrl = "https://api.deepseek.com",
    suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
    requiresApiKey = true,
    supportsCustomBaseUrl = true,
    supportsVision = false,
    keyHint = "sk-...",
  ),
  OLLAMA(
    id = "ollama",
    displayName = "Ollama",
    defaultModel = "llama3.2-vision",
    defaultRestModel = "llama3.2-vision",
    defaultBaseUrl = "http://127.0.0.1:11434",
    suggestedModels = listOf("llama3.2-vision", "llama3.2", "qwen2.5", "gemma3", "llava"),
    requiresApiKey = false,
    supportsCustomBaseUrl = true,
    supportsVision = true,
    keyHint = "Optional Bearer key for remote Ollama / proxy",
  ),
  CUSTOM_OPENAI(
    id = "custom_openai",
    displayName = "Custom API",
    defaultModel = "llama-3.3-70b-versatile",
    defaultRestModel = "llama-3.3-70b-versatile",
    defaultBaseUrl = "https://api.groq.com/openai/v1",
    suggestedModels = listOf("llama-3.3-70b-versatile", "grok-2-latest", "openai/gpt-4o-mini"),
    requiresApiKey = true,
    supportsCustomBaseUrl = true,
    supportsVision = false,
    keyHint = "API key (Groq, OpenRouter, xAI, Together, LM Studio...)",
  );

  companion object {
    fun fromId(rawId: String?): AiProvider =
      entries.firstOrNull { it.id.equals(rawId?.trim(), ignoreCase = true) } ?: GEMINI
  }
}

data class ProviderCredentialEntry(
  val provider: AiProvider,
  val apiKey: String = "",
  val modelName: String = provider.defaultModel,
  val baseUrl: String = provider.defaultBaseUrl,
) {
  val hasApiKey: Boolean
    get() = apiKey.isNotBlank()

  val isConfigured: Boolean
    get() =
      when (provider) {
        AiProvider.GEMINI -> true
        AiProvider.OLLAMA -> isValidAiEndpointUrl(baseUrl)
        AiProvider.OPENAI,
        AiProvider.DEEPSEEK,
        AiProvider.CUSTOM_OPENAI -> hasApiKey && isValidAiEndpointUrl(baseUrl)
      }

  val hasCustomSettings: Boolean
    get() =
      when (provider) {
        AiProvider.GEMINI -> hasApiKey
        AiProvider.OLLAMA -> baseUrl.trim() != provider.defaultBaseUrl || hasApiKey
        else -> hasApiKey
      }

  fun effectiveModelName(): String {
    val clean = modelName.trim()
    return when {
      provider == AiProvider.GEMINI && hasApiKey ->
        clean.takeIf { it.isNotEmpty() && it != provider.defaultModel } ?: provider.defaultRestModel
      clean.isNotEmpty() -> clean
      else -> provider.defaultModel
    }
  }

  fun effectiveBaseUrl(): String =
    normalizeAiEndpointUrl(baseUrl).ifEmpty { provider.defaultBaseUrl }

  fun maskedKeyPreview(): String {
    val trimmed = apiKey.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length <= 8) return "••••${trimmed.takeLast(2)}"
    return "${trimmed.take(3)}••••${trimmed.takeLast(4)}"
  }
}

data class AiProviderSettingsState(
  val activeProvider: AiProvider = AiProvider.GEMINI,
  val entries: Map<AiProvider, ProviderCredentialEntry> =
    AiProvider.entries.associateWith { ProviderCredentialEntry(it) },
) {
  fun entryFor(provider: AiProvider): ProviderCredentialEntry =
    entries[provider] ?: ProviderCredentialEntry(provider)

  fun activeEntry(): ProviderCredentialEntry = entryFor(activeProvider)

  fun configuredProviders(): List<AiProvider> =
    AiProvider.entries.filter { entryFor(it).isConfigured }

  fun activeModeBadge(): String {
    val entry = activeEntry()
    return when (activeProvider) {
      AiProvider.GEMINI ->
        if (entry.hasApiKey) "Gemini (${entry.effectiveModelName()})"
        else "Gemini (Built-in AI)"
      AiProvider.OPENAI -> "ChatGPT (${entry.effectiveModelName()})"
      AiProvider.DEEPSEEK -> "DeepSeek (${entry.effectiveModelName()})"
      AiProvider.OLLAMA -> "Ollama (${entry.effectiveModelName()})"
      AiProvider.CUSTOM_OPENAI -> "${entry.effectiveModelName()} (Custom)"
    }
  }
}

fun normalizeAiEndpointUrl(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return ""
  return trimmed.trimEnd('/')
}

fun isValidAiEndpointUrl(raw: String): Boolean {
  val normalized = normalizeAiEndpointUrl(raw)
  if (normalized.isEmpty()) return false
  return runCatching {
    val uri = URI(normalized)
    val scheme = uri.scheme?.lowercase()
    (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
  }
    .getOrDefault(false)
}
