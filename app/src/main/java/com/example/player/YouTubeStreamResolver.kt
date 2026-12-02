package com.example.player

import androidx.media3.common.MimeTypes
import com.example.domain.model.ExternalSubtitleAttachment
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extracts direct playable Media3 stream URLs (HLS .m3u8, DASH .mpd, progressive MP4, or
 * adaptive video + audio for MergingMediaSource) from any YouTube video URL so YouTube links
 * play inside Aura Gallery's native ExoPlayer (with SW/HW decoder, gestures, speed, aspect ratio,
 * subtitles, track quality selector, and PiP) identically to HTTP URLs.
 */
object YouTubeStreamResolver {

  private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

  private val apiClient: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(4_500L, TimeUnit.MILLISECONDS)
      .readTimeout(5_500L, TimeUnit.MILLISECONDS)
      .writeTimeout(4_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val verifyClient: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(3_500L, TimeUnit.MILLISECONDS)
      .readTimeout(4_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val proxyClient: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
      .readTimeout(6_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private data class InnertubeClientProfile(
    val name: String,
    val version: String,
    val clientIdHeader: String,
    val userAgent: String,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val androidSdkVersion: Int? = null,
    val clientScreen: String? = null,
    val isEmbed: Boolean = false,
    val originHeader: String? = null,
    val refererHeader: String? = null,
  ) {
    fun requestHeaders(visitorData: String?): Map<String, String> =
      buildMap {
        put("User-Agent", userAgent)
        put("X-YouTube-Client-Name", clientIdHeader)
        put("X-YouTube-Client-Version", version)
        put("Accept", "*/*")
        put("Accept-Language", "en-US,en;q=0.9")
        originHeader?.let { put("Origin", it) }
        refererHeader?.let { put("Referer", it) }
        if (!visitorData.isNullOrBlank()) {
          put("X-Goog-Visitor-Id", visitorData)
        }
      }

    fun exoPlayerHeaders(): Map<String, String> =
      buildMap {
        put("User-Agent", userAgent)
        originHeader?.let { put("Origin", it) }
        refererHeader?.let { put("Referer", it) }
      }

    val sourceTag: String
      get() = "$name:$version"
  }

  private const val SMART_TV_USER_AGENT =
    "Mozilla/5.0 (SMART-TV; LINUX; Tizen 7.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.6099.199 TV Safari/537.36"

  private val clientProfiles =
    listOf(
      // Native Oculus/Android VR clients — no browser Origin/Referer headers & no n-sig challenge
      InnertubeClientProfile(
        name = "ANDROID_VR",
        version = "1.71.26",
        clientIdHeader = "28",
        userAgent =
          "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
      ),
      InnertubeClientProfile(
        name = "ANDROID_VR",
        version = "1.62.27",
        clientIdHeader = "28",
        userAgent =
          "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
      ),
      InnertubeClientProfile(
        name = "ANDROID_VR",
        version = "1.60.19",
        clientIdHeader = "28",
        userAgent =
          "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32,
      ),
      InnertubeClientProfile(
        name = "ANDROID_VR",
        version = "1.47.48",
        clientIdHeader = "28",
        userAgent =
          "com.google.android.apps.youtube.vr.oculus/1.47.48 (Linux; U; Android 10; Quest 2 Build/QQ3A.200805.001) gzip",
        deviceMake = "Oculus",
        deviceModel = "Quest 2",
        osName = "Android",
        osVersion = "10",
        androidSdkVersion = 29,
      ),
      // Native Android Creator & Android clients
      InnertubeClientProfile(
        name = "ANDROID_CREATOR",
        version = "24.47.100",
        clientIdHeader = "14",
        userAgent = "com.google.android.apps.youtube.creator/24.47.100 (Linux; U; Android 14) gzip",
        osName = "Android",
        osVersion = "14",
        androidSdkVersion = 34,
      ),
      InnertubeClientProfile(
        name = "ANDROID",
        version = "19.44.38",
        clientIdHeader = "3",
        userAgent = "com.google.android.youtube/19.44.38 (Linux; U; Android 14) gzip",
        osName = "Android",
        osVersion = "14",
        androidSdkVersion = 34,
      ),
      // Smart TV / Embedded TV clients
      InnertubeClientProfile(
        name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        version = "2.0",
        clientIdHeader = "85",
        userAgent = SMART_TV_USER_AGENT,
        clientScreen = "EMBED",
        isEmbed = true,
        originHeader = "https://www.youtube.com",
        refererHeader = "https://www.youtube.com/",
      ),
      InnertubeClientProfile(
        name = "TVHTML5",
        version = "7.20250312.16.00",
        clientIdHeader = "7",
        userAgent = SMART_TV_USER_AGENT,
        clientScreen = "WATCH",
        originHeader = "https://www.youtube.com",
        refererHeader = "https://www.youtube.com/tv",
      ),
      // Web Embedded, Mobile Web & iOS fallbacks
      InnertubeClientProfile(
        name = "WEB_EMBEDDED_PLAYER",
        version = "1.20250310.01.00",
        clientIdHeader = "56",
        userAgent = NetworkStreamResolver.BROWSER_USER_AGENT,
        clientScreen = "EMBED",
        isEmbed = true,
        originHeader = "https://www.youtube.com",
        refererHeader = "https://www.youtube.com/",
      ),
      InnertubeClientProfile(
        name = "MWEB",
        version = "2.20250311.03.00",
        clientIdHeader = "2",
        userAgent = NetworkStreamResolver.BROWSER_USER_AGENT,
        clientScreen = "WATCH",
        originHeader = "https://m.youtube.com",
        refererHeader = "https://m.youtube.com/",
      ),
      InnertubeClientProfile(
        name = "IOS",
        version = "20.10.4",
        clientIdHeader = "5",
        userAgent =
          "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iPhone",
        osVersion = "18.3.1.22D72",
      ),
    )

  @Volatile private var cachedVisitorData: String? = null
  @Volatile private var cachedVisitorDataExpiresAtMs: Long = 0L
  @Volatile private var cachedApiKey: String? = null
  private val cipherOpsCache = java.util.concurrent.ConcurrentHashMap<String, List<CipherOp>>()

  internal sealed interface CipherOp {
    data object Reverse : CipherOp
    data class Splice(val count: Int) : CipherOp
    data class Swap(val index: Int) : CipherOp
  }

  private val pipedFallbacks =
    listOf(
      "https://pipedapi.kavin.rocks",
      "https://pipedapi.adminforge.de",
      "https://api.piped.private.coffee",
      "https://pipedapi.darkness.services",
      "https://pipedapi.leptons.xyz",
      "https://pipedapi.nosebs.ru",
      "https://pipedapi-libre.kavin.rocks",
      "https://api.piped.projectsegfau.lt",
    )

  private val invidiousFallbacks =
    listOf(
      "https://inv.nadeko.net",
      "https://yewtu.be",
      "https://invidious.nerdvpn.de",
      "https://invidious.privacyredirect.com",
      "https://inv.tux.pizza",
      "https://iv.datura.network",
      "https://invidious.fdn.fr",
      "https://invidious.jing.rocks",
    )

  internal data class ParsedFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val codecs: String,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
    val isDefaultAudio: Boolean = true,
  )

  internal data class CandidateStream(
    val videoUrl: String,
    val media3MimeType: String?,
    val containerMimeType: String?,
    val companionAudioUrl: String? = null,
    val companionAudioMimeType: String? = null,
    val priorityLabel: String,
  )

  internal data class ParsedYouTubePlayerResponse(
    val playabilityStatus: String,
    val playabilityReason: String?,
    val title: String?,
    val author: String?,
    val durationMs: Long,
    val isLive: Boolean,
    val candidates: List<CandidateStream>,
    val captionTracks: List<ExternalSubtitleAttachment>,
  )

  private data class WatchPageContext(
    val visitorData: String?,
    val apiKey: String?,
    val signatureTimestamp: Int?,
    val playerJsUrl: String?,
    val playerResponse: JSONObject?,
  )

  suspend fun resolve(
    rawUrl: String,
    skipUrls: Set<String> = emptySet(),
    preferProxyFallback: Boolean = false,
    skipSourceTags: Set<String> = emptySet(),
  ): ResolvedNetworkStream =
    withContext(Dispatchers.IO) {
      val ref =
        YouTubeUrlParser.parse(rawUrl)
          ?: return@withContext ResolvedNetworkStream(
            originalUrl = rawUrl,
            resolvedUrl = rawUrl,
            media3MimeType = null,
            containerMimeType = null,
            resolutionError = "Not a valid YouTube video URL.",
          )

      var lastErrorReason: String? = null
      var bestTitle: String? = null
      var bestAuthor: String? = null
      var bestDurationMs: Long = 0L
      var bestCaptions: List<ExternalSubtitleAttachment> = emptyList()

      fun captureMetadata(parsed: ParsedYouTubePlayerResponse) {
        if (bestTitle == null && !parsed.title.isNullOrBlank()) bestTitle = parsed.title
        if (bestAuthor == null && !parsed.author.isNullOrBlank()) bestAuthor = parsed.author
        if (bestDurationMs <= 0L && parsed.durationMs > 0L) bestDurationMs = parsed.durationMs
        if (bestCaptions.isEmpty() && parsed.captionTracks.isNotEmpty()) {
          bestCaptions = parsed.captionTracks
        }
        val reason = parsed.playabilityReason?.trim()
        if (!reason.isNullOrBlank()) {
          val isBotWallReason =
            reason.contains("sign in", ignoreCase = true) ||
              reason.contains("bot", ignoreCase = true)
          if (lastErrorReason == null || !isBotWallReason) {
            lastErrorReason = reason
          }
        }
      }

      if (skipUrls.isNotEmpty() || skipSourceTags.isNotEmpty()) {
        // Refresh visitor session when recovering from an HTTP 403 or expired stream failure
        cachedVisitorData = null
        cachedVisitorDataExpiresAtMs = 0L
      }

      if (preferProxyFallback) {
        resolveViaProxyFallbacksConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          fallbackTitle = bestTitle,
          fallbackAuthor = bestAuthor,
          fallbackDurationMs = bestDurationMs,
          fallbackCaptions = bestCaptions,
          skipUrls = skipUrls,
          skipSourceTags = skipSourceTags,
        )?.let { return@withContext it }
      }

      val initialVrVisitorData = getOrFetchVisitorData(clientProfiles.first(), cachedApiKey)

      val vrProfiles = clientProfiles.filter { it.name == "ANDROID_VR" }
      val nativeAndIosProfiles =
        clientProfiles.filter {
          it.name == "IOS" || it.name == "ANDROID_CREATOR" || it.name == "ANDROID"
        }
      val tvEmbedProfiles =
        clientProfiles.filter {
          it.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER" || it.name == "TVHTML5"
        }
      val webProfiles =
        clientProfiles.filter {
          it.name == "WEB_EMBEDDED_PLAYER" || it.name == "MWEB"
        }

      // Phase 1: Try clean native ANDROID_VR profiles concurrently (no n-sig or Origin mismatch)
      val phase1Vr = vrProfiles.filter { it.sourceTag !in skipSourceTags }
      if (!preferProxyFallback && phase1Vr.isNotEmpty()) {
        resolveInnertubeBatchConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          profiles = phase1Vr,
          visitorData = initialVrVisitorData,
          apiKey = cachedApiKey,
          signatureTimestamp = null,
          signatureOps = emptyList(),
          skipUrls = skipUrls,
          onMetadata = ::captureMetadata,
        )?.let { return@withContext it }
        // Invalidate cached visitorData if Phase 1 rejected it so Phase 3 uses fresh session data
        cachedVisitorData = null
        cachedVisitorDataExpiresAtMs = 0L
      }

      // Phase 2: Concurrently fetch /embed/ and /watch HTML for apiKey, visitorData, sts & playerJsUrl
      val (watchContext, embedContext) =
        coroutineScope {
          val embedDeferred = async(Dispatchers.IO) { fetchEmbedPageContext(ref.videoId) }
          val watchDeferred = async(Dispatchers.IO) { fetchWatchPageContext(ref.videoId) }
          watchDeferred.await() to embedDeferred.await()
        }

      val effectiveApiKey =
        (watchContext?.apiKey ?: embedContext?.apiKey ?: cachedApiKey)?.also { cachedApiKey = it }
      val freshVrVisitorData =
        getOrFetchVisitorData(clientProfiles.first(), effectiveApiKey) ?: initialVrVisitorData
      val effectiveVisitorData =
        watchContext?.visitorData
          ?: embedContext?.visitorData
          ?: fetchSwJsDataVisitorData()
          ?: freshVrVisitorData
      val effectiveSts = watchContext?.signatureTimestamp ?: embedContext?.signatureTimestamp
      val effectivePlayerJsUrl = watchContext?.playerJsUrl ?: embedContext?.playerJsUrl
      val signatureOps =
        if (!effectivePlayerJsUrl.isNullOrBlank()) {
          getOrFetchSignatureOps(effectivePlayerJsUrl)
        } else {
          emptyList()
        }

      // Phase 3A: Dedicated ANDROID_VR batch WITH apiKey, client-matched visitorData & sts
      if (phase1Vr.isNotEmpty()) {
        resolveInnertubeBatchConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          profiles = phase1Vr,
          visitorData = freshVrVisitorData ?: effectiveVisitorData,
          apiKey = effectiveApiKey,
          signatureTimestamp = effectiveSts,
          signatureOps = signatureOps,
          skipUrls = skipUrls,
          onMetadata = ::captureMetadata,
        )?.let { return@withContext it }
      }

