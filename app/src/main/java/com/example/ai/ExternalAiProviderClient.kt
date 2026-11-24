package com.example.ai

import com.example.domain.model.AiProvider
import com.example.domain.model.ProviderCredentialEntry
import com.example.domain.model.isValidAiEndpointUrl
import com.example.domain.model.isValidHttpHeaderSecret
import com.example.domain.model.normalizeAiEndpointUrl
import com.example.domain.model.sanitizeApiKeyInput
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Singleton
class ExternalAiProviderClient
@Inject
constructor(
  private val okHttpClient: OkHttpClient,
) {

  companion object {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val jsonParser = Json { ignoreUnknownKeys = true }
    private val OPENAI_MODEL_FALLBACK_CHAIN = listOf("gpt-5-mini", "gpt-4.1-mini", "gpt-4o-mini")
    private val RETRY_IN_SECONDS_REGEX = Regex("""try again in\s+(\d+(?:\.\d+)?)\s*s""", RegexOption.IGNORE_CASE)
    private val RETRY_IN_MS_REGEX = Regex("""try again in\s+(\d+)\s*ms""", RegexOption.IGNORE_CASE)
    private const val MAX_RETRY_DELAY_MS = 4_500L
    private const val DEFAULT_RETRY_DELAY_MS = 1_500L
  }

  fun streamResponse(
    entry: ProviderCredentialEntry,
    promptText: String,
    history: List<AiChatTurn>,
    imageBase64: String? = null,
    imageBase64List: List<String> = listOfNotNull(imageBase64),
  ): Flow<GeminiStreamEvent> =
    flow {
      val baseUrl = entry.effectiveBaseUrl()
      if (!isValidAiEndpointUrl(baseUrl)) {
        emit(
          GeminiStreamEvent.Error(
            "Invalid ${entry.provider.displayName} server URL. Check your API Base URL in Settings."
          )
        )
        return@flow
      }

      val cleanKey = sanitizeApiKeyInput(entry.apiKey)
      if (entry.provider.requiresApiKey && cleanKey.isEmpty()) {
        emit(
          GeminiStreamEvent.Error(
            "${entry.provider.displayName} API key is empty. Add your API key in Settings."
          )
        )
        return@flow
      }
      if (!isValidHttpHeaderSecret(cleanKey)) {
        emit(
          GeminiStreamEvent.Error(
            "${entry.provider.displayName} API key contains invalid characters or spaces. Re-paste your key cleanly in Settings."
          )
        )
        return@flow
      }

      val sanitizedEntry = entry.copy(apiKey = cleanKey, baseUrl = baseUrl)
      val cleanImages = imageBase64List.filter { it.isNotBlank() }
      when (sanitizedEntry.provider) {
        AiProvider.GEMINI ->
          streamGeminiRest(sanitizedEntry, promptText, history, cleanImages).collect { emit(it) }
        AiProvider.OPENAI,
        AiProvider.DEEPSEEK,
        AiProvider.CUSTOM_OPENAI ->
          streamOpenAiCompatible(sanitizedEntry, promptText, history, cleanImages).collect {
            emit(it)
          }
        AiProvider.OLLAMA ->
          streamOllama(sanitizedEntry, promptText, history, cleanImages).collect { emit(it) }
      }
    }
      .flowOn(Dispatchers.IO)

  suspend fun testConnection(entry: ProviderCredentialEntry): Result<String> =
    withContext(Dispatchers.IO) {
      val cleanBase = entry.effectiveBaseUrl()
      val cleanKey = sanitizeApiKeyInput(entry.apiKey)
      if (!isValidAiEndpointUrl(cleanBase)) {
        return@withContext Result.failure(
          IllegalArgumentException("Invalid http:// or https:// URL for ${entry.provider.displayName}.")
        )
      }
      if (entry.provider.requiresApiKey && cleanKey.isEmpty()) {
        return@withContext Result.failure(
          IllegalArgumentException("Enter your ${entry.provider.displayName} API key before testing.")
        )
      }
      if (!isValidHttpHeaderSecret(cleanKey)) {
        return@withContext Result.failure(
          IllegalArgumentException("API key contains invalid control or non-ASCII characters.")
        )
      }

      if (entry.provider == AiProvider.OLLAMA) {
        return@withContext fetchOllamaModels(cleanBase, cleanKey).map { models ->
          if (models.isEmpty()) {
            "Connected to Ollama at $cleanBase (no models pulled yet)."
          } else {
            "Connected to Ollama (${models.size} model${if (models.size == 1) "" else "s"} ready)."
          }
        }
      }

      val requestBuilder = Request.Builder().get()
      when (entry.provider) {
        AiProvider.GEMINI -> {
          requestBuilder
            .url("$cleanBase/v1beta/models")
            .addHeader("x-goog-api-key", cleanKey)
        }
        AiProvider.OPENAI,
        AiProvider.DEEPSEEK,
        AiProvider.CUSTOM_OPENAI -> {
          val modelsUrl =
            if (cleanBase.endsWith("/chat/completions")) {
              cleanBase.removeSuffix("/chat/completions") + "/models"
            } else {
              "$cleanBase/models"
            }
          requestBuilder
            .url(modelsUrl)
            .addHeader("Authorization", "Bearer $cleanKey")
        }
        AiProvider.OLLAMA -> Unit
      }

      try {
        okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
          val bodyText = response.body?.string().orEmpty()
          if (!response.isSuccessful) {
            return@withContext Result.failure(
              IllegalStateException(
                parseHttpErrorDetails(entry.provider, response.code, bodyText, response.header("Retry-After"))
                  .formattedMessage
              )
            )
          }
          Result.success("${entry.provider.displayName} API key verified (${entry.effectiveModelName()} ready).")
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        Result.failure(
          IllegalStateException(
            AiErrorMapper.mapThrowable(entry.provider, e, cleanBase),
            e,
          )
        )
      }
    }

  suspend fun fetchOllamaModels(baseUrl: String, apiKey: String): Result<List<String>> =
    withContext(Dispatchers.IO) {
      val cleanBase = normalizeAiEndpointUrl(baseUrl)
      if (!isValidAiEndpointUrl(cleanBase)) {
        return@withContext Result.failure(
          IllegalArgumentException("Enter a valid Ollama URL (e.g. http://192.168.1.10:11434).")
        )
      }
      val cleanKey = sanitizeApiKeyInput(apiKey)
      if (!isValidHttpHeaderSecret(cleanKey)) {
        return@withContext Result.failure(
          IllegalArgumentException("Ollama API key contains invalid characters.")
        )
      }
      val tagsUrl = if (cleanBase.endsWith("/api/tags")) cleanBase else "$cleanBase/api/tags"
      val requestBuilder = Request.Builder().url(tagsUrl).get()
      if (cleanKey.isNotEmpty()) {
        requestBuilder.addHeader("Authorization", "Bearer $cleanKey")
      }
      try {
        okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
          val bodyText = response.body?.string().orEmpty()
          if (!response.isSuccessful) {
            return@withContext Result.failure(
              IllegalStateException(
                parseHttpErrorDetails(AiProvider.OLLAMA, response.code, bodyText, response.header("Retry-After"))
                  .formattedMessage
              )
            )
          }
          val root = jsonParser.parseToJsonElement(bodyText).jsonObject
          val modelsArray = root["models"] as? JsonArray ?: return@withContext Result.success(emptyList())
          val names =
            modelsArray.mapNotNull { item ->
              (item as? JsonObject)?.get("name")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            }
          Result.success(names)
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (e: Exception) {
        Result.failure(
          IllegalStateException(
            AiErrorMapper.mapThrowable(AiProvider.OLLAMA, e, cleanBase),
            e,
          )
        )
      }
    }

  private fun streamGeminiRest(
    entry: ProviderCredentialEntry,
    promptText: String,
    history: List<AiChatTurn>,
    imagesBase64: List<String>,
    rateLimitAttempt: Int = 0,
  ): Flow<GeminiStreamEvent> = flow {
    val modelName = entry.effectiveModelName()
    val url =
      "${entry.effectiveBaseUrl()}/v1beta/models/$modelName:streamGenerateContent?alt=sse"

    val payload = buildJsonObject {
      putJsonObject("system_instruction") {
        putJsonArray("parts") {
          addJsonObject { put("text", AiPromptBuilder.SYSTEM_INSTRUCTION) }
        }
      }
      putJsonArray("contents") {
        history.forEach { turn ->
          val role = if (turn.role == "assistant") "model" else "user"
          addJsonObject {
            put("role", role)
            putJsonArray("parts") { addJsonObject { put("text", turn.text) } }
          }
        }
        addJsonObject {
          put("role", "user")
          putJsonArray("parts") {
            imagesBase64.forEach { img ->
              addJsonObject {
                putJsonObject("inline_data") {
                  put("mime_type", "image/jpeg")
                  put("data", img)
                }
              }
            }
            addJsonObject { put("text", promptText) }
          }
        }
      }
    }

    val request =
      Request.Builder()
        .url(url)
        .addHeader("Content-Type", "application/json")
        .addHeader("x-goog-api-key", entry.apiKey)
        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        .build()

    val accumulated = StringBuilder()
    var pendingRateLimitError: HttpProviderException? = null

    try {
      executeStreamingRequest(entry.provider, entry.effectiveBaseUrl(), request) { line ->
        if (!line.startsWith("data:")) return@executeStreamingRequest
        val jsonLine = line.removePrefix("data:").trim()
        if (jsonLine.isEmpty() || jsonLine == "[DONE]") return@executeStreamingRequest
        val delta = extractGeminiSseText(jsonLine)
        if (delta.isNotEmpty()) {
          accumulated.append(delta)
          emit(GeminiStreamEvent.Streaming(accumulated.toString()))
        }
      }
    } catch (e: HttpProviderException) {
      if (accumulated.isEmpty() && rateLimitAttempt < 1 && e.isTransientRateLimitError()) {
        pendingRateLimitError = e
      } else {
        throw e
      }
    }

    if (pendingRateLimitError != null) {
      val waitMs = pendingRateLimitError.suggestedRetryDelayMs(rateLimitAttempt)
      delay(waitMs)
      streamGeminiRest(
        entry = entry,
        promptText = promptText,
        history = history.takeLast(2),
        imagesBase64 = imagesBase64.take(1),
        rateLimitAttempt = rateLimitAttempt + 1,
      )
        .collect { emit(it) }
      return@flow
    }

    val finalText = accumulated.toString().trim()
    if (finalText.isNotEmpty()) {
      emit(GeminiStreamEvent.Completed(finalText))
    } else {
      emit(GeminiStreamEvent.Error("Gemini returned an empty response. Check your model name or retry."))
    }
  }

  private fun streamOpenAiCompatible(
    entry: ProviderCredentialEntry,
    promptText: String,
    history: List<AiChatTurn>,
    imagesBase64: List<String>,
    allowImageFallbackRetry: Boolean = true,
    rateLimitAttempt: Int = 0,
    forceLowImageDetail: Boolean = false,
    triedFallbackModels: Set<String> = emptySet(),
  ): Flow<GeminiStreamEvent> = flow {
    val base = entry.effectiveBaseUrl()
    val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    val modelName = entry.effectiveModelName()
    val maxImages =
      when {
        entry.provider != AiProvider.OPENAI -> imagesBase64.size
        forceLowImageDetail || rateLimitAttempt > 0 -> 1
        else -> 2
      }
    val boundedImages = imagesBase64.take(maxImages)
    val attachImages = entry.provider.supportsVision && boundedImages.isNotEmpty()

    val payload = buildJsonObject {
      put("model", modelName)
      put("stream", true)
      putJsonArray("messages") {
        addJsonObject {
          put("role", "system")
          put("content", AiPromptBuilder.SYSTEM_INSTRUCTION)
        }
        history.forEach { turn ->
          addJsonObject {
            put("role", if (turn.role == "assistant") "assistant" else "user")
            put("content", turn.text)
          }
        }
        addJsonObject {
          put("role", "user")
          if (attachImages) {
            putJsonArray("content") {
              addJsonObject {
                put("type", "text")
                put("text", promptText)
              }
              boundedImages.forEachIndexed { idx, img ->
                addJsonObject {
                  put("type", "image_url")
                  putJsonObject("image_url") {
                    put("url", "data:image/jpeg;base64,$img")
                    if (entry.provider == AiProvider.OPENAI) {
                      val detailLevel =
                        when {
                          forceLowImageDetail || rateLimitAttempt > 0 -> "low"
                          idx == 0 -> "auto"
                          else -> "low"
                        }
                      put("detail", detailLevel)
                    }
                  }
                }
              }
            }
          } else {
            put("content", promptText)
          }
        }
      }
    }

    val request =
      Request.Builder()
        .url(url)
        .addHeader("Content-Type", "application/json")
        .addHeader("Authorization", "Bearer ${entry.apiKey}")
        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        .build()

    val accumulated = StringBuilder()
    var needsTextOnlyRetry = false
    var rateLimitException: HttpProviderException? = null
    var modelFallbackTarget: String? = null

    try {
      executeStreamingRequest(entry.provider, base, request) { line ->
        if (!line.startsWith("data:")) return@executeStreamingRequest
        val data = line.removePrefix("data:").trim()
        if (data.isEmpty() || data == "[DONE]") return@executeStreamingRequest
        val delta = extractOpenAiDeltaText(data)
        if (delta.isNotEmpty()) {
          accumulated.append(delta)
          emit(GeminiStreamEvent.Streaming(accumulated.toString()))
        }
      }
    } catch (e: HttpProviderException) {
      if (accumulated.isNotEmpty()) {
        throw e
      }
      when {
        allowImageFallbackRetry && attachImages && e.isVisionUnsupportedError() -> {
          needsTextOnlyRetry = true
        }
        entry.provider == AiProvider.OPENAI && e.isModelNotFoundError() -> {
          val nextModel =
            OPENAI_MODEL_FALLBACK_CHAIN.firstOrNull { candidate ->
              !candidate.equals(modelName, ignoreCase = true) && candidate !in triedFallbackModels
            }
          if (nextModel != null) {
            modelFallbackTarget = nextModel
          } else {
            throw e
          }
        }
        e.isTransientRateLimitError() && rateLimitAttempt < 2 -> {
          rateLimitException = e
        }
        else -> throw e
      }
    }

    if (modelFallbackTarget != null) {
      streamOpenAiCompatible(
        entry = entry.copy(modelName = modelFallbackTarget),
        promptText = promptText,
        history = history,
        imagesBase64 = imagesBase64,
        allowImageFallbackRetry = allowImageFallbackRetry,
        rateLimitAttempt = rateLimitAttempt,
        forceLowImageDetail = forceLowImageDetail,
        triedFallbackModels = triedFallbackModels + modelName,
      )
        .collect { emit(it) }
      return@flow
    }

    if (rateLimitException != null) {
      val err = rateLimitException!!
      val waitMs = err.suggestedRetryDelayMs(rateLimitAttempt)
      delay(waitMs)
      val nextAttempt = rateLimitAttempt + 1
      val nextImages =
        if (nextAttempt >= 2 && attachImages && err.isTokenBudgetRateLimit()) {
          emptyList()
        } else {
          imagesBase64.take(1)
        }
      val nextHistory = if (nextAttempt >= 2) emptyList() else history.takeLast(2)
      streamOpenAiCompatible(
        entry = entry,
        promptText = promptText,
        history = nextHistory,
        imagesBase64 = nextImages,
        allowImageFallbackRetry = allowImageFallbackRetry,
        rateLimitAttempt = nextAttempt,
        forceLowImageDetail = true,
        triedFallbackModels = triedFallbackModels,
      )
        .collect { emit(it) }
      return@flow
    }

    if (needsTextOnlyRetry) {
      streamOpenAiCompatible(
        entry = entry,
        promptText = promptText,
        history = history,
        imagesBase64 = emptyList(),
        allowImageFallbackRetry = false,
        rateLimitAttempt = rateLimitAttempt,
        forceLowImageDetail = forceLowImageDetail,
        triedFallbackModels = triedFallbackModels,
      )
        .collect { emit(it) }
      return@flow
    }

    val finalText = accumulated.toString().trim()
    if (finalText.isNotEmpty()) {
      emit(GeminiStreamEvent.Completed(finalText))
    } else {
      emit(
        GeminiStreamEvent.Error(
          "${entry.provider.displayName} returned an empty response. Verify the model name and retry."
        )
      )
    }
  }

  private fun streamOllama(
    entry: ProviderCredentialEntry,
    promptText: String,
    history: List<AiChatTurn>,
    imagesBase64: List<String>,
    allowImageFallbackRetry: Boolean = true,
  ): Flow<GeminiStreamEvent> = flow {
    val base = entry.effectiveBaseUrl()
    val url = if (base.endsWith("/api/chat")) base else "$base/api/chat"
    val attachImages = imagesBase64.isNotEmpty()

    val payload = buildJsonObject {
      put("model", entry.effectiveModelName())
      put("stream", true)
      putJsonArray("messages") {
        addJsonObject {
          put("role", "system")
          put("content", AiPromptBuilder.SYSTEM_INSTRUCTION)
        }
        history.forEach { turn ->
          addJsonObject {
            put("role", if (turn.role == "assistant") "assistant" else "user")
            put("content", turn.text)
          }
        }
        addJsonObject {
          put("role", "user")
          put("content", promptText)
          if (attachImages) {
            putJsonArray("images") {
              imagesBase64.forEach { img -> add(img) }
            }
          }
        }
      }
    }

    val requestBuilder =
      Request.Builder()
        .url(url)
        .addHeader("Content-Type", "application/json")
        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
    if (entry.apiKey.isNotEmpty()) {
      requestBuilder.addHeader("Authorization", "Bearer ${entry.apiKey}")
    }

    val accumulated = StringBuilder()
    var needsTextOnlyRetry = false

    try {
      executeStreamingRequest(AiProvider.OLLAMA, base, requestBuilder.build()) { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@executeStreamingRequest
        val root =
          runCatching { jsonParser.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            ?: return@executeStreamingRequest
        val err = (root["error"] as? JsonPrimitive)?.content
        if (!err.isNullOrBlank()) {
          throw HttpProviderException(AiProvider.OLLAMA, 400, err)
        }
        val content =
          (root["message"] as? JsonObject)?.get("content")?.jsonPrimitive?.content.orEmpty()
        if (content.isNotEmpty()) {
          accumulated.append(content)
          emit(GeminiStreamEvent.Streaming(accumulated.toString()))
        }
        val done = (root["done"] as? JsonPrimitive)?.booleanOrNull == true
        if (done && accumulated.isEmpty()) {
          val fallbackText = (root["response"] as? JsonPrimitive)?.content.orEmpty()
          if (fallbackText.isNotEmpty()) {
            accumulated.append(fallbackText)
            emit(GeminiStreamEvent.Streaming(accumulated.toString()))
          }
        }
      }
    } catch (e: HttpProviderException) {
      if (allowImageFallbackRetry && attachImages && e.isVisionUnsupportedError()) {
        needsTextOnlyRetry = true
      } else {
        throw e
      }
    }

    if (needsTextOnlyRetry) {
      streamOllama(
        entry = entry,
        promptText = promptText,
        history = history,
        imagesBase64 = emptyList(),
        allowImageFallbackRetry = false,
      )
        .collect { emit(it) }
      return@flow
    }

    val finalText = accumulated.toString().trim()
    if (finalText.isNotEmpty()) {
      emit(GeminiStreamEvent.Completed(finalText))
    } else {
      emit(GeminiStreamEvent.Error("Ollama returned an empty response. Ensure the selected model is pulled."))
    }
  }

  private suspend fun executeStreamingRequest(
    provider: AiProvider,
    baseUrl: String,
    request: Request,
    onLine: suspend (String) -> Unit,
  ) {
    val call = okHttpClient.newCall(request)
    try {
      call.execute().use { response ->
        if (!response.isSuccessful) {
          val errorBody = response.body?.string().orEmpty()
          val parsed =
            parseHttpErrorDetails(
              provider = provider,
              code = response.code,
              rawBody = errorBody,
              retryAfterHeader = response.header("Retry-After"),
            )
          throw HttpProviderException(
            provider = provider,
            httpCode = response.code,
            message = parsed.formattedMessage,
            rawApiMessage = parsed.apiMessage,
            errorCode = parsed.errorCode,
            errorType = parsed.errorType,
            retryAfterMs = parsed.retryAfterMs,
          )
        }
        val source =
          response.body?.source()
            ?: throw HttpProviderException(provider, 500, "${provider.displayName} returned no body.")
        while (!source.exhausted()) {
          val line = source.readUtf8Line() ?: break
          onLine(line)
        }
      }
    } catch (e: CancellationException) {
      call.cancel()
      throw e
    } catch (e: HttpProviderException) {
      throw e
    } catch (e: Exception) {
      throw HttpProviderException(
        provider = provider,
        httpCode = -1,
        message = AiErrorMapper.mapThrowable(provider, e, baseUrl),
        cause = e,
      )
    }
  }

  private fun extractGeminiSseText(jsonLine: String): String =
    runCatching {
      val root = jsonParser.parseToJsonElement(jsonLine).jsonObject
      val candidates = root["candidates"]?.jsonArray ?: return ""
      val firstCandidate = candidates.firstOrNull()?.jsonObject ?: return ""
      val parts = firstCandidate["content"]?.jsonObject?.get("parts")?.jsonArray ?: return ""
      buildString {
        parts.forEach { part ->
          val text = (part as? JsonObject)?.get("text")?.jsonPrimitive?.content
          if (!text.isNullOrEmpty()) append(text)
        }
      }
    }
      .getOrDefault("")

  private fun extractOpenAiDeltaText(jsonLine: String): String =
    runCatching {
      val root = jsonParser.parseToJsonElement(jsonLine).jsonObject
      val choices = root["choices"]?.jsonArray ?: return ""
      val firstChoice = choices.firstOrNull()?.jsonObject ?: return ""
      val delta = firstChoice["delta"]?.jsonObject
      val message = firstChoice["message"]?.jsonObject
      val content =
        (delta?.get("content") as? JsonPrimitive)?.content
          ?: (message?.get("content") as? JsonPrimitive)?.content
      content.orEmpty()
    }
      .getOrDefault("")

  private fun parseHttpErrorDetails(
    provider: AiProvider,
    code: Int,
    rawBody: String,
    retryAfterHeader: String? = null,
  ): ParsedHttpErrorDetails {
    var apiMessage: String? = null
    var errorCode: String? = null
    var errorType: String? = null

    runCatching {
      val root = jsonParser.parseToJsonElement(rawBody).jsonObject
      val errEl = root["error"]
      when (errEl) {
        is JsonObject -> {
          apiMessage = (errEl["message"] as? JsonPrimitive)?.content
          errorCode = (errEl["code"] as? JsonPrimitive)?.content
          errorType = (errEl["type"] as? JsonPrimitive)?.content
        }
        is JsonPrimitive -> apiMessage = errEl.content
        else -> apiMessage = (root["message"] as? JsonPrimitive)?.content
      }
    }

    val cleanMessage = apiMessage?.takeIf { it.isNotBlank() }
    val retryAfterMs = parseRetryAfterMs(retryAfterHeader, cleanMessage)
    val formatted =
      AiErrorMapper.mapHttpError(
        provider = provider,
        code = code,
        apiDetail = cleanMessage,
        errorCode = errorCode,
        errorType = errorType,
      )
    return ParsedHttpErrorDetails(
      formattedMessage = formatted,
      apiMessage = cleanMessage,
      errorCode = errorCode,
      errorType = errorType,
      retryAfterMs = retryAfterMs,
    )
  }

  private fun parseRetryAfterMs(headerValue: String?, apiMessage: String?): Long? {
    val headerMs =
      headerValue
        ?.trim()
        ?.toDoubleOrNull()
        ?.let { (it * 1_000.0).toLong() }
    if (headerMs != null && headerMs > 0L) {
      return headerMs.coerceIn(500L, MAX_RETRY_DELAY_MS)
    }
    if (!apiMessage.isNullOrBlank()) {
      RETRY_IN_MS_REGEX.find(apiMessage)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { ms ->
        return ms.coerceIn(500L, MAX_RETRY_DELAY_MS)
      }
      RETRY_IN_SECONDS_REGEX.find(apiMessage)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { secs ->
        return (secs * 1_000.0).toLong().coerceIn(500L, MAX_RETRY_DELAY_MS)
      }
    }
    return null
  }

  private data class ParsedHttpErrorDetails(
    val formattedMessage: String,
    val apiMessage: String?,
    val errorCode: String?,
    val errorType: String?,
    val retryAfterMs: Long?,
  )

  private class HttpProviderException(
    val provider: AiProvider,
    val httpCode: Int,
    override val message: String,
    val rawApiMessage: String? = null,
    val errorCode: String? = null,
    val errorType: String? = null,
    val retryAfterMs: Long? = null,
    cause: Throwable? = null,
  ) : Exception(message, cause) {
    fun isVisionUnsupportedError(): Boolean {
      if (httpCode != 400 && httpCode != 422) return false
      val lower = message.lowercase()
      return lower.contains("image") ||
        lower.contains("vision") ||
        lower.contains("multimodal") ||
        lower.contains("does not support")
    }

    fun isInsufficientQuotaError(): Boolean {
      val code = errorCode?.lowercase().orEmpty()
      val type = errorType?.lowercase().orEmpty()
      val raw = rawApiMessage?.lowercase().orEmpty()
      return code == "insufficient_quota" ||
        type == "insufficient_quota" ||
        code == "billing_hard_limit_reached" ||
        raw.contains("exceeded your current quota") ||
        raw.contains("check your plan and billing")
    }

    fun isTransientRateLimitError(): Boolean {
      if (isInsufficientQuotaError()) return false
      return httpCode == 429 || httpCode == 503 || httpCode == 529
    }

    fun isTokenBudgetRateLimit(): Boolean {
      val type = errorType?.lowercase().orEmpty()
      val raw = rawApiMessage?.lowercase().orEmpty()
      return type == "tokens" ||
        raw.contains("tokens per min") ||
        raw.contains("tpm") ||
        raw.contains("request too large") ||
        raw.contains("context_length")
    }

    fun isModelNotFoundError(): Boolean {
      if (httpCode != 404 && httpCode != 400) return false
      val code = errorCode?.lowercase().orEmpty()
      val raw = rawApiMessage?.lowercase().orEmpty()
      return code == "model_not_found" ||
        raw.contains("does not exist") ||
        raw.contains("do not have access to model") ||
        raw.contains("model_not_found")
    }

    fun suggestedRetryDelayMs(attempt: Int): Long =
      retryAfterMs ?: (DEFAULT_RETRY_DELAY_MS * (attempt + 1)).coerceAtMost(MAX_RETRY_DELAY_MS)
  }
}
