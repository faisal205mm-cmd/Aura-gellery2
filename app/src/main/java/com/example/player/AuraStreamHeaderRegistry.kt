package com.example.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Shared OkHttpClient configuration used by both stream resolvers ([YouTubeStreamResolver],
 * [NetworkStreamResolver]) and ExoPlayer's [AuraHeaderAwareHttpDataSource]. Sharing the same DNS
 * preference (IPv4-first), TLS stack, and connection pool prevents IPv4/IPv6 mismatches between
 * signed URL extraction (which binds `&ip=...`) and Media3 playback.
 */
object AuraHttpClientProvider {
  private val ipv4FirstDns =
    object : Dns {
      override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        val ipv4 = addresses.filter { it is Inet4Address }
        val ipv6 = addresses.filter { it !is Inet4Address }
        return if (ipv4.isNotEmpty()) ipv4 + ipv6 else addresses
      }
    }

  val baseClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .dns(ipv4FirstDns)
      .connectTimeout(10_000L, TimeUnit.MILLISECONDS)
      .readTimeout(15_000L, TimeUnit.MILLISECONDS)
      .writeTimeout(10_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }
}

/**
 * Thread-safe registry mapping resolved stream URLs (and adaptive manifest segment hosts such as
 * googlevideo.com) to the exact HTTP headers required by ExoPlayer/Media3 requests.
 */
object AuraStreamHeaderRegistry {

  private val headersByExactUrl = ConcurrentHashMap<String, Map<String, String>>()
  private val headersByHostSuffix = ConcurrentHashMap<String, Map<String, String>>()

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
    headersByHostSuffix[host]?.let { return it }
    for ((suffix, headers) in headersByHostSuffix.entries) {
      if (host == suffix || host.endsWith(".$suffix")) {
        return headers
      }
    }
    return emptyMap()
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
      host.endsWith("fbcdn.net") ||
      host.endsWith("fbsbx.com") ||
      host.endsWith("cdninstagram.com") ||
      host.endsWith("dmcdn.net") ||
      host.endsWith("dailymotion.com") ||
      host.endsWith("dai.ly") ||
      host.endsWith("vimeocdn.com") ||
      host.endsWith("vimeo.com") ||
      host.contains("piped") ||
      host.contains("invidious")

  private fun canonicalSuffixForHost(host: String): String =
    when {
      host.endsWith("googlevideo.com") -> "googlevideo.com"
      host.endsWith("youtube.com") -> "youtube.com"
      host.endsWith("ytimg.com") -> "ytimg.com"
      host.endsWith("fbcdn.net") -> "fbcdn.net"
      host.endsWith("fbsbx.com") -> "fbsbx.com"
      host.endsWith("cdninstagram.com") -> "cdninstagram.com"
      host.endsWith("dmcdn.net") -> "dmcdn.net"
      host.endsWith("dailymotion.com") -> "dailymotion.com"
      host.endsWith("dai.ly") -> "dai.ly"
      host.endsWith("vimeocdn.com") -> "vimeocdn.com"
      host.endsWith("vimeo.com") -> "vimeo.com"
      else -> host
    }
}

