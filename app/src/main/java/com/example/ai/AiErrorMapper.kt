package com.example.ai

import com.example.domain.model.AiProvider
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

object AiErrorMapper {

  fun mapHttpError(
    provider: AiProvider,
    code: Int,
    apiDetail: String? = null,
    errorCode: String? = null,
    errorType: String? = null,
  ): String {
    val cleanDetail = apiDetail?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedCode = errorCode?.trim()?.lowercase().orEmpty()
    val normalizedType = errorType?.trim()?.lowercase().orEmpty()
    val normalizedDetail = cleanDetail?.lowercase().orEmpty()

    return when (code) {
      400 ->
        if (cleanDetail != null) "${provider.displayName} rejected the request (HTTP 400): $cleanDetail"
        else "${provider.displayName} rejected the request (HTTP 400). Check your model name in Settings."
      401,
      403 ->
        if (cleanDetail != null) "${provider.displayName} authentication failed (HTTP $code): $cleanDetail"
        else "Invalid or unauthorized ${provider.displayName} API key (HTTP $code). Verify your key in Settings."
      402 ->
        if (cleanDetail != null) "${provider.displayName} billing/credit issue (HTTP 402): $cleanDetail"
        else "${provider.displayName} account has insufficient balance or credits (HTTP 402)."
      404 ->
        if (cleanDetail != null) "${provider.displayName} model or endpoint not found (HTTP 404): $cleanDetail"
        else "${provider.displayName} model or endpoint not found (HTTP 404). Check Model Name and Base URL in Settings."
      413 ->
        "${provider.displayName} rejected the request because the frame/prompt payload is too large (HTTP 413)."
      422 ->
        if (cleanDetail != null) "${provider.displayName} validation error (HTTP 422): $cleanDetail"
        else "${provider.displayName} could not process the request parameters (HTTP 422)."
      429 -> {
        val isBillingQuota =
          normalizedCode == "insufficient_quota" ||
            normalizedType == "insufficient_quota" ||
            normalizedCode == "billing_hard_limit_reached" ||
            normalizedDetail.contains("exceeded your current quota") ||
            normalizedDetail.contains("insufficient_quota") ||
            normalizedDetail.contains("check your plan and billing")
        when {
          isBillingQuota && provider == AiProvider.OPENAI -> {
            val suffix = cleanDetail?.let { " ($it)" }.orEmpty()
            "ChatGPT OpenAI API credits are exhausted (insufficient_quota)$suffix. Note: a ChatGPT Plus subscription does not include Platform API credits — add billing credits at platform.openai.com or tap 'Use Gemini' below."
          }
          isBillingQuota -> {
            val suffix = cleanDetail?.let { " ($it)" }.orEmpty()
            "${provider.displayName} API quota/billing credits exhausted (HTTP 429)$suffix. Check billing or tap 'Use Gemini' below."
          }
          cleanDetail != null ->
            "${provider.displayName} temporary rate limit (HTTP 429): $cleanDetail. Wait a few seconds and tap Retry, or switch to Gemini."
          else ->
            "${provider.displayName} temporary rate limit reached (HTTP 429). Wait a few seconds and tap Retry, or switch to Gemini."
        }
      }
      in 500..599 ->
        if (cleanDetail != null) "${provider.displayName} server error (HTTP $code): $cleanDetail"
        else "${provider.displayName} server is temporarily unavailable (HTTP $code). Please retry shortly."
      else ->
        if (cleanDetail != null) "${provider.displayName} error (HTTP $code): $cleanDetail"
        else "${provider.displayName} request failed with HTTP $code."
    }
  }

  fun mapThrowable(
    provider: AiProvider,
    throwable: Throwable,
    baseUrl: String = provider.defaultBaseUrl,
  ): String {
    val root = unwrapRootCause(throwable)
    return when (root) {
      is UnknownHostException ->
        if (provider == AiProvider.OLLAMA) {
          "Cannot resolve Ollama host ($baseUrl). Check the server address and Wi-Fi connection."
        } else {
          "No internet connection or cannot resolve ${provider.displayName} server. Check your network and retry."
        }
      is ConnectException ->
        if (provider == AiProvider.OLLAMA) {
          "Cannot connect to Ollama at $baseUrl. Ensure Ollama is running and reachable from this device."
        } else {
          "Connection refused by ${provider.displayName} ($baseUrl). Verify the Base URL in Settings."
        }
      is SocketTimeoutException ->
        if (provider == AiProvider.OLLAMA) {
          "Ollama server ($baseUrl) timed out. Large local models can take longer on first load."
        } else {
          "${provider.displayName} timed out waiting for a response. Check your connection and retry."
        }
      is SSLException ->
        "Secure HTTPS/TLS handshake failed for ${provider.displayName} ($baseUrl). If using a local Ollama server, check http:// vs https://."
      is EOFException ->
        "${provider.displayName} closed the response stream unexpectedly. Please try again."
      is IllegalArgumentException ->
        root.localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Invalid ${provider.displayName} API key or URL configuration. Verify settings."
      is IOException ->
        root.localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Network error while contacting ${provider.displayName}. Please retry."
      else ->
        root.localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Unable to reach ${provider.displayName}. Check your API key, endpoint URL, and internet."
    }
  }

  fun mapFirebaseAiThrowable(throwable: Throwable): String {
    val msg = throwable.localizedMessage?.trim().orEmpty()
    val lower = msg.lowercase()
    return when {
      unwrapRootCause(throwable) is UnknownHostException ->
        "No internet connection. Connect to Wi-Fi or mobile data to ask Gemini."
      unwrapRootCause(throwable) is SocketTimeoutException ->
        "Gemini connection timed out. Check your internet and try again."
      lower.contains("app check") || lower.contains("403") ->
        "Gemini verification (App Check) failed. You can retry or add your own API key in Settings."
      lower.contains("quota") || lower.contains("429") || lower.contains("resource_exhausted") ->
        "Gemini rate limit or quota reached. Wait a moment or switch to another API key in Settings."
      lower.contains("safety") || lower.contains("blocked") ->
        "Gemini could not respond to that request due to content safety filters."
      msg.isNotEmpty() -> msg
      else -> "Unable to reach Gemini right now. Please check internet or configure an API key in Settings."
    }
  }

  private fun unwrapRootCause(throwable: Throwable): Throwable {
    var cursor = throwable
    var depth = 0
    while (cursor.cause != null && cursor.cause !== cursor && depth < 8) {
      if (
        cursor is UnknownHostException ||
          cursor is ConnectException ||
          cursor is SocketTimeoutException ||
          cursor is SSLException ||
          cursor is EOFException
      ) {
        return cursor
      }
      cursor = cursor.cause!!
      depth++
    }
    return cursor
  }
}
