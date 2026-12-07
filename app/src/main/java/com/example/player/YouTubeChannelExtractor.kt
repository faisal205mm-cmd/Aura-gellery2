package com.example.player

import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extracts public channel videos, Shorts, and playlists from YouTube channel/handle/playlist URLs
 * without requiring an API key or login, with RSS Atom + Invidious/Piped fallbacks.
 */
internal object YouTubeChannelExtractor {

  private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

  private val client: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(5_500L, TimeUnit.MILLISECONDS)
      .readTimeout(8_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val invidiousHosts =
    listOf(
      "https://inv.nadeko.net",
      "https://yewtu.be",
      "https://invidious.nerdvpn.de",
    )

  private val pipedApiHosts =
    listOf(
      "https://pipedapi.kavin.rocks",
      "https://pipedapi.adminforge.de",
    )

  fun resolve(
    normalizedUrl: String,
    customTitle: String? = null,
  ): ChannelResolutionOutcome {
    val uri = runCatching { URI(normalizedUrl) }.getOrNull()
      ?: return ChannelResolutionOutcome.Failed("Invalid YouTube channel or playlist URL.")

    val rawPath = uri.rawPath.orEmpty()
    val pathSegments = rawPath.split('/').filter { it.isNotBlank() }
    val firstSeg = pathSegments.firstOrNull()?.lowercase().orEmpty()
    val queryMap = parseQuery(uri.rawQuery)
    val playlistId = queryMap["list"]?.takeIf { it.isNotBlank() }

    if (firstSeg == "feeds") {
      val xml = fetchText(normalizedUrl)
      if (!xml.isNullOrBlank()) {
        val parsed = parseYouTubeAtomFeed(xml, null, normalizedUrl, customTitle)
        if (parsed != null && parsed.videos.isNotEmpty()) {
          return ChannelResolutionOutcome.ChannelFound(parsed)
        }
      }
      return ChannelResolutionOutcome.Failed("Could not read any videos from this YouTube feed.")
    }

    val targetFetchUrls =
      when {
        firstSeg == "playlist" && playlistId != null ->
          listOf("https://www.youtube.com/playlist?list=$playlistId")
        firstSeg.startsWith("@") || firstSeg in setOf("channel", "c", "user") -> {
          val baseSegments = pathSegments.take(2)
          val requestedTab = pathSegments.getOrNull(2)?.lowercase()
          val basePath = "/" + baseSegments.joinToString("/")
          when (requestedTab) {
            "shorts", "streams", "videos" ->
              listOf(
                "https://www.youtube.com$basePath/$requestedTab",
                "https://www.youtube.com$basePath",
              )
            else ->
              listOf(
                "https://www.youtube.com$basePath/videos",
                "https://www.youtube.com$basePath/shorts",
                "https://www.youtube.com$basePath",
              )
          }
        }
        else -> listOf(normalizedUrl)
      }

    var discoveredChannelId: String? =
      if (firstSeg == "channel") pathSegments.getOrNull(1) else null
    var discoveredTitle: String? = customTitle?.trim()?.takeIf { it.isNotBlank() }
    val collected = LinkedHashMap<String, ChannelVideoItem>()

    for (fetchUrl in targetFetchUrls) {
      val html = fetchHtml(fetchUrl) ?: continue
      if (discoveredChannelId == null) {
        discoveredChannelId = extractChannelIdFromHtml(html)
      }
      val initialData = YouTubeStreamResolver.extractBalancedJsonAfter(html, "ytInitialData")
      if (initialData != null) {
        val parsed =
          extractYouTubeChannelFromInitialData(
            initialData = initialData,
            fallbackChannelTitle = discoveredTitle,
            channelUrl = normalizedUrl,
            customTitle = customTitle,
          )
        if (discoveredTitle == null && parsed.channelTitle.isNotBlank()) {
          discoveredTitle = parsed.channelTitle
        }
        parsed.videos.forEach { v -> collected.putIfAbsent(v.id, v) }

        // Fetch one continuation batch if available and we want more videos
        if (collected.size in 1..45) {
          val continuationToken = findFirstContinuationToken(initialData)
          val apiKey =
            Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
          val visitorData =
            Regex(""""visitorData"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
          if (!continuationToken.isNullOrBlank() && !apiKey.isNullOrBlank()) {
            val contJson = fetchBrowseContinuation(continuationToken, apiKey, visitorData)
            if (contJson != null) {
              val more =
                extractYouTubeChannelFromInitialData(
                  initialData = contJson,
                  fallbackChannelTitle = discoveredTitle,
                  channelUrl = normalizedUrl,
                  customTitle = customTitle,
                )
              more.videos.forEach { v -> collected.putIfAbsent(v.id, v) }
            }
          }
        }
      }
      if (collected.size >= 15) break
    }

    // Fallback 1: Official YouTube Atom RSS feed (returns latest 15 videos cleanly even on strict HTML rate limits)
    if (collected.size < 3) {
      val feedUrl =
        when {
          !playlistId.isNullOrBlank() ->
            "https://www.youtube.com/feeds/videos.xml?playlist_id=${URLEncoder.encode(playlistId, "UTF-8")}"
          !discoveredChannelId.isNullOrBlank() ->
            "https://www.youtube.com/feeds/videos.xml?channel_id=${URLEncoder.encode(discoveredChannelId, "UTF-8")}"
          else -> null
        }
      if (feedUrl != null) {
        val xml = fetchText(feedUrl)
        if (!xml.isNullOrBlank()) {
          val parsedFeed = parseYouTubeAtomFeed(xml, discoveredTitle, normalizedUrl, customTitle)
          if (parsedFeed != null) {
            if (discoveredTitle == null) discoveredTitle = parsedFeed.channelTitle
            parsedFeed.videos.forEach { v -> collected.putIfAbsent(v.id, v) }
          }
        }
      }
    }

    // Fallback 2: Invidious / Piped public channel endpoints if HTML + RSS were sparse
    if (collected.isEmpty()) {
      val proxyResult =
        resolveViaPublicYouTubeMirrors(
          channelId = discoveredChannelId,
          playlistId = playlistId,
          channelUrl = normalizedUrl,
          customTitle = customTitle ?: discoveredTitle,
        )
      if (proxyResult != null && proxyResult.videos.isNotEmpty()) {
        return ChannelResolutionOutcome.ChannelFound(proxyResult)
      }
    }

    val videoList = collected.values.take(60)
    if (videoList.isEmpty()) {
      return ChannelResolutionOutcome.Failed(
        "No public videos found on this YouTube channel or playlist."
      )
    }

    val finalChannelName =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: discoveredTitle?.takeIf { it.isNotBlank() }
        ?: videoList.firstOrNull()?.channelName?.takeIf { it.isNotBlank() }
        ?: "YouTube Channel"

    return ChannelResolutionOutcome.ChannelFound(
      ChannelFeed(
        channelId = discoveredChannelId ?: playlistId ?: normalizedUrl.hashCode().toString(),
        channelUrl = normalizedUrl,
        channelTitle = finalChannelName,
        sourceHost = uri.host?.lowercase() ?: "www.youtube.com",
        sourceBadge = if (playlistId != null) "YouTube Playlist" else "YouTube Channel",
        videos = videoList.map { it.copy(channelName = finalChannelName) },
      )
    )
  }

  internal fun extractYouTubeChannelFromInitialData(
    initialData: JSONObject,
    fallbackChannelTitle: String?,
    channelUrl: String,
    customTitle: String? = null,
  ): ChannelFeed {
    val metaTitle =
      initialData.optJSONObject("metadata")
        ?.optJSONObject("channelMetadataRenderer")
        ?.optString("title")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: initialData.optJSONObject("header")
          ?.optJSONObject("pageHeaderRenderer")
          ?.optString("pageTitle")
          ?.trim()
          ?.takeIf { it.isNotBlank() }
        ?: initialData.optJSONObject("header")
          ?.optJSONObject("c4TabbedHeaderRenderer")
          ?.optString("title")
          ?.trim()
          ?.takeIf { it.isNotBlank() }
        ?: initialData.optJSONObject("header")
          ?.optJSONObject("playlistHeaderRenderer")
          ?.optJSONObject("title")
          ?.optString("simpleText")
          ?.trim()
          ?.takeIf { it.isNotBlank() }

    val channelTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: metaTitle
        ?: fallbackChannelTitle
        ?: "YouTube Channel"

    val channelId =
      initialData.optJSONObject("metadata")
        ?.optJSONObject("channelMetadataRenderer")
        ?.optString("externalId")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: channelUrl.hashCode().toString()

    val collected = LinkedHashMap<String, ChannelVideoItem>()
    walkJsonForVideos(initialData, channelTitle, collected)

    return ChannelFeed(
      channelId = channelId,
      channelUrl = channelUrl,
      channelTitle = channelTitle,
      sourceHost = "www.youtube.com",
      sourceBadge = "YouTube Channel",
      videos = collected.values.toList(),
    )
  }

  internal fun parseYouTubeAtomFeed(
    xml: String,
    fallbackChannelTitle: String?,
    channelUrl: String,
    customTitle: String? = null,
  ): ChannelFeed? {
    if (!xml.contains("<entry>", ignoreCase = true)) return null
    val feedHeader = xml.substringBefore("<entry>")
    val feedTitle =
      extractXmlTagText(feedHeader, "title")
        ?.takeIf { it.isNotBlank() }
    val channelTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: feedTitle
        ?: fallbackChannelTitle
        ?: "YouTube Channel"

    val videos = ArrayList<ChannelVideoItem>()
    val entryRegex = Regex("""<entry>([\s\S]*?)</entry>""", RegexOption.IGNORE_CASE)
    entryRegex.findAll(xml).forEach { match ->
      val entry = match.groupValues[1]
      val videoId =
        extractXmlTagText(entry, "yt:videoId")
          ?: Regex("""watch\?v=([A-Za-z0-9_-]{6,20})""").find(entry)?.groupValues?.getOrNull(1)
          ?: return@forEach
      val title = extractXmlTagText(entry, "title")?.takeIf { it.isNotBlank() } ?: "Video $videoId"
      val thumb =
        Regex("""<media:thumbnail[^>]*url="([^"]+)"""", RegexOption.IGNORE_CASE)
          .find(entry)
          ?.groupValues
          ?.getOrNull(1)
          ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
      val published =
        extractXmlTagText(entry, "published")?.substringBefore('T')?.takeIf { it.isNotBlank() }
      videos.add(
        ChannelVideoItem(
          id = "yt_$videoId",
          title = title,
          streamOrPageUrl = "https://www.youtube.com/watch?v=$videoId",
          thumbnailUrl = thumb,
          durationMs = 0L,
          durationText = null,
          channelName = channelTitle,
          metaText = published,
        )
      )
    }
    if (videos.isEmpty()) return null
    return ChannelFeed(
      channelId = extractXmlTagText(feedHeader, "yt:channelId") ?: channelUrl.hashCode().toString(),
      channelUrl = channelUrl,
      channelTitle = channelTitle,
      sourceHost = "www.youtube.com",
      sourceBadge = "YouTube Channel",
      videos = videos,
    )
  }

  private fun walkJsonForVideos(
    node: Any?,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    if (out.size >= 80) return
    when (node) {
      is JSONObject -> {
        val keys = node.keys()
        while (keys.hasNext()) {
          val key = keys.next()
          val child = node.opt(key)
          when (key) {
            "videoRenderer",
            "gridVideoRenderer",
            "playlistVideoRenderer",
            "compactVideoRenderer",
            "playlistPanelVideoRenderer" -> {
              if (child is JSONObject) {
                parseStandardVideoRenderer(child, channelTitle, isShort = false)?.let { item ->
                  out.putIfAbsent(item.id, item)
                }
              }
            }
            "reelItemRenderer" -> {
              if (child is JSONObject) {
                parseStandardVideoRenderer(child, channelTitle, isShort = true)?.let { item ->
                  out.putIfAbsent(item.id, item)
                }
              }
            }
            "shortsLockupViewModel" -> {
              if (child is JSONObject) {
                parseShortsLockupViewModel(child, channelTitle)?.let { item ->
                  out.putIfAbsent(item.id, item)
                }
              }
            }
            else -> walkJsonForVideos(child, channelTitle, out)
          }
        }
      }
      is JSONArray -> {
        for (i in 0 until node.length()) {
          walkJsonForVideos(node.opt(i), channelTitle, out)
        }
      }
    }
  }

  private fun parseStandardVideoRenderer(
    obj: JSONObject,
    channelTitle: String,
    isShort: Boolean,
  ): ChannelVideoItem? {
    val videoId = obj.optString("videoId").trim().takeIf { it.isNotBlank() } ?: return null
    val title =
      extractRunsOrSimpleText(obj.optJSONObject("title"))
        ?: extractRunsOrSimpleText(obj.optJSONObject("headline"))
        ?: return null
    val durationText =
      extractRunsOrSimpleText(obj.optJSONObject("lengthText"))
        ?: obj.optString("lengthSeconds").toLongOrNull()?.let { formatSecondsLabel(it) }
    val durationMs =
      obj.optString("lengthSeconds").toLongOrNull()?.let { it * 1_000L }
        ?: ChannelStreamResolver.parseColonDurationToMs(durationText)
    val thumb =
      extractBestThumbnail(obj.optJSONObject("thumbnail"))
        ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
    val viewText =
      extractRunsOrSimpleText(obj.optJSONObject("shortViewCountText"))
        ?: extractRunsOrSimpleText(obj.optJSONObject("viewCountText"))
    val publishedText = extractRunsOrSimpleText(obj.optJSONObject("publishedTimeText"))
    val metaText = listOfNotNull(viewText, publishedText).joinToString(" • ").ifBlank { null }
    val watchUrl =
      if (isShort) "https://www.youtube.com/shorts/$videoId"
      else "https://www.youtube.com/watch?v=$videoId"

    return ChannelVideoItem(
      id = "yt_$videoId",
      title = title,
      streamOrPageUrl = watchUrl,
      thumbnailUrl = thumb,
      durationMs = durationMs,
      durationText = durationText,
      channelName = channelTitle,
      metaText = metaText,
    )
  }

  private fun parseShortsLockupViewModel(
    obj: JSONObject,
    channelTitle: String,
  ): ChannelVideoItem? {
    val entityId = obj.optString("entityId").trim()
    val videoIdFromEntity =
      Regex("""shorts-shelf-item-([A-Za-z0-9_-]{6,20})""").find(entityId)?.groupValues?.getOrNull(1)
    val videoIdFromTap =
      obj.optJSONObject("onTap")
        ?.optJSONObject("innertubeCommand")
        ?.optJSONObject("reelWatchEndpoint")
        ?.optString("videoId")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val videoId = videoIdFromTap ?: videoIdFromEntity ?: return null
    val title =
      obj.optJSONObject("overlayMetadata")
        ?.optJSONObject("primaryText")
        ?.optString("content")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: obj.optString("accessibilityText").trim().takeIf { it.isNotBlank() }
        ?: "Short $videoId"
    val views =
      obj.optJSONObject("overlayMetadata")
        ?.optJSONObject("secondaryText")
        ?.optString("content")
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val thumb =
      obj.optJSONObject("thumbnail")
        ?.optJSONArray("sources")
        ?.let { arr -> if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null }
        ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
    return ChannelVideoItem(
      id = "yt_$videoId",
      title = title,
      streamOrPageUrl = "https://www.youtube.com/shorts/$videoId",
      thumbnailUrl = thumb,
      durationMs = 0L,
      durationText = "SHORTS",
      channelName = channelTitle,
      metaText = views,
    )
  }

  private fun findFirstContinuationToken(node: Any?): String? {
    when (node) {
      is JSONObject -> {
        node.optJSONObject("continuationCommand")?.optString("token")?.trim()?.takeIf { it.isNotBlank() }?.let {
          return it
        }
        val keys = node.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          findFirstContinuationToken(node.opt(k))?.let { return it }
        }
      }
      is JSONArray -> {
        for (i in 0 until node.length()) {
          findFirstContinuationToken(node.opt(i))?.let { return it }
        }
      }
    }
    return null
  }

  private fun fetchBrowseContinuation(
    token: String,
    apiKey: String,
    visitorData: String?,
  ): JSONObject? {
    val payload =
      JSONObject().apply {
        put(
          "context",
          JSONObject().put(
            "client",
            JSONObject().apply {
              put("clientName", "WEB")
              put("clientVersion", "2.20250115.01.00")
              put("hl", "en")
              put("gl", "US")
              if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
            },
          ),
        )
        put("continuation", token)
      }
    val req =
      Request.Builder()
        .url("https://www.youtube.com/youtubei/v1/browse?key=$apiKey")
        .post(payload.toString().toRequestBody(jsonMediaType))
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Origin", "https://www.youtube.com")
        .header("Referer", "https://www.youtube.com/")
        .build()
    return runCatching {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@runCatching null
        val text = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return@runCatching null
        JSONObject(text)
      }
    }.getOrNull()
  }

  private fun resolveViaPublicYouTubeMirrors(
    channelId: String?,
    playlistId: String?,
    channelUrl: String,
    customTitle: String?,
  ): ChannelFeed? {
    if (channelId.isNullOrBlank() && playlistId.isNullOrBlank()) return null

    // Try Invidious channel/playlist JSON endpoints
    for (host in invidiousHosts) {
      val endpoint =
        when {
          !playlistId.isNullOrBlank() -> "$host/api/v1/playlists/$playlistId"
          !channelId.isNullOrBlank() -> "$host/api/v1/channels/$channelId/videos"
          else -> null
        } ?: continue
      val text = fetchText(endpoint) ?: continue
      val root = runCatching { JSONObject(text) }.getOrNull() ?: continue
      val arr = root.optJSONArray("videos") ?: continue
      val videos = ArrayList<ChannelVideoItem>(arr.length())
      val title =
        customTitle
          ?: root.optString("title").trim().takeIf { it.isNotBlank() }
          ?: root.optString("author").trim().takeIf { it.isNotBlank() }
          ?: "YouTube Channel"
      for (i in 0 until minOf(arr.length(), 60)) {
        val v = arr.optJSONObject(i) ?: continue
        val vid = v.optString("videoId").trim().takeIf { it.isNotBlank() } ?: continue
        val vTitle = v.optString("title").trim().takeIf { it.isNotBlank() } ?: continue
        val secs = v.optLong("lengthSeconds", 0L)
        val thumb =
          v.optJSONArray("videoThumbnails")?.optJSONObject(0)?.optString("url")
            ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
        videos.add(
          ChannelVideoItem(
            id = "yt_$vid",
            title = vTitle,
            streamOrPageUrl = "https://www.youtube.com/watch?v=$vid",
            thumbnailUrl = thumb,
            durationMs = secs.coerceAtLeast(0L) * 1_000L,
            durationText = if (secs > 0L) formatSecondsLabel(secs) else null,
            channelName = title,
            metaText = v.optString("publishedText").trim().takeIf { it.isNotBlank() },
          )
        )
      }
      if (videos.isNotEmpty()) {
        return ChannelFeed(
          channelId = channelId ?: playlistId ?: channelUrl.hashCode().toString(),
          channelUrl = channelUrl,
          channelTitle = title,
          sourceHost = "www.youtube.com",
          sourceBadge = if (playlistId != null) "YouTube Playlist" else "YouTube Channel",
          videos = videos,
        )
      }
    }

    // Try Piped API fallback
    for (host in pipedApiHosts) {
      val endpoint =
        when {
          !playlistId.isNullOrBlank() -> "$host/playlists/$playlistId"
          !channelId.isNullOrBlank() -> "$host/channel/$channelId"
          else -> null
        } ?: continue
      val text = fetchText(endpoint) ?: continue
      val root = runCatching { JSONObject(text) }.getOrNull() ?: continue
      val arr = root.optJSONArray("relatedStreams") ?: continue
      val title =
        customTitle
          ?: root.optString("name").trim().takeIf { it.isNotBlank() }
          ?: "YouTube Channel"
      val videos = ArrayList<ChannelVideoItem>(arr.length())
      for (i in 0 until minOf(arr.length(), 60)) {
        val v = arr.optJSONObject(i) ?: continue
        val rawUrl = v.optString("url").trim()
        val vid =
          Regex("""[?&]v=([A-Za-z0-9_-]{6,20})""").find(rawUrl)?.groupValues?.getOrNull(1)
            ?: continue
        val vTitle = v.optString("title").trim().takeIf { it.isNotBlank() } ?: continue
        val secs = v.optLong("duration", 0L)
        videos.add(
          ChannelVideoItem(
            id = "yt_$vid",
            title = vTitle,
            streamOrPageUrl = "https://www.youtube.com/watch?v=$vid",
            thumbnailUrl = v.optString("thumbnail").takeIf { it.startsWith("http") }
              ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
            durationMs = secs.coerceAtLeast(0L) * 1_000L,
            durationText = if (secs > 0L) formatSecondsLabel(secs) else null,
            channelName = title,
            metaText = v.optString("uploadedDate").trim().takeIf { it.isNotBlank() },
          )
        )
      }
      if (videos.isNotEmpty()) {
        return ChannelFeed(
          channelId = channelId ?: playlistId ?: channelUrl.hashCode().toString(),
          channelUrl = channelUrl,
          channelTitle = title,
          sourceHost = "www.youtube.com",
          sourceBadge = if (playlistId != null) "YouTube Playlist" else "YouTube Channel",
          videos = videos,
        )
      }
    }

    return null
  }

  private fun extractChannelIdFromHtml(html: String): String? =
    Regex(""""externalId"\s*:\s*"(UC[A-Za-z0-9_-]{16,})"""").find(html)?.groupValues?.getOrNull(1)
      ?: Regex(""""browseId"\s*:\s*"(UC[A-Za-z0-9_-]{16,})"""").find(html)?.groupValues?.getOrNull(1)
      ?: Regex("""/channel/(UC[A-Za-z0-9_-]{16,})""").find(html)?.groupValues?.getOrNull(1)

  private fun extractRunsOrSimpleText(obj: JSONObject?): String? {
    if (obj == null) return null
    val simple = obj.optString("simpleText").trim()
    if (simple.isNotEmpty()) return simple
    val runs = obj.optJSONArray("runs") ?: return null
    return buildString {
      for (i in 0 until runs.length()) {
        append(runs.optJSONObject(i)?.optString("text").orEmpty())
      }
    }.trim().takeIf { it.isNotEmpty() }
  }

  private fun extractBestThumbnail(obj: JSONObject?): String? {
    val arr = obj?.optJSONArray("thumbnails") ?: return null
    if (arr.length() == 0) return null
    val raw = arr.optJSONObject(arr.length() - 1)?.optString("url")?.trim().orEmpty()
    return when {
      raw.startsWith("https://") || raw.startsWith("http://") -> raw
      raw.startsWith("//") -> "https:$raw"
      else -> null
    }
  }

  private fun extractXmlTagText(xml: String, tagName: String): String? {
    val escaped = Regex.escape(tagName)
    val raw =
      Regex("""<$escaped[^>]*>([\s\S]*?)</$escaped>""", RegexOption.IGNORE_CASE)
        .find(xml)
        ?.groupValues
        ?.getOrNull(1)
        ?.trim()
        ?: return null
    val noCdata = raw.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
    return ChannelStreamResolver.unescapeHtmlEntities(noCdata)
  }

  private fun formatSecondsLabel(totalSeconds: Long): String {
    if (totalSeconds <= 0L) return "0:00"
    val h = totalSeconds / 3600L
    val m = (totalSeconds % 3600L) / 60L
    val s = totalSeconds % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
  }

  private fun parseQuery(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    val map = LinkedHashMap<String, String>()
    rawQuery.split('&').forEach { pair ->
      val idx = pair.indexOf('=')
      if (idx > 0) {
        map[pair.substring(0, idx).lowercase()] = pair.substring(idx + 1)
      }
    }
    return map
  }

  private fun fetchHtml(url: String): String? {
    val req =
      Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+999")
        .build()
    return runCatching {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        resp.body?.string()?.takeIf { it.isNotBlank() }
      }
    }.getOrNull()
  }

  private fun fetchText(url: String): String? {
    val req =
      Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .build()
    return runCatching {
      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        resp.body?.string()?.takeIf { it.isNotBlank() }
      }
    }.getOrNull()
  }
}