@OptIn(UnstableApi::class)
class AuraHeaderAwareHttpDataSourceFactory(
  private val defaultUserAgent: String,
  private val connectTimeoutMs: Int,
  private val readTimeoutMs: Int,
) : DataSource.Factory {

  private val client: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(connectTimeoutMs.toLong().coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
      .readTimeout(readTimeoutMs.toLong().coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
      .addNetworkInterceptor { chain ->
        val req = chain.request()
        val hopHeaders = AuraStreamHeaderRegistry.headersForUri(req.url.toString())
        if (hopHeaders.isEmpty()) {
          chain.proceed(req)
        } else {
          val updated = req.newBuilder()
          hopHeaders.forEach { (k, v) -> updated.header(k, v) }
          chain.proceed(updated.build())
        }
      }
      .build()
  }

  override fun createDataSource(): DataSource =
    AuraHeaderAwareHttpDataSource(
      client = client,
      defaultUserAgent = defaultUserAgent,
    )
}

@OptIn(UnstableApi::class)
private class AuraHeaderAwareHttpDataSource(
  private val client: OkHttpClient,
  private val defaultUserAgent: String,
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

  private val requestProperties = LinkedHashMap<String, String>()
  private var activeDataSpec: DataSpec? = null
  private var activeResponse: Response? = null
  private var responseByteStream: InputStream? = null
  private var opened: Boolean = false
  private var bytesToSkip: Long = 0L
  private var bytesToRead: Long = 0L
  private var bytesRead: Long = 0L

  override fun open(dataSpec: DataSpec): Long {
    activeDataSpec = dataSpec
    bytesToSkip = 0L
    bytesToRead = 0L
    bytesRead = 0L
    transferInitializing(dataSpec)

    val uriString = dataSpec.uri.toString()
    val registryHeaders = AuraStreamHeaderRegistry.headersForUri(uriString)
    val resolvedUserAgent =
      registryHeaders.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
        ?.value ?: defaultUserAgent

    val reqBuilder = Request.Builder().url(uriString)
    reqBuilder.header("User-Agent", resolvedUserAgent)

    synchronized(requestProperties) {
      requestProperties.forEach { (k, v) -> reqBuilder.header(k, v) }
    }
    registryHeaders.forEach { (k, v) ->
      if (!k.equals("User-Agent", ignoreCase = true)) {
        reqBuilder.header(k, v)
      }
    }
    dataSpec.httpRequestHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

    if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
      reqBuilder.header("Accept-Encoding", "identity")
    }
    buildRangeHeader(dataSpec.position, dataSpec.length)?.let { rangeHeader ->
      reqBuilder.header("Range", rangeHeader)
    }

    when (dataSpec.httpMethod) {
      DataSpec.HTTP_METHOD_POST -> reqBuilder.post((dataSpec.httpBody ?: ByteArray(0)).toRequestBody(null))
      DataSpec.HTTP_METHOD_HEAD -> reqBuilder.head()
      else -> reqBuilder.get()
    }

    val initialRequest = reqBuilder.build()
    var response =
      try {
        client.newCall(initialRequest).execute()
      } catch (e: IOException) {
        throw HttpDataSource.HttpDataSourceException.createForIOException(
          e,
          dataSpec,
          HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
      }

    // Some googlevideo CDN edges reject un-ranged full-file GETs with HTTP 403 while accepting Range: bytes=0-
    if (
      response.code == 403 &&
        dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET &&
        dataSpec.position == 0L &&
        dataSpec.length == C.LENGTH_UNSET.toLong() &&
        uriString.contains("googlevideo.com", ignoreCase = true)
    ) {
      response.close()
      val rangedRetryRequest = initialRequest.newBuilder().header("Range", "bytes=0-").build()
      response =
        try {
          client.newCall(rangedRetryRequest).execute()
        } catch (e: IOException) {
          throw HttpDataSource.HttpDataSourceException.createForIOException(
            e,
            dataSpec,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
          )
        }
    }

    activeResponse = response
    val responseCode = response.code
    val responseMessage = response.message
    val respHeaders = response.headers.toMultimap()

    if (!response.isSuccessful) {
      val errorBody =
        runCatching {
          response.body?.source()?.let { src ->
            src.request(4_096L)
            val buf = src.buffer.clone()
            val len = minOf(buf.size, 4_096L)
            if (len > 0L) buf.readByteArray(len) else ByteArray(0)
          } ?: ByteArray(0)
        }.getOrDefault(ByteArray(0))

      if (responseCode == 416 && dataSpec.position >= 0L) {
        val docSize = parseDocumentSizeFromContentRange(response.header("Content-Range"))
        if (docSize != C.LENGTH_UNSET.toLong() && dataSpec.position == docSize) {
          closeConnectionQuietly()
          opened = true
          transferStarted(dataSpec)
          return 0L
        }
      }
      closeConnectionQuietly()
      throw HttpDataSource.InvalidResponseCodeException(
        responseCode,
        responseMessage,
        null,
        respHeaders,
        dataSpec,
        errorBody,
      )
    }

    val body = response.body
    if (body == null) {
      closeConnectionQuietly()
      throw HttpDataSource.HttpDataSourceException(
        "Empty response body",
        dataSpec,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
      )
    }

    responseByteStream = body.byteStream()
    bytesToSkip = if (responseCode == 200 && dataSpec.position != 0L) dataSpec.position else 0L

    val contentLength = body.contentLength()
    bytesToRead =
      when {
        dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
        contentLength != -1L -> (contentLength - bytesToSkip).coerceAtLeast(0L)
        else -> C.LENGTH_UNSET.toLong()
      }

    opened = true
    transferStarted(dataSpec)
    return bytesToRead
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (length == 0) return 0
    return try {
      skipBytesIfNeeded()
      readInternal(buffer, offset, length)
    } catch (e: IOException) {
      val spec = activeDataSpec ?: throw e
      throw HttpDataSource.HttpDataSourceException.createForIOException(
        e,
        spec,
        HttpDataSource.HttpDataSourceException.TYPE_READ,
      )
    }
  }

  private fun skipBytesIfNeeded() {
    if (bytesToSkip == 0L) return
    val stream = responseByteStream ?: return
    val skipBuf = ByteArray(4_096)
    while (bytesToSkip > 0L) {
      if (Thread.currentThread().isInterrupted) {
        throw InterruptedIOException()
      }
      val toRead = minOf(bytesToSkip, skipBuf.size.toLong()).toInt()
      val read = stream.read(skipBuf, 0, toRead)
      if (read == -1) {
        throw HttpDataSource.HttpDataSourceException(
          activeDataSpec ?: DataSpec(Uri.EMPTY),
          PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
          HttpDataSource.HttpDataSourceException.TYPE_READ,
        )
      }
      bytesToSkip -= read
      bytesTransferred(read)
    }
  }

  private fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
    if (bytesToRead != C.LENGTH_UNSET.toLong()) {
      val remaining = bytesToRead - bytesRead
      if (remaining <= 0L) return C.RESULT_END_OF_INPUT
      val maxRead = minOf(length.toLong(), remaining).toInt()
      val read = responseByteStream?.read(buffer, offset, maxRead) ?: -1
      if (read == -1) return C.RESULT_END_OF_INPUT
      bytesRead += read
      bytesTransferred(read)
      return read
    }
    val read = responseByteStream?.read(buffer, offset, length) ?: -1
    if (read == -1) return C.RESULT_END_OF_INPUT
    bytesRead += read
    bytesTransferred(read)
    return read
  }

  override fun getUri(): Uri? =
    activeResponse?.request?.url?.toString()?.let { Uri.parse(it) } ?: activeDataSpec?.uri

  override fun getResponseCode(): Int = activeResponse?.code ?: -1

  override fun getResponseHeaders(): Map<String, List<String>> =
    activeResponse?.headers?.toMultimap() ?: emptyMap()

  override fun setRequestProperty(name: String, value: String) {
    synchronized(requestProperties) {
      requestProperties[name] = value
    }
  }

  override fun clearRequestProperty(name: String) {
    synchronized(requestProperties) {
      requestProperties.remove(name)
    }
  }

  override fun clearAllRequestProperties() {
    synchronized(requestProperties) {
      requestProperties.clear()
    }
  }

  override fun close() {
    if (opened) {
      opened = false
      transferEnded()
    }
    activeDataSpec = null
    closeConnectionQuietly()
  }

  private fun closeConnectionQuietly() {
    runCatching { responseByteStream?.close() }
    responseByteStream = null
    runCatching { activeResponse?.close() }
    activeResponse = null
  }

  private fun buildRangeHeader(position: Long, length: Long): String? {
    if (position == 0L && length == C.LENGTH_UNSET.toLong()) return null
    val sb = StringBuilder("bytes=").append(position).append('-')
    if (length != C.LENGTH_UNSET.toLong()) {
      sb.append(position + length - 1L)
    }
    return sb.toString()
  }

  private fun parseDocumentSizeFromContentRange(header: String?): Long {
    if (header.isNullOrBlank()) return C.LENGTH_UNSET.toLong()
    val slashIdx = header.lastIndexOf('/')
    if (slashIdx < 0 || slashIdx + 1 >= header.length) return C.LENGTH_UNSET.toLong()
    return header.substring(slashIdx + 1).trim().toLongOrNull() ?: C.LENGTH_UNSET.toLong()
  }
}
