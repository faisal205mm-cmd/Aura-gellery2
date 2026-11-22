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
    defaultRestModel = "gemini-3.8-flash",
    defaultBaseUrl = "https://generativelanguage.googleapis.com",
    suggestedModels = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"),
    requiresApiKey = false,
    supportsCustomBaseUrl = false,
    supportsVision = true,
    keyHint = "AIza... (optional — leave blank for built-in Gemini)",
  ),
  OPENAI(
    id = "openai",
    displayName = "ChatGPT",
    defaultModel = "gpt-6-luna",
    defaultRestModel = "gpt-6-luna",
    defaultBaseUrl = "https://api.openai.com/v1",
    suggestedModels = listOf("gpt-6-luna", "gpt-6.2-sol", "gpt-5.4", "gpt-5-mini"),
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
    defaultModel = "gemma3",
    defaultRestModel = "gemma3",
    defaultBaseUrl = "http://127.0.0.1:11434",
    suggestedModels = listOf("gemma3", "gemma4", "qwen3-vl", "qwen3.5", "llama3.2"),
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
    suggestedModels =
      listOf(
        "llama-3.3-70b-versatile",
        "llama-3.1-8b-instant",
        "openai/gpt-oss-120b",
        "openai/gpt-oss-20b",
      ),
    requiresApiKey = true,
    supportsCustomBaseUrl = true,
    supportsVision = false,
    keyHint = "API key (Groq, OpenRouter, Together, LM Studio...)",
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

  fun effectiveModelName(): String = normalizeProviderModelName(provider, modelName)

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
    val model = entry.effectiveModelName()
    return when (activeProvider) {
      AiProvider.GEMINI ->
        if (entry.hasApiKey) "Gemini ($model)" else "Gemini ($model • Built-in)"
      AiProvider.OPENAI -> "ChatGPT ($model)"
      AiProvider.DEEPSEEK -> "DeepSeek ($model)"
      AiProvider.OLLAMA -> "Ollama ($model)"
      AiProvider.CUSTOM_OPENAI -> "$model (Custom)"
    }
  }
}

fun sanitizeApiKeyInput(raw: String): String =
  raw.replace("\r", "").replace("\n", "").trim()

fun isValidHttpHeaderSecret(key: String): Boolean {
  val sanitized = sanitizeApiKeyInput(key)
  if (sanitized.isEmpty()) return true
  return sanitized.all { ch -> !ch.isISOControl() && ch.code in 0x20..0x7E }
}

fun normalizeAiEndpointUrl(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return ""
  return trimmed.trimEnd('/')
}

fun normalizeProviderModelName(provider: AiProvider, rawModel: String): String {
  val clean = rawModel.trim()
  if (clean.isEmpty()) return provider.defaultModel
  val lower = clean.lowercase()
  return when (provider) {
    AiProvider.GEMINI -> {
      if (
        lower == "gemini-pro" ||
          lower.startsWith("gemini-1.") ||
          lower.startsWith("gemini-2.")
      ) {
        provider.defaultModel
      } else {
        clean
      }
    }
    AiProvider.OPENAI -> {
      if (
        lower == "gpt-4o" ||
          lower == "gpt-4o-mini" ||
          lower == "gpt-4.1" ||
          lower == "gpt-4.1-mini" ||
          lower == "o4-mini"
      ) {
        provider.defaultModel
      } else {
        clean
      }
    }
    AiProvider.OLLAMA -> {
      if (lower == "llama3.2-vision" || lower == "llava") {
        provider.defaultModel
      } else {
        clean
      }
    }
    AiProvider.CUSTOM_OPENAI -> {
      if (lower == "grok-2-latest" || lower == "openai/gpt-4o-mini") {
        provider.defaultModel
      } else {
        clean
      }
    }
    AiProvider.DEEPSEEK -> clean
  }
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
