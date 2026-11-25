package com.example.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe registry mapping resolved stream URLs (and adaptive manifest segment hosts such as
 * googlevideo.com) to the exact HTTP headers required by ExoPlayer/Media3 requests.
 */
object AuraStreamHeaderRegistry {

  private val headersByExactUrl = ConcurrentHashMap<String, Map<String, String>>()
  private val headersByHostSuffix = ConcurrentHashMap<String, Map<String, String>>()

  @Volatile
  var cookiesProvider: ((String) -> String?)? = null

  fun registerStreamHeaders(
    urls: List<String>,
    headers: Map<String, String>,
    includeManifestHostSuffix: Boolean = false,
  ) {
    if (headers.isEmpty()) return
    val cleanHeaders = LinkedHashMap<String, String>(headers.size)
    headers.forEach { (k, v) ->
      if (k.isNotBlank() && v.isNotBlank()) {
        cleanHeaders[k] = v
      }
    }
    if (cleanHeaders.isEmpty()) return

    urls.forEach { url ->
      if (url.isNotBlank()) {
        headersByExactUrl[url] = cleanHeaders
        val host = extractHost(url)
        if (host != null && (includeManifestHostSuffix || isAdaptiveSegmentHost(host))) {
          headersByHostSuffix[canonicalSuffixForHost(host)] = cleanHeaders
        }
      }
    }
  }

  fun headersForUri(uri: String): Map<String, String> {
    if (uri.isBlank()) return emptyMap()
    headersByExactUrl[uri]?.let { return it }
    val host = extractHost(uri) ?: return emptyMap()
    for ((suffix, headers) in headersByHostSuffix.entries) {
      if (host == suffix || host.endsWith(".$suffix")) {
        return headers
      }
    }
    return emptyMap()
  }

  fun cookiesForUri(uri: String): String? {
    if (uri.isBlank()) return null
    return runCatching { cookiesProvider?.invoke(uri)?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
  }

  fun clear() {
    headersByExactUrl.clear()
    headersByHostSuffix.clear()
  }

  private fun extractHost(url: String): String? =
    runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()

  private fun isAdaptiveSegmentHost(host: String): Boolean =
    host.endsWith("googlevideo.com") ||
      host.endsWith("youtube.com") ||
      host.endsWith("ytimg.com") ||
      host.contains("piped") ||
      host.contains("invidious")

  private fun canonicalSuffixForHost(host: String): String =
    when {
      host.endsWith("googlevideo.com") -> "googlevideo.com"
      host.endsWith("youtube.com") -> "youtube.com"
      host.endsWith("ytimg.com") -> "ytimg.com"
      else -> host
    }
}

@OptIn(UnstableApi::class)
class AuraHeaderAwareHttpDataSourceFactory(
  private val defaultUserAgent: String,
  private val connectTimeoutMs: Int,
  private val readTimeoutMs: Int,
) : DataSource.Factory {

  override fun createDataSource(): DataSource =
    AuraHeaderAwareHttpDataSource(
      defaultUserAgent = defaultUserAgent,
      connectTimeoutMs = connectTimeoutMs,
      readTimeoutMs = readTimeoutMs,
    )
}

@OptIn(UnstableApi::class)
private class AuraHeaderAwareHttpDataSource(
  private val defaultUserAgent: String,
  private val connectTimeoutMs: Int,
  private val readTimeoutMs: Int,
) : HttpDataSource {

  private val transferListeners = mutableListOf<TransferListener>()
  private var activeDelegate: HttpDataSource? = null

  override fun addTransferListener(transferListener: TransferListener) {
    if (transferListener !in transferListeners) {
      transferListeners.add(transferListener)
      activeDelegate?.addTransferListener(transferListener)
    }
  }

  override fun open(dataSpec: DataSpec): Long {
    val uriString = dataSpec.uri.toString()
    val registryHeaders = AuraStreamHeaderRegistry.headersForUri(uriString)
    val resolvedUserAgent =
      registryHeaders.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
        ?.value ?: defaultUserAgent

    val factory =
      DefaultHttpDataSource.Factory()
        .setUserAgent(resolvedUserAgent)
        .setConnectTimeoutMs(connectTimeoutMs)
        .setReadTimeoutMs(readTimeoutMs)
        .setAllowCrossProtocolRedirects(true)

    val extraHeaders = LinkedHashMap<String, String>()
    registryHeaders.forEach { (k, v) ->
      if (!k.equals("User-Agent", ignoreCase = true)) {
        extraHeaders[k] = v
      }
    }
    if (extraHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
      AuraStreamHeaderRegistry.cookiesForUri(uriString)?.let { cookie ->
        extraHeaders["Cookie"] = cookie
      }
    }
    if (extraHeaders.keys.none { it.equals("Accept", ignoreCase = true) }) {
      extraHeaders["Accept"] = "*/*"
    }
    if (extraHeaders.isNotEmpty()) {
      factory.setDefaultRequestProperties(extraHeaders)
    }

    val delegate = factory.createDataSource()
    transferListeners.forEach { delegate.addTransferListener(it) }
    activeDelegate = delegate
    return delegate.open(dataSpec)
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
    activeDelegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

  override fun getUri(): Uri? = activeDelegate?.uri

  override fun getResponseCode(): Int = activeDelegate?.responseCode ?: -1

  override fun getResponseHeaders(): Map<String, List<String>> =
    activeDelegate?.responseHeaders ?: emptyMap()

  override fun setRequestProperty(name: String, value: String) {
    activeDelegate?.setRequestProperty(name, value)
  }

  override fun clearRequestProperty(name: String) {
    activeDelegate?.clearRequestProperty(name)
  }

  override fun clearAllRequestProperties() {
    activeDelegate?.clearAllRequestProperties()
  }

  override fun close() {
    try {
      activeDelegate?.close()
    } finally {
      activeDelegate = null
    }
  }
}