      // Phase 3B: Native Android, iOS HLS & Smart TV clients
      val batch3B = (nativeAndIosProfiles + tvEmbedProfiles).filter { it.sourceTag !in skipSourceTags }
      if (batch3B.isNotEmpty()) {
        resolveInnertubeBatchConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          profiles = batch3B,
          visitorData = effectiveVisitorData,
          apiKey = effectiveApiKey,
          signatureTimestamp = effectiveSts,
          signatureOps = signatureOps,
          skipUrls = skipUrls,
          onMetadata = ::captureMetadata,
        )?.let { return@withContext it }
      }

      // Phase 3C: Web Embedded & MWEB clients
      val batch3C = webProfiles.filter { it.sourceTag !in skipSourceTags }
      if (batch3C.isNotEmpty()) {
        resolveInnertubeBatchConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          profiles = batch3C,
          visitorData = effectiveVisitorData,
          apiKey = effectiveApiKey,
          signatureTimestamp = effectiveSts,
          signatureOps = signatureOps,
          skipUrls = skipUrls,
          onMetadata = ::captureMetadata,
        )?.let { return@withContext it }
      }

      val webHeaders =
        mapOf(
          "User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT,
          "Origin" to "https://www.youtube.com",
          "Referer" to "https://www.youtube.com/",
        )
      // Phase 3.5: Inline /embed & /watch playerResponse fallbacks
      if ("EMBED_INLINE" !in skipSourceTags) {
        embedContext?.playerResponse?.let { inlineJson ->
          val parsed = parsePlayerResponseJson(ref.videoId, inlineJson, signatureOps)
          captureMetadata(parsed)
          pickFirstReachableStream(
            originalUrl = rawUrl,
            parsed = parsed,
            headers = webHeaders,
            skipUrls = skipUrls,
            sourceTag = "EMBED_INLINE",
          )?.let { return@withContext it }
        }
      }
      if ("WATCH_INLINE" !in skipSourceTags) {
        watchContext?.playerResponse?.let { inlineJson ->
          val parsed = parsePlayerResponseJson(ref.videoId, inlineJson, signatureOps)
          captureMetadata(parsed)
          pickFirstReachableStream(
            originalUrl = rawUrl,
            parsed = parsed,
            headers = webHeaders,
            skipUrls = skipUrls,
            sourceTag = "WATCH_INLINE",
          )?.let { return@withContext it }
        }
      }

      // Phase 4: Concurrent Invidious (?local=true) & Piped proxy fallbacks
      if (!preferProxyFallback) {
        resolveViaProxyFallbacksConcurrently(
          originalUrl = rawUrl,
          videoId = ref.videoId,
          fallbackTitle = bestTitle,
          fallbackAuthor = bestAuthor,
          fallbackDurationMs = bestDurationMs,
          fallbackCaptions = bestCaptions,
          skipUrls = skipUrls,
          skipSourceTags = skipSourceTags,
        )?.let { return@withContext it }
      }

      // Phase 5: Non-fatal oEmbed title enrichment for error reporting
      if (bestTitle == null) {
        val oembed = YouTubeUrlParser.fetchOEmbedMetadata(ref)
        if (oembed != null) {
          bestTitle = oembed.title
          bestAuthor = oembed.authorName
        }
      }

      val friendlyError =
        when {
          lastErrorReason?.contains("sign in", ignoreCase = true) == true ||
            lastErrorReason?.contains("bot", ignoreCase = true) == true ->
            "YouTube temporarily restricted direct stream extraction from this network/IP (\"$lastErrorReason\"). Retry Playback or check if the video is age/member-restricted."
          !lastErrorReason.isNullOrBlank() -> lastErrorReason
          else ->
            "Could not extract a direct playable stream for this YouTube video. Check your connection or try again."
        }

      ResolvedNetworkStream(
        originalUrl = rawUrl,
        resolvedUrl = ref.canonicalWatchUrl,
        media3MimeType = null,
        containerMimeType = "video/youtube",
        resolvedTitle = bestTitle,
        resolvedAuthor = bestAuthor,
        resolvedDurationMs = bestDurationMs,
        subtitleTracks = bestCaptions,
        resolutionError = friendlyError,
      )
    }

  private suspend fun resolveInnertubeBatchConcurrently(
    originalUrl: String,
    videoId: String,
    profiles: List<InnertubeClientProfile>,
    visitorData: String?,
    apiKey: String?,
    signatureTimestamp: Int?,
    signatureOps: List<CipherOp>,
    skipUrls: Set<String>,
    onMetadata: (ParsedYouTubePlayerResponse) -> Unit,
  ): ResolvedNetworkStream? =
    withTimeoutOrNull(8_500L) {
      coroutineScope {
        val winner = CompletableDeferred<ResolvedNetworkStream?>()
        val jobs =
          profiles.map { profile ->
            launch(Dispatchers.IO) {
              val json =
                fetchInnertubePlayer(
                  videoId = videoId,
                  profile = profile,
                  visitorData = visitorData,
                  apiKey = apiKey,
                  signatureTimestamp = signatureTimestamp,
                ) ?: return@launch
              val parsed = parsePlayerResponseJson(videoId, json, signatureOps)
              onMetadata(parsed)
              val resolved =
                pickFirstReachableStream(
                  originalUrl = originalUrl,
                  parsed = parsed,
                  headers = profile.exoPlayerHeaders(),
                  skipUrls = skipUrls,
                  sourceTag = profile.sourceTag,
                )
              if (resolved != null) {
                winner.complete(resolved)
              }
            }
          }
        val watcher =
          launch {
            jobs.forEach { it.join() }
            winner.complete(null)
          }
        val result = winner.await()
        watcher.cancel()
        jobs.forEach { it.cancel() }
        result
      }
    }

  private fun fetchSwJsDataVisitorData(): String? {
    val now = System.currentTimeMillis()
    val existing = cachedVisitorData
    if (!existing.isNullOrBlank() && now < cachedVisitorDataExpiresAtMs) {
      return existing
    }
    val req =
      Request.Builder()
        .url("https://www.youtube.com/sw.js_data")
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept", "*/*")
        .build()
    return runCatching {
      verifyClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val vd =
          Regex("""(Cg[A-Za-z0-9%_-]{12,})""").find(body)?.groupValues?.getOrNull(1)
        if (!vd.isNullOrBlank()) {
          cachedVisitorData = vd
          cachedVisitorDataExpiresAtMs = now + 600_000L
        }
        vd
      }
    }.getOrNull()
  }

  private fun getOrFetchVisitorData(
    profile: InnertubeClientProfile,
    apiKey: String? = cachedApiKey,
  ): String? {
    val now = System.currentTimeMillis()
    val existing = cachedVisitorData
    if (!existing.isNullOrBlank() && now < cachedVisitorDataExpiresAtMs) {
      return existing
    }
    val payload =
      JSONObject().apply {
        put(
          "context",
          JSONObject().apply {
            put(
              "client",
              JSONObject().apply {
                put("clientName", profile.name)
                put("clientVersion", profile.version)
                put("hl", "en")
                put("gl", "US")
                profile.deviceMake?.let { put("deviceMake", it) }
                profile.deviceModel?.let { put("deviceModel", it) }
                profile.osName?.let { put("osName", it) }
                profile.osVersion?.let { put("osVersion", it) }
                profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
              },
            )
          },
        )
      }
    val keyQuery = if (!apiKey.isNullOrBlank()) "&key=$apiKey" else ""
    val req =
      Request.Builder()
        .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false$keyQuery")
        .post(payload.toString().toRequestBody(jsonMediaType))
        .header("X-Goog-Api-Format-Version", "2")
        .header("User-Agent", profile.userAgent)
        .header("X-YouTube-Client-Name", profile.clientIdHeader)
        .header("X-YouTube-Client-Version", profile.version)
        .build()
    return runCatching {
      verifyClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val vd =
          JSONObject(body)
            .optJSONObject("responseContext")
            ?.optString("visitorData")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (vd != null) {
          cachedVisitorData = vd
          cachedVisitorDataExpiresAtMs = now + 600_000L
        }
        vd
      }
    }.getOrNull()
  }

  private fun fetchInnertubePlayer(
    videoId: String,
    profile: InnertubeClientProfile,
    visitorData: String?,
    apiKey: String?,
    signatureTimestamp: Int?,
    endpointBase: String = "https://www.youtube.com",
  ): JSONObject? {
    val clientObj =
      JSONObject().apply {
        put("clientName", profile.name)
        put("clientVersion", profile.version)
        put("hl", "en")
        put("gl", "US")
        put("utcOffsetMinutes", 0)
        profile.clientScreen?.let { put("clientScreen", it) }
        profile.deviceMake?.let { put("deviceMake", it) }
        profile.deviceModel?.let { put("deviceModel", it) }
        profile.osName?.let { put("osName", it) }
        profile.osVersion?.let { put("osVersion", it) }
        profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
        if (!visitorData.isNullOrBlank()) {
          put("visitorData", visitorData)
        }
      }

    val contextObj =
      JSONObject().apply {
        put("client", clientObj)
        if (profile.isEmbed) {
          put("thirdParty", JSONObject().apply { put("embedUrl", "https://www.youtube.com/") })
        }
      }

    val payload =
      JSONObject().apply {
        put("videoId", videoId)
        put("context", contextObj)
        put("contentCheckOk", true)
        put("racyCheckOk", true)
        if (signatureTimestamp != null) {
          put(
            "playbackContext",
            JSONObject().apply {
              put(
                "contentPlaybackContext",
                JSONObject().apply { put("signatureTimestamp", signatureTimestamp) },
              )
            },
          )
        }
      }

    val keyQuery = if (!apiKey.isNullOrBlank()) "&key=$apiKey" else ""
    val url = "$endpointBase/youtubei/v1/player?prettyPrint=false$keyQuery"
    val builder =
      Request.Builder()
        .url(url)
        .post(payload.toString().toRequestBody(jsonMediaType))
        .header("X-Goog-Api-Format-Version", "2")
    profile.requestHeaders(visitorData).forEach { (k, v) -> builder.header(k, v) }

    return runCatching {
      apiClient.newCall(builder.build()).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val text = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        JSONObject(text)
      }
    }.getOrNull()
  }

  private fun fetchWatchPageContext(videoId: String): WatchPageContext? {
    val request =
      Request.Builder()
        .url("https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1")
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+999")
        .build()

    return runCatching {
      apiClient.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val html = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val visitorData =
          Regex(""""visitorData"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val apiKey =
          Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val sts =
          Regex(""""(?:STS|sts)"\s*:\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val jsUrl =
          Regex(""""jsUrl"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
            ?.replace("\\/", "/")
            ?: Regex("""src="(/s/player/[^"]+base\.js)"""").find(html)?.groupValues?.getOrNull(1)
        val playerJson = extractBalancedJsonAfter(html, "ytInitialPlayerResponse")
        WatchPageContext(
          visitorData = visitorData,
          apiKey = apiKey,
          signatureTimestamp = sts,
          playerJsUrl = jsUrl,
          playerResponse = playerJson,
        )
      }
    }.getOrNull()
  }

  private fun fetchEmbedPageContext(videoId: String): WatchPageContext? {
    val request =
      Request.Builder()
        .url("https://www.youtube.com/embed/$videoId?html5=1")
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Referer", "https://www.youtube.com/")
        .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+999")
        .build()

    return runCatching {
      apiClient.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val html = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val visitorData =
          Regex(""""visitorData"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
            ?: Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val apiKey =
          Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val sts =
          Regex(""""(?:STS|sts)"\s*:\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val jsUrl =
          Regex(""""jsUrl"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
            ?.replace("\\/", "/")
            ?: Regex("""src="(/s/player/[^"]+base\.js)"""").find(html)?.groupValues?.getOrNull(1)
        val embeddedPlayerJson =
          extractBalancedJsonAfter(html, "ytInitialPlayerResponse")
            ?: extractEmbeddedPlayerResponse(html)
        WatchPageContext(
          visitorData = visitorData,
          apiKey = apiKey,
          signatureTimestamp = sts,
          playerJsUrl = jsUrl,
          playerResponse = embeddedPlayerJson,
        )
      }
    }.getOrNull()
  }

  private fun extractEmbeddedPlayerResponse(html: String): JSONObject? {
    val raw =
      Regex(""""embedded_player_response"\s*:\s*"((?:[^"\\]|\\.)+)"""")
        .find(html)
        ?.groupValues
        ?.getOrNull(1) ?: return null
    val unescaped =
      raw
        .replace("\\\"", "\"")
        .replace("\\/", "/")
        .replace("\\\\", "\\")
    return runCatching { JSONObject(unescaped) }.getOrNull()
  }

  private fun getOrFetchSignatureOps(playerJsPath: String): List<CipherOp> {
    cipherOpsCache[playerJsPath]?.let { return it }
    val fullUrl =
      if (playerJsPath.startsWith("http")) playerJsPath
      else "https://www.youtube.com${if (playerJsPath.startsWith('/')) "" else "/"}$playerJsPath"
    val req =
      Request.Builder()
        .url(fullUrl)
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .build()
    val js =
      runCatching {
        apiClient.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return@use null
          resp.body?.string()
        }
      }.getOrNull() ?: return emptyList()
    val ops = parseSignatureOpsFromPlayerJs(js)
    if (ops.isNotEmpty()) {
      cipherOpsCache[playerJsPath] = ops
    }
    return ops
  }

  internal fun parseSignatureOpsFromPlayerJs(js: String): List<CipherOp> {
    val funcBodyMatch =
      Regex("""(?:function(?:\s+[\w$]+)?|=\s*function)\(\s*([A-Za-z0-9_$]+)\s*\)\s*\{\s*\1\s*=\s*\1\.split\(\s*(?:""|'')\s*\)\s*;([^}]+?);\s*return\s+\1\.join\(\s*(?:""|'')\s*\)\s*\}?""")
        .find(js) ?: return emptyList()
    val param = Regex.escape(funcBodyMatch.groupValues[1])
    val body = funcBodyMatch.groupValues[2]

    // Find helper object name: e.g. Xy.ab(a, 12), Xy.rv(a), or Xy["ab"](a, 12)
    val helperName =
      Regex("""([\w$]+)(?:\.[A-Za-z0-9_$]+|\["[A-Za-z0-9_$]+"])\s*\(\s*$param\b""")
        .find(body)
        ?.groupValues
        ?.getOrNull(1) ?: return emptyList()
    val escapedHelper = Regex.escape(helperName)
    val helperDef =
      Regex("""(?:var|let|const|,)\s*$escapedHelper\s*=\s*\{((?:[^{}]|\{(?:[^{}]|\{[^}]*\})*\})+)\}""")
        .find(js)
        ?.groupValues
        ?.getOrNull(1) ?: return emptyList()

    var reverseMethod: String? = null
    var spliceMethod: String? = null
    var swapMethod: String? = null
    Regex("""([A-Za-z0-9_$]+)\s*:\s*function\([^)]*\)\s*\{([^}]+)\}""").findAll(helperDef).forEach { m ->
      val methodName = m.groupValues[1]
      val methodBody = m.groupValues[2]
      when {
        methodBody.contains(".reverse()") -> reverseMethod = methodName
        methodBody.contains(".splice(") -> spliceMethod = methodName
        methodBody.contains("length") && methodBody.contains("[0]") -> swapMethod = methodName
      }
    }

    val ops = ArrayList<CipherOp>()
    Regex("""$escapedHelper(?:\.([A-Za-z0-9_$]+)|\["([A-Za-z0-9_$]+)"])\s*\(\s*$param(?:\s*,\s*(\d+))?\s*\)""").findAll(body).forEach { step ->
      val method = step.groupValues[1].ifEmpty { step.groupValues[2] }
      val arg = step.groupValues[3].toIntOrNull() ?: 0
      when (method) {
        reverseMethod -> ops.add(CipherOp.Reverse)
        spliceMethod -> ops.add(CipherOp.Splice(arg))
        swapMethod -> ops.add(CipherOp.Swap(arg))
      }
    }
    return ops
  }

  internal fun applyCipherOps(signature: String, ops: List<CipherOp>): String {
    if (signature.isEmpty() || ops.isEmpty()) return signature
    val chars = signature.toMutableList()
    for (op in ops) {
      when (op) {
        CipherOp.Reverse -> chars.reverse()
        is CipherOp.Splice -> {
          val count = op.count.coerceIn(0, chars.size)
          repeat(count) { if (chars.isNotEmpty()) chars.removeAt(0) }
        }
        is CipherOp.Swap -> {
          if (chars.isNotEmpty()) {
            val idx = ((op.index % chars.size) + chars.size) % chars.size
            val tmp = chars[0]
            chars[0] = chars[idx]
            chars[idx] = tmp
          }
        }
      }
    }
    return chars.joinToString("")
  }

  internal fun decodeSignatureCipher(
    cipherQuery: String,
    ops: List<CipherOp>,
  ): String? {
    if (cipherQuery.isBlank() || ops.isEmpty()) return null
    val params = LinkedHashMap<String, String>()
    cipherQuery.split('&').forEach { pair ->
      val eq = pair.indexOf('=')
      if (eq > 0) {
        val k = pair.substring(0, eq)
        val v =
          runCatching { java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }
            .getOrDefault(pair.substring(eq + 1))
        params[k] = v
      }
    }
    val baseUrl = params["url"]?.takeIf { it.startsWith("http") } ?: return null
    val rawSig = params["s"]?.takeIf { it.isNotEmpty() } ?: return null
    val sigParam = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
    val decodedSig = applyCipherOps(rawSig, ops)
    val sep = if (baseUrl.contains('?')) '&' else '?'
    val encodedSig = java.net.URLEncoder.encode(decodedSig, "UTF-8")
    return "$baseUrl$sep$sigParam=$encodedSig"
  }

  internal fun extractBalancedJsonAfter(source: String, marker: String): JSONObject? {
    val markerIdx = source.indexOf(marker)
    if (markerIdx < 0) return null
    val braceStart = source.indexOf('{', markerIdx)
    if (braceStart < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in braceStart until source.length) {
      val ch = source[i]
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\' && inString) {
        escaped = true
        continue
      }
      if (ch == '"') {
        inString = !inString
        continue
      }
      if (!inString) {
        if (ch == '{') depth++
        else if (ch == '}') {
          depth--
          if (depth == 0) {
            val raw = source.substring(braceStart, i + 1)
            return runCatching { JSONObject(raw) }.getOrNull()
          }
        }
      }
    }
    return null
  }

  internal fun parsePlayerResponseJson(
    videoId: String,
    root: JSONObject,
    signatureOps: List<CipherOp> = emptyList(),
  ): ParsedYouTubePlayerResponse {
    val playabilityObj = root.optJSONObject("playabilityStatus")
    val status = playabilityObj?.optString("status")?.trim().orEmpty().ifEmpty { "UNKNOWN" }
    val reason =
      playabilityObj?.optString("reason")?.trim()?.takeIf { it.isNotBlank() }
        ?: playabilityObj
          ?.optJSONObject("errorScreen")
          ?.optJSONObject("playerErrorMessageRenderer")
          ?.optJSONObject("reason")
          ?.optString("simpleText")
          ?.trim()
          ?.takeIf { it.isNotBlank() }

    val details = root.optJSONObject("videoDetails")
    val title = details?.optString("title")?.trim()?.takeIf { it.isNotBlank() }
    val author = details?.optString("author")?.trim()?.takeIf { it.isNotBlank() }
    val durationMs = (details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1_000L
    val isLive =
      details?.optBoolean("isLive", false) == true ||
        ((details?.optBoolean("isLiveContent", false) == true ||
          root.optJSONObject("streamingData")?.optString("hlsManifestUrl")?.isNotBlank() == true) &&
          durationMs == 0L)

    val captions = parseCaptions(videoId, root.optJSONObject("captions"))
    val streamingData = root.optJSONObject("streamingData")
    if (streamingData == null) {
      return ParsedYouTubePlayerResponse(
        playabilityStatus = status,
        playabilityReason = reason,
        title = title,
        author = author,
        durationMs = durationMs,
        isLive = isLive,
        candidates = emptyList(),
        captionTracks = captions,
      )
    }

    val hlsUrl = streamingData.optString("hlsManifestUrl").trim().takeIf { it.isNotBlank() }
    val dashUrl = streamingData.optString("dashManifestUrl").trim().takeIf { it.isNotBlank() }
    val progressiveFormats = parseFormatsArray(streamingData.optJSONArray("formats"), signatureOps)
    val adaptiveFormats = parseFormatsArray(streamingData.optJSONArray("adaptiveFormats"), signatureOps)

    val candidates = buildList {
      // For live streams, HLS manifest is always best
      if (isLive && hlsUrl != null) {
        add(
          CandidateStream(
            videoUrl = hlsUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            priorityLabel = "HLS Live",
          )
        )
      }

      // Adaptive HLS VOD (multi-quality + audio in a single ExoPlayer manifest)
      if (!isLive && hlsUrl != null) {
        add(
          CandidateStream(
            videoUrl = hlsUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            priorityLabel = "HLS Adaptive",
          )
        )
      }

      // Best Adaptive H.264/VP9 Video (<= 1080p) + Best Default AAC/Opus Audio via MergingMediaSource
      val videoOnly = adaptiveFormats.filter { it.hasVideo && !it.hasAudio }
      val audioOnly = adaptiveFormats.filter { it.hasAudio && !it.hasVideo }
      val bestAudio =
        audioOnly
          .sortedWith(
            compareByDescending<ParsedFormat> { it.isDefaultAudio }
              .thenByDescending { it.codecs.contains("mp4a") }
              .thenByDescending {
                it.mimeType.startsWith("audio/mp4") &&
                  !it.codecs.contains("ec-3") &&
                  !it.codecs.contains("ac-3")
              }
              .thenByDescending { it.bitrate in 64_000..192_000 }
              .thenByDescending { it.bitrate }
          )
          .firstOrNull()

      if (bestAudio != null) {
        fun videoCodecRank(format: ParsedFormat): Int =
          when {
            format.codecs.contains("avc1") || format.codecs.contains("h264") -> 4
            (format.codecs.contains("vp9") || format.codecs.contains("vp09") || format.mimeType == "video/webm") &&
              !format.codecs.contains("vp09.02") -> 3
            format.codecs.contains("vp09") -> 2
            format.mimeType.startsWith("video/mp4") && !format.codecs.contains("av01") -> 1
            else -> 0
          }
        fun shortEdgeOf(format: ParsedFormat): Int =
          if (format.width > 0 && format.height > 0) minOf(format.width, format.height)
          else format.height
        val preferredVideos =
          videoOnly
            .filter { format -> shortEdgeOf(format) in 144..1080 }
            .sortedWith(
              compareByDescending<ParsedFormat> { videoCodecRank(it) }
                .thenByDescending { it.height.coerceAtMost(1920) }
                .thenByDescending { it.bitrate }
            )
            .ifEmpty {
              videoOnly.sortedWith(
                compareByDescending<ParsedFormat> { videoCodecRank(it) }
                  .thenByDescending { it.height }
                  .thenByDescending { it.bitrate }
              )
            }

        // Build an SW-friendly resolution ladder (e.g. best <=1080p, 720p, 480p) so ExoPlayer can
        // step down seamlessly if SW decoder struggles with 1080p60/HDR on lower-tier CPUs.
        val tieredVideos = buildList {
          val first = preferredVideos.firstOrNull() ?: return@buildList
          add(first)
          val second =
            if (shortEdgeOf(first) > 720) {
              preferredVideos.firstOrNull { it.url != first.url && shortEdgeOf(it) in 360..720 }
                ?: preferredVideos.firstOrNull { it.url != first.url }
            } else {
              preferredVideos.firstOrNull { it.url != first.url }
            }
          if (second != null) add(second)
          val third =
            preferredVideos.firstOrNull { candidate ->
              candidate.url != first.url &&
                candidate.url != second?.url &&
                shortEdgeOf(candidate) in 240..480
            }
          if (third != null) add(third)
        }

        tieredVideos.forEach { v ->
          add(
            CandidateStream(
              videoUrl = v.url,
              media3MimeType = null,
              containerMimeType = v.mimeType,
              companionAudioUrl = bestAudio.url,
              companionAudioMimeType = null,
              priorityLabel = "Adaptive ${v.height}p + Audio",
            )
          )
        }
      }

      // Progressive muxed MP4 formats (single URL: e.g. 720p itag 22 or 360p itag 18)
      progressiveFormats
        .filter { it.hasVideo && it.hasAudio }
        .sortedWith(
          compareByDescending<ParsedFormat> { it.height }
            .thenByDescending { it.mimeType.startsWith("video/mp4") }
            .thenByDescending { it.bitrate }
        )
        .forEach { p ->
          add(
            CandidateStream(
              videoUrl = p.url,
              media3MimeType = null,
              containerMimeType = p.mimeType,
              priorityLabel = "Progressive ${p.height}p",
            )
          )
        }

      // DASH MPD fallback if available
      if (dashUrl != null) {
        add(
          CandidateStream(
            videoUrl = dashUrl,
            media3MimeType = MimeTypes.APPLICATION_MPD,
            containerMimeType = MimeTypes.APPLICATION_MPD,
            priorityLabel = "DASH Adaptive",
          )
        )
      }
    }

    return ParsedYouTubePlayerResponse(
      playabilityStatus = status,
      playabilityReason = reason,
      title = title,
      author = author,
      durationMs = durationMs,
      isLive = isLive,
      candidates = candidates,
      captionTracks = captions,
    )
  }

  private fun parseFormatsArray(
    array: JSONArray?,
    signatureOps: List<CipherOp> = emptyList(),
  ): List<ParsedFormat> {
    if (array == null || array.length() == 0) return emptyList()
    val result = ArrayList<ParsedFormat>(array.length())
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      val directUrl = item.optString("url").trim().takeIf { it.startsWith("http") }
      val cipherRaw =
        item.optString("signatureCipher").trim().ifEmpty { item.optString("cipher").trim() }
      val url =
        directUrl
          ?: decodeSignatureCipher(cipherRaw, signatureOps)?.takeIf { it.startsWith("http") }
          ?: continue
      val rawMime = item.optString("mimeType").trim()
      val baseMime = rawMime.substringBefore(';').trim().lowercase()
      val codecs =
        Regex("""codecs="([^"]+)"""").find(rawMime)?.groupValues?.getOrNull(1).orEmpty().lowercase()
      val width = item.optInt("width", 0)
      val height = item.optInt("height", 0)
      val bitrate = item.optInt("bitrate", 0)
      val itag = item.optInt("itag", -1)
      val isVideoMime = baseMime.startsWith("video/")
      val isAudioMime = baseMime.startsWith("audio/")
      val audioTrackObj = item.optJSONObject("audioTrack")
      val isDefaultAudio =
        audioTrackObj?.optBoolean("audioIsDefault", true) ?: true
      val hasAudio =
        isAudioMime ||
          item.has("audioChannels") ||
          item.has("audioSampleRate") ||
          codecs.contains("mp4a") ||
          codecs.contains("opus") ||
          codecs.contains("vorbis")
      val hasVideo = isVideoMime && (width > 0 || height > 0 || codecs.isNotEmpty())
      result.add(
        ParsedFormat(
          itag = itag,
          url = url,
          mimeType = baseMime.ifEmpty { "video/mp4" },
          codecs = codecs,
          width = width,
          height = height,
          bitrate = bitrate,
          hasAudio = hasAudio,
          hasVideo = hasVideo,
          isDefaultAudio = isDefaultAudio,
        )
      )
    }
    return result
  }

  private fun parseCaptions(
    videoId: String,
    captionsObj: JSONObject?,
  ): List<ExternalSubtitleAttachment> {
    val tracksArray =
      captionsObj
        ?.optJSONObject("playerCaptionsTracklistRenderer")
        ?.optJSONArray("captionTracks") ?: return emptyList()

    val result = ArrayList<ExternalSubtitleAttachment>()
    for (i in 0 until minOf(tracksArray.length(), 6)) {
      val obj = tracksArray.optJSONObject(i) ?: continue
      val rawBase = obj.optString("baseUrl").trim().takeIf { it.startsWith("http") } ?: continue
      val vttUrl =
        if (rawBase.contains("fmt=")) rawBase
        else if (rawBase.contains('?')) "$rawBase&fmt=vtt"
        else "$rawBase?fmt=vtt"
      val lang = obj.optString("languageCode").trim().takeIf { it.isNotBlank() } ?: "und"
      val label =
        obj.optJSONObject("name")?.optString("simpleText")?.trim()?.takeIf { it.isNotBlank() }
          ?: obj.optJSONObject("name")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?.trim()?.takeIf { it.isNotBlank() }
          ?: lang.uppercase()
      result.add(
        ExternalSubtitleAttachment(
          videoId = videoId,
          subtitleUri = vttUrl,
          displayName = "$label (YouTube CC)",
          mimeType = MimeTypes.TEXT_VTT,
          language = lang,
          isAutoDiscovered = true,
        )
      )
    }
    return result
  }

  internal fun pickFirstReachableStream(
    originalUrl: String,
    parsed: ParsedYouTubePlayerResponse,
    headers: Map<String, String>,
    skipUrls: Set<String> = emptySet(),
    sourceTag: String? = null,
    verifier: (String, Map<String, String>, Boolean) -> Boolean = ::verifyStreamReachable,
  ): ResolvedNetworkStream? {
    if (parsed.candidates.isEmpty()) return null
    val verifiedStreams = ArrayList<ResolvedNetworkStream>(4)
    var hasProgressiveMuxed = false

    for (candidate in parsed.candidates) {
      if (candidate.videoUrl in skipUrls || candidate.companionAudioUrl in skipUrls) {
        continue
      }
      val isProgressive = candidate.priorityLabel.startsWith("Progressive", ignoreCase = true)
      if (verifiedStreams.size >= 3 && (!isProgressive || hasProgressiveMuxed)) {
        continue
      }
      val isManifest =
        candidate.media3MimeType == MimeTypes.APPLICATION_M3U8 ||
          candidate.media3MimeType == MimeTypes.APPLICATION_MPD
      if (!verifier(candidate.videoUrl, headers, isManifest)) {
        continue
      }
      val companionAudio = candidate.companionAudioUrl
      if (companionAudio != null && !verifier(companionAudio, headers, false)) {
        continue
      }
      if (isProgressive) hasProgressiveMuxed = true
      verifiedStreams.add(
        ResolvedNetworkStream(
          originalUrl = originalUrl,
          resolvedUrl = candidate.videoUrl,
          media3MimeType = candidate.media3MimeType,
          containerMimeType = candidate.containerMimeType,
          companionAudioUrl = companionAudio,
          companionAudioMimeType = candidate.companionAudioMimeType,
          requestHeaders = headers,
          resolvedTitle = parsed.title,
          resolvedAuthor = parsed.author,
          resolvedDurationMs = parsed.durationMs,
          isLive = parsed.isLive,
          subtitleTracks = parsed.captionTracks,
          sourceTag = sourceTag,
        )
      )
      if (verifiedStreams.size >= 4 && hasProgressiveMuxed) break
    }
    val primary = verifiedStreams.firstOrNull() ?: return null
    return primary.copy(fallbackStreams = verifiedStreams.drop(1))
  }

  internal fun verifyStreamReachable(
    url: String,
    headers: Map<String, String>,
    isManifest: Boolean,
    depth: Int = 0,
    client: OkHttpClient = verifyClient,
  ): Boolean {
    // Use Range 0-2047 with Accept-Encoding: identity to match ExoPlayer's DataSource headers,
    // falling back to un-ranged GET only if a non-googlevideo server rejects Range.
    val useRangeProbe = !isManifest && depth == 0
    val builder = Request.Builder().url(url).get()
    if (useRangeProbe) {
      builder.header("Range", "bytes=0-2047")
    }
    if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
      builder.header("Accept-Encoding", "identity")
    }
    headers.forEach { (k, v) -> builder.header(k, v) }
    return runCatching {
      client.newCall(builder.build()).execute().use { initialResp ->
        val resp =
          if (
            useRangeProbe &&
              !url.contains("googlevideo.com", ignoreCase = true) &&
              initialResp.code in setOf(400, 405, 416)
          ) {
            initialResp.close()
            val retryBuilder = Request.Builder().url(url).get()
            if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
              retryBuilder.header("Accept-Encoding", "identity")
            }
            headers.forEach { (k, v) -> retryBuilder.header(k, v) }
            client.newCall(retryBuilder.build()).execute()
          } else {
            initialResp
          }
        resp.use { r ->
          if (!r.isSuccessful) return@use false
          val finalUrl = r.request.url.toString()
          val contentType = r.header("Content-Type")?.lowercase().orEmpty()
          if (contentType.contains("text/html") || contentType.contains("application/xhtml")) {
            return@use false
          }

          if (!isManifest) {
            val peekBytes =
              r.body?.source()?.let { src ->
                src.request(256L)
                val buf = src.buffer.clone()
                val count = minOf(buf.size, 256L).toInt()
                if (count > 0) buf.readByteArray(count.toLong()) else ByteArray(0)
              } ?: ByteArray(0)
            if (peekBytes.isNotEmpty()) {
              val preview = peekBytes.decodeToString(0, minOf(peekBytes.size, 256)).trimStart().lowercase()
              if (preview.startsWith("<!doctype html") || preview.startsWith("<html")) {
                return@use false
              }
            }
            // For googlevideo.com (including proxy redirects), verify mid-stream offsets (128 KB and 1 MB)
            // so URLs that only permit init bytes and return HTTP 403 on media chunks are rejected before playback.
            val totalSize = parseTotalBytesFromContentRange(r.header("Content-Range"))
            if (
              depth == 0 &&
                finalUrl.contains("googlevideo.com", ignoreCase = true) &&
                (totalSize > 262_144L || (totalSize <= 0L && r.code == 206))
            ) {
              fun probeOffsetOk(rangeSpec: String, strictSuccessRequired: Boolean): Boolean {
                val chunkProbe = Request.Builder().url(finalUrl).get().header("Range", rangeSpec)
                if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                  chunkProbe.header("Accept-Encoding", "identity")
                }
                headers.forEach { (k, v) -> chunkProbe.header(k, v) }
                return runCatching {
                  client.newCall(chunkProbe.build()).execute().use { cr ->
                    when {
                      cr.code == 401 || cr.code == 403 || cr.code == 410 -> false
                      cr.isSuccessful -> true
                      !strictSuccessRequired && cr.code == 416 -> true
                      else -> false
                    }
                  }
                }.getOrDefault(false)
              }

              if (!probeOffsetOk("bytes=131072-133119", strictSuccessRequired = totalSize > 262_144L)) {
                return@use false
              }
              if (
                totalSize > 1_200_000L &&
                  !probeOffsetOk("bytes=1048576-1050623", strictSuccessRequired = true)
              ) {
                return@use false
              }
            }
            return@use true
          }

          val maxManifestBytes = 2_097_152L
          var manifestTruncated = false
          val manifestText =
            r.body?.source()?.let { src ->
              src.request(maxManifestBytes)
              val buf = src.buffer.clone()
              val count = minOf(buf.size, maxManifestBytes)
              manifestTruncated = count >= maxManifestBytes && !src.exhausted()
              if (count > 0L) buf.readUtf8(count) else ""
            }.orEmpty()

          val trimmed = manifestText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
          val isHls = contentType.contains("mpegurl") || trimmed.startsWith("#EXTM3U")
          if (isHls) {
            if (!trimmed.startsWith("#EXTM3U")) return@use false
            return@use verifyHlsManifestTargets(
              manifestUrl = finalUrl,
              manifestText = manifestText,
              headers = headers,
              depth = depth,
              client = client,
              wasTruncated = manifestTruncated,
            )
          }

          val isDash = contentType.contains("dash") || manifestText.contains("<MPD", ignoreCase = true)
          if (isDash) {
            val rawBaseMediaUrl =
              Regex("""<BaseURL[^>]*>\s*([^<\s]+)\s*</BaseURL>""", RegexOption.IGNORE_CASE)
                .find(manifestText)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace("&amp;", "&")
            val resolvedBaseMediaUrl =
              rawBaseMediaUrl?.let { resolveRelativeUrl(finalUrl, it) }
            return@use if (resolvedBaseMediaUrl != null && depth < 2) {
              verifyStreamReachable(resolvedBaseMediaUrl, headers, isManifest = false, depth = depth + 1, client = client)
            } else {
              true
            }
          }
          false
        }
      }
    }.getOrDefault(false)
  }

  private fun parseTotalBytesFromContentRange(header: String?): Long {
    if (header.isNullOrBlank()) return -1L
    val slash = header.lastIndexOf('/')
    if (slash < 0 || slash + 1 >= header.length) return -1L
    return header.substring(slash + 1).trim().toLongOrNull() ?: -1L
  }

  private fun verifyHlsManifestTargets(
    manifestUrl: String,
    manifestText: String,
    headers: Map<String, String>,
    depth: Int,
    client: OkHttpClient,
    wasTruncated: Boolean = false,
  ): Boolean {
    val rawLines =
      manifestText
        .trimStart('\uFEFF')
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()
    val lines =
      if (wasTruncated && !manifestText.endsWith('\n') && !manifestText.endsWith('\r') && rawLines.size > 1) {
        rawLines.dropLast(1)
      } else {
        rawLines
      }
    if (lines.isEmpty()) return false

    // Check fMP4 init segment if present (#EXT-X-MAP:URI="...")
    val mapUri =
      lines.firstNotNullOfOrNull { line ->
        if (line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
          Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
        } else {
          null
        }
      }
    if (mapUri != null) {
      val resolvedMap = resolveRelativeUrl(manifestUrl, mapUri) ?: return false
      val mapReachable =
        verifyStreamReachable(
          url = resolvedMap,
          headers = headers,
          isManifest = false,
          depth = depth + 1,
          client = client,
        )
      if (!mapReachable) return false
    }

    // Collect alternate audio/media playlists (#EXT-X-MEDIA:...URI="...")
    val mediaPlaylistUrls =
      lines.mapNotNull { line ->
        if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) {
          Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)?.let { uri ->
            resolveRelativeUrl(manifestUrl, uri)
          }
        } else {
          null
        }
      }

    // Master playlist: check top, secondary, and lowest variants (#EXT-X-STREAM-INF -> next non-comment line)
    val variantUrls = ArrayList<String>(6)
    var nextLineIsVariant = false
    for (line in lines) {
      if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
        nextLineIsVariant = true
        continue
      }
      if (nextLineIsVariant && !line.startsWith("#")) {
        nextLineIsVariant = false
        resolveRelativeUrl(manifestUrl, line)?.let { variantUrls.add(it) }
      }
    }
    if (variantUrls.isNotEmpty()) {
      if (depth >= 2) return false
      val variantCandidates =
        listOfNotNull(
          variantUrls.firstOrNull(),
          variantUrls.getOrNull(1),
          variantUrls.lastOrNull(),
        ).distinct()
      val variantReachable =
        variantCandidates.any { variantUrl ->
          verifyStreamReachable(
            url = variantUrl,
            headers = headers,
            isManifest = true,
            depth = depth + 1,
            client = client,
          )
        }
      if (!variantReachable) return false
      if (mediaPlaylistUrls.isNotEmpty()) {
        return mediaPlaylistUrls.take(2).any { mediaUrl ->
          verifyStreamReachable(
            url = mediaUrl,
            headers = headers,
            isManifest = true,
            depth = depth + 1,
            client = client,
          )
        }
      }
      return true
    }

    // Audio-only or standalone alternate media playlist
    if (mediaPlaylistUrls.isNotEmpty() && depth < 2) {
      return mediaPlaylistUrls.take(2).any { mediaUrl ->
        verifyStreamReachable(
          url = mediaUrl,
          headers = headers,
          isManifest = true,
          depth = depth + 1,
          client = client,
        )
      }
    }

    // Media playlist: verify first, second, and tail segment so playlists that allow sq=0 but 403 later are caught
    val segmentLines = lines.filter { !it.startsWith("#") }
    if (segmentLines.isEmpty()) {
      return mapUri != null
    }
    val segmentsToCheck =
      listOfNotNull(
        segmentLines.firstOrNull(),
        segmentLines.getOrNull(1),
        segmentLines.lastOrNull(),
      ).distinct()
    return segmentsToCheck.all { seg ->
      val segmentUrl = resolveRelativeUrl(manifestUrl, seg) ?: return@all false
      verifyStreamReachable(
        url = segmentUrl,
        headers = headers,
        isManifest = false,
        depth = depth + 1,
        client = client,
      )
    }
  }

  private fun resolveRelativeUrl(baseUrl: String, target: String): String? =
    baseUrl.toHttpUrlOrNull()?.resolve(target.trim())?.toString()

  private suspend fun resolveViaProxyFallbacksConcurrently(
    originalUrl: String,
    videoId: String,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackDurationMs: Long,
    fallbackCaptions: List<ExternalSubtitleAttachment>,
    skipUrls: Set<String>,
    skipSourceTags: Set<String> = emptySet(),
  ): ResolvedNetworkStream? =
    withTimeoutOrNull(11_000L) {
      coroutineScope {
        val winner = CompletableDeferred<ResolvedNetworkStream?>()
        val pipedJobs =
          pipedFallbacks
            .filter { "PIPED:$it" !in skipSourceTags }
            .map { base ->
              launch(Dispatchers.IO) {
                val resolved =
                  resolveSinglePipedInstance(
                    base = base,
                    originalUrl = originalUrl,
                    videoId = videoId,
                    fallbackTitle = fallbackTitle,
                    fallbackAuthor = fallbackAuthor,
                    fallbackDurationMs = fallbackDurationMs,
                    fallbackCaptions = fallbackCaptions,
                    skipUrls = skipUrls,
                  )
                if (resolved != null) {
                  winner.complete(resolved)
                }
              }
            }
        val invidiousJobs =
          invidiousFallbacks
            .filter { "INVIDIOUS:$it" !in skipSourceTags }
            .map { base ->
              launch(Dispatchers.IO) {
                val resolved =
                  resolveSingleInvidiousInstance(
                    base = base,
                    originalUrl = originalUrl,
                    videoId = videoId,
                    fallbackTitle = fallbackTitle,
                    fallbackAuthor = fallbackAuthor,
                    fallbackDurationMs = fallbackDurationMs,
                    fallbackCaptions = fallbackCaptions,
                    skipUrls = skipUrls,
                  )
                if (resolved != null) {
                  winner.complete(resolved)
                }
              }
            }
        val allJobs = pipedJobs + invidiousJobs
        if (allJobs.isEmpty()) return@coroutineScope null
        val watcher =
          launch {
            allJobs.forEach { it.join() }
            winner.complete(null)
          }
        val result = winner.await()
        watcher.cancel()
        allJobs.forEach { it.cancel() }
        result
      }
    }

  private fun buildProxyCandidateList(
    hlsUrl: String?,
    adaptiveVideos: List<Triple<String, String, Int>>,
    adaptiveAudios: List<Pair<String, Int>>,
    muxedVideos: List<Pair<String, String>>,
    originalUrl: String,
    headers: Map<String, String>,
    title: String?,
    author: String?,
    durationMs: Long,
    isLive: Boolean,
    captions: List<ExternalSubtitleAttachment>,
    verifier: (String, Map<String, String>, Boolean) -> Boolean = ::verifyStreamReachable,
    sourceTag: String? = null,
  ): ResolvedNetworkStream? {
    val verified = ArrayList<ResolvedNetworkStream>(3)

    if (hlsUrl != null && verifier(hlsUrl, headers, true)) {
      verified.add(
        ResolvedNetworkStream(
          originalUrl = originalUrl,
          resolvedUrl = hlsUrl,
          media3MimeType = MimeTypes.APPLICATION_M3U8,
          containerMimeType = MimeTypes.APPLICATION_M3U8,
          requestHeaders = headers,
          resolvedTitle = title,
          resolvedAuthor = author,
          resolvedDurationMs = durationMs,
          isLive = isLive,
          subtitleTracks = captions,
          sourceTag = sourceTag,
        )
      )
    }

    val verifiedAudioUrl =
      adaptiveAudios.take(2).firstOrNull { (audioUrl, _) ->
        verifier(audioUrl, headers, false)
      }?.first

    if (verifiedAudioUrl != null) {
      for ((videoUrl, mime, _) in adaptiveVideos.take(3)) {
        if (verified.size >= 3) break
        if (verifier(videoUrl, headers, false)) {
          verified.add(
            ResolvedNetworkStream(
              originalUrl = originalUrl,
              resolvedUrl = videoUrl,
              media3MimeType = null,
              containerMimeType = mime,
              companionAudioUrl = verifiedAudioUrl,
              requestHeaders = headers,
              resolvedTitle = title,
              resolvedAuthor = author,
              resolvedDurationMs = durationMs,
              isLive = isLive,
              subtitleTracks = captions,
              sourceTag = sourceTag,
            )
          )
        }
      }
    }

    for ((muxedUrl, muxedMime) in muxedVideos.take(3)) {
      if (verified.size >= 3) break
      if (verifier(muxedUrl, headers, false)) {
        verified.add(
          ResolvedNetworkStream(
            originalUrl = originalUrl,
            resolvedUrl = muxedUrl,
            media3MimeType = null,
            containerMimeType = muxedMime,
            requestHeaders = headers,
            resolvedTitle = title,
            resolvedAuthor = author,
            resolvedDurationMs = durationMs,
            isLive = isLive,
            subtitleTracks = captions,
            sourceTag = sourceTag,
          )
        )
      }
    }

    val primary = verified.firstOrNull() ?: return null
    return primary.copy(fallbackStreams = verified.drop(1))
  }

  private fun resolveSinglePipedInstance(
    base: String,
    originalUrl: String,
    videoId: String,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackDurationMs: Long,
    fallbackCaptions: List<ExternalSubtitleAttachment>,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    val browserHeaders = mapOf("User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT)
    return runCatching {
      val req =
        Request.Builder()
          .url("$base/streams/$videoId")
          .get()
          .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
          .build()
      proxyClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
        val json = JSONObject(body)
        val title = json.optString("title").trim().takeIf { it.isNotBlank() } ?: fallbackTitle
        val author = json.optString("uploader").trim().takeIf { it.isNotBlank() } ?: fallbackAuthor
        val durationMs =
          json.optLong("duration", 0L).takeIf { it > 0L }?.times(1_000L) ?: fallbackDurationMs
        val isLive = json.optBoolean("livestream", false)

        val hls = json.optString("hls").trim().takeIf { it.startsWith("http") && it !in skipUrls }
        val videoStreams = json.optJSONArray("videoStreams")
        val audioStreams = json.optJSONArray("audioStreams")

        data class VideoEntry(val url: String, val mime: String, val rank: Int, val height: Int)
        val adaptiveVideoEntries = ArrayList<VideoEntry>()
        val muxedEntries = ArrayList<Pair<Pair<String, String>, Int>>()
        if (videoStreams != null) {
          for (i in 0 until videoStreams.length()) {
            val vs = videoStreams.optJSONObject(i) ?: continue
            val u = vs.optString("url").trim().takeIf { it.startsWith("http") && it !in skipUrls } ?: continue
            val mime =
              vs.optString("mimeType").substringBefore(';').trim().takeIf { it.isNotBlank() }
                ?: "video/mp4"
            val codec = vs.optString("codec").lowercase()
            val h = vs.optInt("height", 0)
            if (vs.optBoolean("videoOnly", true)) {
              if (h !in 144..1920) continue
              val rank =
                when {
                  codec.contains("avc") || codec.contains("h264") -> 3
                  codec.contains("vp9") || mime == "video/webm" -> 2
                  !codec.contains("av01") -> 1
                  else -> 0
                }
              adaptiveVideoEntries.add(VideoEntry(u, mime, rank, h))
            } else {
              muxedEntries.add((u to mime) to h)
            }
          }
        }
        val sortedAdaptiveVideos =
          adaptiveVideoEntries
            .sortedWith(compareByDescending<VideoEntry> { it.rank }.thenByDescending { it.height })
            .map { Triple(it.url, it.mime, it.height) }
        val sortedMuxed =
          muxedEntries.sortedByDescending { it.second }.map { it.first }

        val audioEntries = ArrayList<Pair<String, Int>>()
        if (audioStreams != null) {
          for (i in 0 until audioStreams.length()) {
            val a = audioStreams.optJSONObject(i) ?: continue
            val u = a.optString("url").trim().takeIf { it.startsWith("http") && it !in skipUrls } ?: continue
            val br = a.optInt("bitrate", 0)
            audioEntries.add(u to br)
          }
        }
        val sortedAudios = audioEntries.sortedByDescending { it.second }

        buildProxyCandidateList(
          hlsUrl = hls,
          adaptiveVideos = sortedAdaptiveVideos,
          adaptiveAudios = sortedAudios,
          muxedVideos = sortedMuxed,
          originalUrl = originalUrl,
          headers = browserHeaders,
          title = title,
          author = author,
          durationMs = durationMs,
          isLive = isLive,
          captions = fallbackCaptions,
          sourceTag = "PIPED:$base",
        )
      }
    }.getOrNull()
  }

  private fun resolveSingleInvidiousInstance(
    base: String,
    originalUrl: String,
    videoId: String,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackDurationMs: Long,
    fallbackCaptions: List<ExternalSubtitleAttachment>,
    skipUrls: Set<String>,
  ): ResolvedNetworkStream? {
    val browserHeaders = mapOf("User-Agent" to NetworkStreamResolver.BROWSER_USER_AGENT)
    return runCatching {
      val req =
        Request.Builder()
          .url("$base/api/v1/videos/$videoId?local=true")
          .get()
          .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
          .build()
      proxyClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          val directLocalMuxed =
            listOf(
              "$base/latest_version?id=$videoId&itag=22&local=true" to "video/mp4",
              "$base/latest_version?id=$videoId&itag=18&local=true" to "video/mp4",
            ).filter { (url, _) -> url !in skipUrls }
          return@use if (directLocalMuxed.isNotEmpty()) {
            buildProxyCandidateList(
              hlsUrl = null,
              adaptiveVideos = emptyList(),
              adaptiveAudios = emptyList(),
              muxedVideos = directLocalMuxed,
              originalUrl = originalUrl,
              headers = browserHeaders,
              title = fallbackTitle,
              author = fallbackAuthor,
              durationMs = fallbackDurationMs,
              isLive = false,
              captions = fallbackCaptions,
              sourceTag = "INVIDIOUS:$base",
            )
          } else {
            null
          }
        }
        val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
        val json = JSONObject(body)
        val title = json.optString("title").trim().takeIf { it.isNotBlank() } ?: fallbackTitle
        val author = json.optString("author").trim().takeIf { it.isNotBlank() } ?: fallbackAuthor
        val durationMs =
          json.optLong("lengthSeconds", 0L).takeIf { it > 0L }?.times(1_000L) ?: fallbackDurationMs
        val isLive = json.optBoolean("liveNow", false)

        fun normalizeProxyUrl(raw: String): String? {
          val trimmed = raw.trim()
          val normalized =
            when {
              trimmed.startsWith("http") -> trimmed
              trimmed.startsWith("/") -> "$base$trimmed"
              else -> null
            }
          return normalized?.takeIf { it !in skipUrls }
        }

        val hls = normalizeProxyUrl(json.optString("hlsUrl"))

        data class VideoEntry(val url: String, val mime: String, val rank: Int, val height: Int)
        data class AudioEntry(val url: String, val rank: Int, val bitrate: Int)
        val adaptiveVideos = ArrayList<VideoEntry>()
        val adaptiveAudios = ArrayList<AudioEntry>()
        val adaptiveFormats = json.optJSONArray("adaptiveFormats")
        if (adaptiveFormats != null) {
          for (i in 0 until adaptiveFormats.length()) {
            val af = adaptiveFormats.optJSONObject(i) ?: continue
            val u = normalizeProxyUrl(af.optString("url")) ?: continue
            val rawType = af.optString("type").lowercase()
            val baseMime = rawType.substringBefore(';').trim().ifEmpty { "video/mp4" }
            if (baseMime.startsWith("video/")) {
              val h =
                af.optString("resolution").removeSuffix("p").toIntOrNull()
                  ?: af.optString("size").substringAfter('x', "0").toIntOrNull()
                  ?: 0
              if (h !in 144..1920) continue
              val rank =
                when {
                  rawType.contains("avc1") || rawType.contains("h264") -> 3
                  rawType.contains("vp9") || baseMime == "video/webm" -> 2
                  !rawType.contains("av01") -> 1
                  else -> 0
                }
              adaptiveVideos.add(VideoEntry(u, baseMime, rank, h))
            } else if (baseMime.startsWith("audio/")) {
              val br = af.optString("bitrate").toIntOrNull() ?: af.optInt("bitrate", 0)
              val rank = if (baseMime.startsWith("audio/mp4")) 2 else 1
              adaptiveAudios.add(AudioEntry(u, rank, br))
            }
          }
        }
        val sortedAdaptiveVideos =
          adaptiveVideos
            .sortedWith(compareByDescending<VideoEntry> { it.rank }.thenByDescending { it.height })
            .map { Triple(it.url, it.mime, it.height) }
        val sortedAdaptiveAudios =
          adaptiveAudios
            .sortedWith(compareByDescending<AudioEntry> { it.rank }.thenByDescending { it.bitrate })
            .map { it.url to it.bitrate }

        val muxedEntries = ArrayList<Pair<Pair<String, String>, Int>>()
        val formatStreams = json.optJSONArray("formatStreams")
        if (formatStreams != null) {
          for (i in 0 until formatStreams.length()) {
            val fs = formatStreams.optJSONObject(i) ?: continue
            val u = normalizeProxyUrl(fs.optString("url")) ?: continue
            val res = fs.optString("resolution").removeSuffix("p").toIntOrNull() ?: 0
            val mime =
              fs.optString("type").substringBefore(';').trim().takeIf { it.isNotBlank() }
                ?: "video/mp4"
            muxedEntries.add((u to mime) to res)
          }
        }
        // Always include local=true Invidious proxy stream endpoints as fallback so IP-bound googlevideo URLs bypass bot checks
        listOf(22 to 720, 18 to 360).forEach { (itag, height) ->
          val localEndpoint = "$base/latest_version?id=$videoId&itag=$itag&local=true"
          if (localEndpoint !in skipUrls && muxedEntries.none { it.first.first == localEndpoint }) {
            muxedEntries.add((localEndpoint to "video/mp4") to height)
          }
        }
        val sortedMuxed = muxedEntries.sortedByDescending { it.second }.map { it.first }

        buildProxyCandidateList(
          hlsUrl = hls,
          adaptiveVideos = sortedAdaptiveVideos,
          adaptiveAudios = sortedAdaptiveAudios,
          muxedVideos = sortedMuxed,
          originalUrl = originalUrl,
          headers = browserHeaders,
          title = title,
          author = author,
          durationMs = durationMs,
          isLive = isLive,
          captions = fallbackCaptions,
          sourceTag = "INVIDIOUS:$base",
        )
      }
    }.getOrNull()
  }
}
