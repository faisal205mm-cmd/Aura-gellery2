package com.example.player

import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Resolves channel, creator, playlist, RSS feed, and video-gallery links from YouTube or any
 * public website into a playable list of [ChannelVideoItem]s for the Home tab.
 */
object ChannelStreamResolver {

  private const val MAX_HTML_BYTES = 768_000L

  private val directMediaExtensions =
    setOf(".mp4", ".m4v", ".mkv", ".webm", ".mov", ".avi", ".flv", ".wmv", ".ts", ".m3u8", ".mpd", ".3gp")

  private val boilerplatePathTokens =
    setOf(
      "login",
      "signin",
      "signup",
      "register",
      "account",
      "privacy",
      "terms",
      "about",
      "contact",
      "search",
      "subscribe",
      "pricing",
      "premium",
      "checkout",
      "help",
      "support",
      "faq",
      "cookie",
      "settings",
      "avatar",
      "logo",
      "icon",
      "banner",
      "comment",
      "comments",
      "reply",
      "share",
      "like",
      "follow",
      "follower",
      "followers",
      "following",
      "notification",
      "notifications",
      "dashboard",
      "sitemap",
      "dmca",
      "report",
      "feedback",
      "advert",
      "ads",
    )

  private val client: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(5_500L, TimeUnit.MILLISECONDS)
      .readTimeout(8_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  @Volatile
  internal var channelResolverOverrideForTest: (suspend (String) -> ChannelResolutionOutcome)? = null

  suspend fun resolveChannelOrPlaylist(
    rawUrl: String,
    customTitle: String? = null,
  ): ChannelResolutionOutcome =
    withContext(Dispatchers.IO) {
      channelResolverOverrideForTest?.let { return@withContext it(rawUrl) }

      val validated = NetworkStreamUrlValidator.validate(rawUrl)
      if (validated !is StreamUrlValidationResult.Valid) {
        return@withContext ChannelResolutionOutcome.NotAChannel
      }
      val normalized = validated.normalizedUrl

      // Single YouTube / Facebook / Vimeo / Dailymotion / PeerTube videos and direct media files play directly.
      if (YouTubeUrlParser.parse(normalized) != null) {
        return@withContext ChannelResolutionOutcome.NotAChannel
      }
      if (FacebookStreamResolver.parseVideoRef(normalized) != null) {
        return@withContext ChannelResolutionOutcome.NotAChannel
      }
      if (isKnownPlatformSingleVideoUrl(validated.host, normalized)) {
        return@withContext ChannelResolutionOutcome.NotAChannel
      }
      val pathLower = runCatching { URI(normalized).rawPath.orEmpty().lowercase() }.getOrDefault("")
      if (directMediaExtensions.any { pathLower.endsWith(it) }) {
        return@withContext ChannelResolutionOutcome.NotAChannel
      }

      if (YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl(normalized)) {
        return@withContext YouTubeChannelExtractor.resolve(normalized, customTitle)
      }

      return@withContext resolveGenericWebsiteChannel(
        normalizedUrl = normalized,
        host = validated.host,
        customTitle = customTitle,
      )
    }

  internal fun isKnownPlatformSingleVideoUrl(host: String, normalizedUrl: String): Boolean {
    val hostLower = host.lowercase()
    val path = runCatching { URI(normalizedUrl).rawPath.orEmpty() }.getOrDefault("")
    if (hostLower == "dai.ly" || hostLower.endsWith(".dai.ly")) {
      return Regex("""^/[A-Za-z0-9]+/?$""").matches(path)
    }
    if (hostLower.contains("dailymotion.com")) {
      return Regex("""^/(?:embed/)?video/[A-Za-z0-9]+""", RegexOption.IGNORE_CASE).containsMatchIn(path)
    }
    if (hostLower == "vimeo.com" || hostLower == "www.vimeo.com" || hostLower == "player.vimeo.com") {
      return Regex("""^/(?:video/)?\d{5,12}/?$""").matches(path) ||
        Regex("""^/channels/[^/]+/\d{5,12}/?$""", RegexOption.IGNORE_CASE).matches(path)
    }
    if (Regex("""^/(?:w|videos/watch)/[A-Za-z0-9_-]+""", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
      return true
    }
    return false
  }

  private fun resolveGenericWebsiteChannel(
    normalizedUrl: String,
    host: String,
    customTitle: String?,
  ): ChannelResolutionOutcome {
    val lowerUrl = normalizedUrl.lowercase()

    // Try Dailymotion public channel/playlist API first
    if (host.contains("dailymotion.com", ignoreCase = true)) {
      resolveDailymotionChannel(normalizedUrl, customTitle)?.let {
        return ChannelResolutionOutcome.ChannelFound(it)
      }
    }

    // Try Vimeo channel / user public RSS feed first
    if (host.contains("vimeo.com", ignoreCase = true)) {
      resolveVimeoChannel(normalizedUrl, customTitle)?.let {
        return ChannelResolutionOutcome.ChannelFound(it)
      }
    }

    // Try PeerTube channel/account API if URL looks like PeerTube (/c/, /a/, /video-channels/, /accounts/)
    if (
      Regex("""/(?:c|a|video-channels|accounts)/([^/?#]+)""", RegexOption.IGNORE_CASE)
        .containsMatchIn(lowerUrl)
    ) {
      resolvePeerTubeChannel(normalizedUrl, host, customTitle)?.let {
        return ChannelResolutionOutcome.ChannelFound(it)
      }
    }

    // Fetch webpage / feed HTML
    val req =
      Request.Builder()
        .url(normalizedUrl)
        .get()
        .header("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
        .header("Accept", "text/html,application/xhtml+xml,application/xml,application/rss+xml,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")
        .build()

    val (finalUrl, contentType, bodyText) =
      runCatching {
        client.newCall(req).execute().use { resp ->
          if (resp.code == 401 || resp.code == 403) {
            return ChannelResolutionOutcome.Failed(
              "Website denied public access to this channel (HTTP ${resp.code}). Login-required or protected content cannot be bypassed."
            )
          }
          if (!resp.isSuccessful) return@use null
          val ct = resp.header("Content-Type")?.lowercase().orEmpty()
          if (ct.startsWith("video/") || ct.contains("mpegurl") || ct.contains("dash+xml")) {
            return ChannelResolutionOutcome.NotAChannel
          }
          val resolved = resp.request.url.toString()
          val text =
            resp.body?.source()?.let { src ->
              src.request(MAX_HTML_BYTES)
              val buf = src.buffer.clone()
              val count = minOf(buf.size, MAX_HTML_BYTES)
              if (count > 0L) buf.readUtf8(count) else ""
            }.orEmpty()
          Triple(resolved, ct, text)
        }
      }.getOrNull() ?: return ChannelResolutionOutcome.NotAChannel

    if (bodyText.isBlank()) return ChannelResolutionOutcome.NotAChannel

    val trimmed = bodyText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    if (trimmed.startsWith("#EXTM3U") || trimmed.startsWith("<MPD", ignoreCase = true)) {
      return ChannelResolutionOutcome.NotAChannel
    }

    // Check RSS / Atom video feeds
    if (
      contentType.contains("xml") ||
        contentType.contains("rss") ||
        contentType.contains("atom") ||
        trimmed.startsWith("<rss", ignoreCase = true) ||
        trimmed.startsWith("<feed", ignoreCase = true) ||
        trimmed.startsWith("<?xml", ignoreCase = true)
    ) {
      parseGenericRssOrAtomFeed(bodyText, finalUrl, host, customTitle)?.let {
        return ChannelResolutionOutcome.ChannelFound(it)
      }
    }

    // Check PeerTube HTML meta generator fallback
    if (bodyText.contains("PeerTube", ignoreCase = true)) {
      resolvePeerTubeChannel(finalUrl, host, customTitle)?.let {
        return ChannelResolutionOutcome.ChannelFound(it)
      }
    }

    // Facebook page /videos or /reels feed extraction
    if (FacebookStreamResolver.isFacebookUrl(finalUrl)) {
      resolveFacebookChannelFromHtml(bodyText, finalUrl, host, customTitle)?.let {
        return it
      }
    }

    val htmlOutcome =
      extractGenericChannelFromHtml(
        html = bodyText,
        pageUrl = finalUrl,
        host = host,
        customTitle = customTitle,
      )
    if (htmlOutcome is ChannelResolutionOutcome.ChannelFound) {
      return htmlOutcome
    }

    // Fallback: auto-discover <link rel="alternate" type="application/rss+xml|atom+xml" href="...">
    val alternateFeedUrl = extractAlternateFeedUrl(bodyText, finalUrl)
    if (alternateFeedUrl != null) {
      val feedXml = fetchText(alternateFeedUrl)
      if (!feedXml.isNullOrBlank()) {
        parseGenericRssOrAtomFeed(feedXml, alternateFeedUrl, host, customTitle)?.let {
          return ChannelResolutionOutcome.ChannelFound(it)
        }
      }
    }

    return htmlOutcome
  }

  private fun resolveFacebookChannelFromHtml(
    html: String,
    pageUrl: String,
    host: String,
    customTitle: String?,
  ): ChannelResolutionOutcome? {
    val collected = LinkedHashMap<String, ChannelVideoItem>()
    val pageTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)
          ?.replace(Regex("""\s*\|\s*Facebook\s*$""", RegexOption.IGNORE_CASE), "")
          ?.trim()?.takeIf { it.isNotBlank() && !it.equals("Facebook", ignoreCase = true) }
        ?: "Facebook Videos"

    // Extract escaped JSON or HTML video permalinks (/videos/12345, /reel/12345, /watch/?v=12345)
    val fbLinkRegex =
      Regex(
        """https?(?::\\?/|://)(?:www\.|m\.|web\.)?facebook\.com(?:\\/|/)(?:reel(?:\\/|/)(\d{5,22})|watch(?:\\/|/)\?v=(\d{5,22})|[^"'\s<>\\]+?(?:\\/|/)videos(?:\\/|/)(?:[^"'\s<>\\]+?(?:\\/|/))?(\d{5,22}))""",
        RegexOption.IGNORE_CASE,
      )
    fbLinkRegex.findAll(html).forEachIndexed { idx, match ->
      if (collected.size >= 60) return@forEachIndexed
      val rawUrl = match.value.replace("\\/", "/").replace("\\u0026", "&")
      val videoId =
        match.groupValues[1].ifBlank { match.groupValues[2] }.ifBlank { match.groupValues[3] }
      val canonical =
        if (match.groupValues[1].isNotBlank()) "https://www.facebook.com/reel/$videoId"
        else rawUrl
      collected.putIfAbsent(
        "fb_$videoId",
        ChannelVideoItem(
          id = "fb_$videoId",
          title = "$pageTitle • Video ${collected.size + 1}",
          streamOrPageUrl = canonical,
          channelName = pageTitle,
        ),
      )
    }

    if (collected.isNotEmpty()) {
      return ChannelResolutionOutcome.ChannelFound(
        ChannelFeed(
          channelId = "fb_${pageUrl.hashCode()}",
          channelUrl = pageUrl,
          channelTitle = pageTitle,
          sourceHost = host,
          sourceBadge = "Facebook Page",
          videos = collected.values.toList(),
        )
      )
    }
    return null
  }

  private fun resolveVimeoChannel(
    pageUrl: String,
    customTitle: String?,
  ): ChannelFeed? {
    val parsed = pageUrl.toHttpUrlOrNull() ?: return null
    val segs = parsed.pathSegments.filter { it.isNotBlank() }
    if (segs.isEmpty()) return null
    val first = segs.first().lowercase()
    if (Regex("""^\d+$""").matches(first) || first in setOf("video", "watch", "manage", "settings", "categories")) {
      return null
    }
    val rssUrl =
      if (first == "channels" && segs.size >= 2) {
        "https://vimeo.com/channels/${segs[1]}/videos/rss"
      } else if (segs.size == 1 || segs.getOrNull(1).equals("videos", ignoreCase = true)) {
        "https://vimeo.com/${segs[0]}/videos/rss"
      } else {
        return null
      }
    val xml = fetchText(rssUrl) ?: return null
    return parseGenericRssOrAtomFeed(xml, pageUrl, parsed.host, customTitle)
      ?.copy(sourceBadge = "Vimeo Channel")
  }

  private fun extractAlternateFeedUrl(html: String, pageUrl: String): String? {
    val linkRegex = Regex("""<link\b([^>]*\brel\s*=\s*["'][^"']*alternate[^"']*["'][^>]*)>""", RegexOption.IGNORE_CASE)
    linkRegex.findAll(html).forEach { match ->
      val attrs = match.groupValues[1]
      val type =
        Regex("""\btype\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
      if (type.contains("rss") || type.contains("atom") || type.contains("xml")) {
        val href =
          Regex("""\bhref\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
            .find(attrs)?.groupValues?.getOrNull(1)
        val resolved = resolveRelativeUrl(pageUrl, href?.let(::unescapeHtmlEntities))
        if (resolved != null && resolved.startsWith("http", ignoreCase = true)) {
          return resolved
        }
      }
    }
    return null
  }

  private fun resolvePeerTubeChannel(
    pageUrl: String,
    host: String,
    customTitle: String?,
  ): ChannelFeed? {
    val parsed = pageUrl.toHttpUrlOrNull() ?: return null
    val path = parsed.encodedPath
    val match =
      Regex("""^/(?:(c|video-channels)|(a|accounts))/([^/?#]+)""", RegexOption.IGNORE_CASE)
        .find(path) ?: return null
    val isChannel = match.groupValues[1].isNotEmpty()
    val handle = match.groupValues[3]
    val base = "${parsed.scheme}://${parsed.host}${if (parsed.port != 80 && parsed.port != 443) ":${parsed.port}" else ""}"
    val apiEndpoint =
      if (isChannel) "$base/api/v1/video-channels/$handle/videos?count=40&sort=-publishedAt"
      else "$base/api/v1/accounts/$handle/videos?count=40&sort=-publishedAt"

    val jsonText = fetchText(apiEndpoint) ?: return null
    val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
    val data = root.optJSONArray("data") ?: return null
    if (data.length() == 0) return null

    var resolvedChannelTitle = customTitle?.trim()?.takeIf { it.isNotBlank() }
    val videos = ArrayList<ChannelVideoItem>(data.length())
    for (i in 0 until minOf(data.length(), 60)) {
      val item = arrObj(data, i) ?: continue
      val uuid = item.optString("shortUUID").ifBlank { item.optString("uuid") }
      val title = item.optString("name").trim().takeIf { it.isNotBlank() } ?: continue
      if (resolvedChannelTitle == null) {
        resolvedChannelTitle =
          item.optJSONObject("channel")?.optString("displayName")?.trim()?.takeIf { it.isNotBlank() }
            ?: item.optJSONObject("account")?.optString("displayName")?.trim()?.takeIf { it.isNotBlank() }
      }
      val videoPageUrl =
        item.optString("url").takeIf { it.startsWith("http") }
          ?: if (uuid.isNotBlank()) "$base/w/$uuid" else continue
      val thumbPath = item.optString("thumbnailPath").takeIf { it.isNotBlank() }
      val thumbUrl = thumbPath?.let { if (it.startsWith("http")) it else "$base$it" }
      val secs = item.optLong("duration", 0L)
      videos.add(
        ChannelVideoItem(
          id = "pt_${uuid.ifBlank { i.toString() }}",
          title = title,
          streamOrPageUrl = videoPageUrl,
          thumbnailUrl = thumbUrl,
          durationMs = secs.coerceAtLeast(0L) * 1_000L,
          durationText = if (secs > 0L) formatSecondsLabel(secs) else null,
          channelName = resolvedChannelTitle ?: handle,
          metaText = item.optString("publishedAt").substringBefore('T').takeIf { it.isNotBlank() },
        )
      )
    }
    if (videos.isEmpty()) return null
    val titleFinal = resolvedChannelTitle ?: handle
    return ChannelFeed(
      channelId = "pt_${host}_$handle",
      channelUrl = pageUrl,
      channelTitle = titleFinal,
      sourceHost = host,
      sourceBadge = "PeerTube Channel",
      videos = videos.map { it.copy(channelName = titleFinal) },
    )
  }

  private fun resolveDailymotionChannel(
    pageUrl: String,
    customTitle: String?,
  ): ChannelFeed? {
    val parsed = pageUrl.toHttpUrlOrNull() ?: return null
    val segs = parsed.pathSegments.filter { it.isNotBlank() }
    if (segs.isEmpty()) return null
    val first = segs.first().lowercase()
    if (first == "video") return null
    val apiEndpoint =
      if (first == "playlist" && segs.size >= 2) {
        "https://api.dailymotion.com/playlist/${segs[1]}/videos?fields=id,title,duration,thumbnail_360_url,url,owner.screenname&limit=40"
      } else {
        "https://api.dailymotion.com/user/${segs[0]}/videos?fields=id,title,duration,thumbnail_360_url,url,owner.screenname&limit=40"
      }
    val text = fetchText(apiEndpoint) ?: return null
    val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
    val list = root.optJSONArray("list") ?: return null
    if (list.length() == 0) return null

    var channelTitle = customTitle?.trim()?.takeIf { it.isNotBlank() }
    val videos = ArrayList<ChannelVideoItem>(list.length())
    for (i in 0 until minOf(list.length(), 60)) {
      val v = list.optJSONObject(i) ?: continue
      val id = v.optString("id").trim().takeIf { it.isNotBlank() } ?: continue
      val title = v.optString("title").trim().takeIf { it.isNotBlank() } ?: continue
      if (channelTitle == null) {
        channelTitle = v.optString("owner.screenname").trim().takeIf { it.isNotBlank() }
      }
      val secs = v.optLong("duration", 0L)
      videos.add(
        ChannelVideoItem(
          id = "dm_$id",
          title = title,
          streamOrPageUrl = v.optString("url").takeIf { it.startsWith("http") }
            ?: "https://www.dailymotion.com/video/$id",
          thumbnailUrl = v.optString("thumbnail_360_url").takeIf { it.startsWith("http") },
          durationMs = secs.coerceAtLeast(0L) * 1_000L,
          durationText = if (secs > 0L) formatSecondsLabel(secs) else null,
          channelName = channelTitle ?: segs[0],
        )
      )
    }
    if (videos.isEmpty()) return null
    val finalTitle = channelTitle ?: segs[0]
    return ChannelFeed(
      channelId = "dm_${segs[0]}",
      channelUrl = pageUrl,
      channelTitle = finalTitle,
      sourceHost = parsed.host,
      sourceBadge = "Dailymotion Channel",
      videos = videos.map { it.copy(channelName = finalTitle) },
    )
  }

  internal fun parseGenericRssOrAtomFeed(
    xml: String,
    feedUrl: String,
    host: String,
    customTitle: String? = null,
  ): ChannelFeed? {
    val itemRegex = Regex("""<(?:item|entry)\b[^>]*>([\s\S]*?)</(?:item|entry)>""", RegexOption.IGNORE_CASE)
    val matches = itemRegex.findAll(xml).toList()
    if (matches.isEmpty()) return null

    val header = xml.substring(0, matches.first().range.first)
    val channelTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: extractXmlTag(header, "title")?.takeIf { it.isNotBlank() }
        ?: host

    val videos = ArrayList<ChannelVideoItem>()
    matches.take(60).forEachIndexed { idx, match ->
      val block = match.groupValues[1]
      val title = extractXmlTag(block, "title")?.takeIf { it.isNotBlank() } ?: "Video ${idx + 1}"
      val enclosureUrl =
        Regex("""<enclosure[^>]*\burl\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(block)?.groupValues?.getOrNull(1)
      val mediaContentUrl =
        Regex("""<media:content[^>]*\burl\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(block)?.groupValues?.getOrNull(1)
      val atomLink =
        Regex("""<link[^>]*\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(block)?.groupValues?.getOrNull(1)
          ?: extractXmlTag(block, "link")
      val candidateUrl =
        listOfNotNull(enclosureUrl, mediaContentUrl, atomLink)
          .mapNotNull { resolveRelativeUrl(feedUrl, unescapeHtmlEntities(it)) }
          .firstOrNull { it.startsWith("http") }
          ?: return@forEachIndexed

      val thumb =
        Regex("""<media:thumbnail[^>]*\burl\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(block)?.groupValues?.getOrNull(1)
          ?.let { resolveRelativeUrl(feedUrl, unescapeHtmlEntities(it)) }

      videos.add(
        ChannelVideoItem(
          id = "rss_${candidateUrl.hashCode()}",
          title = title,
          streamOrPageUrl = candidateUrl,
          thumbnailUrl = thumb,
          channelName = channelTitle,
          metaText = extractXmlTag(block, "pubDate")?.take(16),
        )
      )
    }

    if (videos.isEmpty()) return null
    return ChannelFeed(
      channelId = "rss_${feedUrl.hashCode()}",
      channelUrl = feedUrl,
      channelTitle = channelTitle,
      sourceHost = host,
      sourceBadge = "Channel Feed",
      videos = videos,
    )
  }

  internal fun extractGenericChannelFromHtml(
    html: String,
    pageUrl: String,
    host: String,
    customTitle: String? = null,
  ): ChannelResolutionOutcome {
    val pageTitle =
      customTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()?.takeIf { it.isNotBlank() }
        ?: Regex("""<h1[^>]*>([\s\S]{1,140}?)</h1>""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)?.replace(Regex("<[^>]+>"), "")?.let(::unescapeHtmlEntities)?.trim()?.takeIf { it.isNotBlank() }
        ?: Regex("""<title[^>]*>([\s\S]{1,140}?)</title>""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()?.takeIf { it.isNotBlank() }
        ?: host

    val lowerUrl = pageUrl.lowercase()
    val explicitlyChannelUrl =
      Regex(
        """/(?:@[^/?#]+|channel|channels|user|users|creator|creators|playlist|playlists|videos|series|shows|feed|category|profile|studio|uploader|artist|author|collection|albums|showcase|hub)/?""",
        RegexOption.IGNORE_CASE,
      ).containsMatchIn(lowerUrl)
    val hasSingleOgVideo =
      Regex("""<meta[^>]*property=["']og:video(?::url|:secure_url)?["']""", RegexOption.IGNORE_CASE)
        .containsMatchIn(html)

    val collected = LinkedHashMap<String, ChannelVideoItem>()

    // 1. JSON-LD ItemList / VideoObject collection
    collectFromJsonLd(html, pageUrl, pageTitle, collected)

    // 2. Embedded SPA / Next.js / Nuxt / JSON script state
    collectFromEmbeddedJsonScripts(html, pageUrl, pageTitle, collected)

    // 3. Multiple embedded <video> / <source> elements on the page
    val embeddedVideos = collectEmbeddedHtml5Videos(html, pageUrl, pageTitle)
    if (embeddedVideos.size >= 2 || (explicitlyChannelUrl && embeddedVideos.size == 1)) {
      embeddedVideos.forEach { collected.putIfAbsent(it.streamOrPageUrl, it) }
    }

    // 4. Data-attribute video cards (<div data-video-url="..." data-title="...">)
    collectDataAttributeVideoCards(html, pageUrl, pageTitle, collected)

    // 5. Structured video-card anchors (<a href="...">...<img>...</a> or /watch /video /v/ patterns)
    collectVideoCardAnchors(html, pageUrl, pageTitle, collected)

    // 6. Direct media links (<a href="...mp4|.m3u8|.mpd|...">)
    collectDirectMediaAnchorLinks(html, pageUrl, pageTitle, collected)

    val list = collected.values.take(60)

    // Guard single-video HTML5 pages: if a normal watch page has og:video and <= 2 cards, let single-video playback handle it.
    if (hasSingleOgVideo && !explicitlyChannelUrl && list.size <= 2) {
      return ChannelResolutionOutcome.NotAChannel
    }

    val minRequired = if (explicitlyChannelUrl) 1 else 2
    if (list.size < minRequired) {
      return ChannelResolutionOutcome.NotAChannel
    }

    return ChannelResolutionOutcome.ChannelFound(
      ChannelFeed(
        channelId = "web_${pageUrl.hashCode()}",
        channelUrl = pageUrl,
        channelTitle = pageTitle,
        sourceHost = host,
        sourceBadge = "$host Channel",
        videos = list,
      )
    )
  }

  private fun collectFromEmbeddedJsonScripts(
    html: String,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    val jsonScriptRegex =
      Regex("""<script\b([^>]*)>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    jsonScriptRegex.findAll(html).forEach { m ->
      if (out.size >= 60) return
      val attrs = m.groupValues[1].lowercase()
      val body = m.groupValues[2].trim()
      if (attrs.contains("ld+json")) return@forEach
      val looksLikeJsonTag =
        attrs.contains("application/json") || attrs.contains("__next_data__") || attrs.contains("__nuxt_data__")
      if (looksLikeJsonTag && (body.startsWith("{") || body.startsWith("["))) {
        val parsed: Any? =
          if (body.startsWith("{")) runCatching { JSONObject(body) }.getOrNull()
          else runCatching { JSONArray(body) }.getOrNull()
        walkGenericJsonForVideos(parsed, pageUrl, channelTitle, out, depth = 0)
      } else if (body.contains("__INITIAL_STATE__") || body.contains("__PRELOADED_STATE__") || body.contains("__APP_STATE__")) {
        listOf("__INITIAL_STATE__", "__PRELOADED_STATE__", "__APP_STATE__").forEach { marker ->
          if (body.contains(marker)) {
            val extracted = YouTubeStreamResolver.extractBalancedJsonAfter(body, marker)
            walkGenericJsonForVideos(extracted, pageUrl, channelTitle, out, depth = 0)
          }
        }
      }
    }
  }

  private fun walkGenericJsonForVideos(
    node: Any?,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
    depth: Int,
  ) {
    if (out.size >= 60 || node == null || depth > 12) return
    when (node) {
      is JSONArray -> {
        for (i in 0 until minOf(node.length(), 100)) {
          walkGenericJsonForVideos(node.opt(i), pageUrl, channelTitle, out, depth + 1)
        }
      }
      is JSONObject -> {
        val rawTitle =
          listOf("title", "name", "headline", "videoTitle", "video_title")
            .firstNotNullOfOrNull { k -> node.optString(k).trim().takeIf { it.length in 2..180 } }
        val directMedia =
          listOf("streamUrl", "hlsUrl", "dashUrl", "videoUrl", "video_url", "playbackUrl", "contentUrl", "mp4Url", "mediaUrl", "manifestUrl", "file")
            .firstNotNullOfOrNull { k -> node.optString(k).trim().takeIf { it.isNotBlank() && !it.startsWith("blob:") } }
        val watchPage =
          listOf("watchUrl", "watch_url", "permalink", "canonicalUrl", "url", "link", "href")
            .firstNotNullOfOrNull { k -> node.optString(k).trim().takeIf { it.isNotBlank() } }
            ?.takeIf { candidate ->
              val lower = candidate.lowercase()
              directMediaExtensions.any { lower.substringBefore('?').endsWith(it) } ||
                Regex("""/(?:watch|video|videos|v|shorts|clip|clips|episode|play|media|embed|w|movie|reel|vod)/""", RegexOption.IGNORE_CASE)
                  .containsMatchIn("$lower/")
            }
        val targetUrl =
          (directMedia ?: watchPage)
            ?.let { resolveRelativeUrl(pageUrl, unescapeHtmlEntities(it)) }
            ?.takeIf { it.startsWith("http", ignoreCase = true) && it != pageUrl }

        if (rawTitle != null && targetUrl != null) {
          val thumbRaw =
            listOf("thumbnailUrl", "thumbnail_url", "thumbnail", "posterUrl", "poster", "coverUrl", "cover", "thumb", "image")
              .firstNotNullOfOrNull { k -> node.optString(k).trim().takeIf { it.isNotBlank() } }
          val secs =
            node.optLong("duration", -1L).takeIf { it > 0L }
              ?: node.optLong("durationSeconds", -1L).takeIf { it > 0L }
              ?: node.optLong("lengthSeconds", -1L).takeIf { it > 0L }
              ?: 0L
          out.putIfAbsent(
            targetUrl,
            ChannelVideoItem(
              id = "json_${targetUrl.hashCode()}",
              title = unescapeHtmlEntities(rawTitle),
              streamOrPageUrl = targetUrl,
              thumbnailUrl = resolveRelativeUrl(pageUrl, thumbRaw),
              durationMs = secs * 1_000L,
              durationText = if (secs > 0L) formatSecondsLabel(secs) else null,
              channelName = channelTitle,
            ),
          )
        }

        val keys = node.keys()
        while (keys.hasNext()) {
          walkGenericJsonForVideos(node.opt(keys.next()), pageUrl, channelTitle, out, depth + 1)
        }
      }
    }
  }

  private fun collectDataAttributeVideoCards(
    html: String,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    val cardRegex =
      Regex(
        """<(?:div|article|li|section)\b([^>]*\bdata-(?:video-url|stream-url|hls|mp4)\s*=\s*["']([^"'\s>]+)["'][^>]*)>([\s\S]{0,600}?)</(?:div|article|li|section)>""",
        RegexOption.IGNORE_CASE,
      )
    cardRegex.findAll(html).forEach { m ->
      if (out.size >= 60) return
      val attrs = m.groupValues[1]
      val rawUrl = unescapeHtmlEntities(m.groupValues[2])
      val inner = m.groupValues[3]
      val resolved = resolveRelativeUrl(pageUrl, rawUrl) ?: return@forEach
      if (!resolved.startsWith("http", ignoreCase = true) || resolved == pageUrl) return@forEach
      val attrTitle =
        Regex("""\b(?:data-title|data-name|title|aria-label)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()
      val innerTitle =
        stripTags(inner).replace(Regex("""\s+"""), " ").trim().take(140)
      val title = attrTitle?.takeIf { it.length >= 2 } ?: innerTitle.takeIf { it.length >= 2 } ?: return@forEach
      val thumb =
        Regex("""\b(?:data-poster|data-thumb|data-thumbnail|poster)\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)
          ?: Regex("""<img\b[^>]*\b(?:data-src|src)\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
            .find(inner)?.groupValues?.getOrNull(1)
      out.putIfAbsent(
        resolved,
        ChannelVideoItem(
          id = "data_${resolved.hashCode()}",
          title = title,
          streamOrPageUrl = resolved,
          thumbnailUrl = resolveRelativeUrl(pageUrl, thumb?.let(::unescapeHtmlEntities)),
          channelName = channelTitle,
        ),
      )
    }
  }

  private fun collectFromJsonLd(
    html: String,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    val scriptRegex =
      Regex("""<script[^>]*type=["']application/ld\+json["'][^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
    scriptRegex.findAll(html).forEach { m ->
      val raw = m.groupValues[1].trim()
      val parsed: Any? =
        when {
          raw.startsWith("{") -> runCatching { JSONObject(raw) }.getOrNull()
          raw.startsWith("[") -> runCatching { JSONArray(raw) }.getOrNull()
          else -> null
        }
      walkJsonLdNode(parsed, pageUrl, channelTitle, out)
    }
  }

  private fun walkJsonLdNode(
    node: Any?,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    if (out.size >= 60 || node == null) return
    when (node) {
      is JSONArray -> for (i in 0 until node.length()) walkJsonLdNode(node.opt(i), pageUrl, channelTitle, out)
      is JSONObject -> {
        val type = node.optString("@type").lowercase()
        if (type == "videoobject") {
          val rawTarget =
            node.optString("contentUrl").ifBlank { node.optString("embedUrl") }.ifBlank { node.optString("url") }
          val resolved = resolveRelativeUrl(pageUrl, rawTarget)
          if (resolved != null && resolved != pageUrl) {
            val title = node.optString("name").trim().ifBlank { resolved.substringAfterLast('/') }
            val thumbRaw =
              when (val t = node.opt("thumbnailUrl")) {
                is String -> t
                is JSONArray -> t.optString(0)
                else -> ""
              }
            val durationMs = parseIsoDurationToMs(node.optString("duration"))
            out.putIfAbsent(
              resolved,
              ChannelVideoItem(
                id = "ld_${resolved.hashCode()}",
                title = unescapeHtmlEntities(title),
                streamOrPageUrl = resolved,
                thumbnailUrl = resolveRelativeUrl(pageUrl, thumbRaw),
                durationMs = durationMs,
                durationText = if (durationMs > 0L) formatSecondsLabel(durationMs / 1000L) else null,
                channelName = channelTitle,
              ),
            )
          }
        }
        val keys = node.keys()
        while (keys.hasNext()) {
          walkJsonLdNode(node.opt(keys.next()), pageUrl, channelTitle, out)
        }
      }
    }
  }

  private fun collectEmbeddedHtml5Videos(
    html: String,
    pageUrl: String,
    channelTitle: String,
  ): List<ChannelVideoItem> {
    val result = ArrayList<ChannelVideoItem>()
    val videoBlockRegex = Regex("""<video\b([^>]*)>([\s\S]*?)</video>""", RegexOption.IGNORE_CASE)
    videoBlockRegex.findAll(html).forEachIndexed { idx, match ->
      val attrs = match.groupValues[1]
      val inner = match.groupValues[2]
      val directSrc =
        Regex("""\bsrc\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)
          ?: Regex("""<source\b[^>]*\bsrc\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
            .find(inner)?.groupValues?.getOrNull(1)
          ?: return@forEachIndexed
      val resolved = resolveRelativeUrl(pageUrl, unescapeHtmlEntities(directSrc)) ?: return@forEachIndexed
      val poster =
        Regex("""\bposter\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)
          ?.let { resolveRelativeUrl(pageUrl, unescapeHtmlEntities(it)) }
      val titleAttr =
        Regex("""\b(?:title|aria-label)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()
      val filename = resolved.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').takeIf { it.isNotBlank() }
      result.add(
        ChannelVideoItem(
          id = "html5_${resolved.hashCode()}",
          title = titleAttr ?: filename ?: "Video ${idx + 1}",
          streamOrPageUrl = resolved,
          thumbnailUrl = poster,
          channelName = channelTitle,
        )
      )
    }
    return result
  }

  private fun collectDirectMediaAnchorLinks(
    html: String,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    val anchorRegex = Regex("""<a\b([^>]*)\bhref\s*=\s*["']([^"'\s>#]+)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    anchorRegex.findAll(html).forEach { match ->
      if (out.size >= 60) return
      val attrs = match.groupValues[1]
      val rawHref = unescapeHtmlEntities(match.groupValues[2])
      val resolved = resolveRelativeUrl(pageUrl, rawHref) ?: return@forEach
      val lowerPath = runCatching { URI(resolved).rawPath.orEmpty().lowercase() }.getOrDefault("")
      if (directMediaExtensions.none { lowerPath.endsWith(it) }) return@forEach
      val attrTitle =
        Regex("""\b(?:title|aria-label)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()
      val innerText =
        stripTags(match.groupValues[3])
          .replace(Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""), "")
          .replace(Regex("""\s+"""), " ")
          .trim()
      val title =
        attrTitle?.takeIf { it.length >= 2 }
          ?: innerText.takeIf { it.length >= 2 }
          ?: resolved.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').ifBlank { "Stream" }
      out.putIfAbsent(
        resolved,
        ChannelVideoItem(
          id = "media_${resolved.hashCode()}",
          title = title,
          streamOrPageUrl = resolved,
          channelName = channelTitle,
        ),
      )
    }
  }

  private fun collectVideoCardAnchors(
    html: String,
    pageUrl: String,
    channelTitle: String,
    out: MutableMap<String, ChannelVideoItem>,
  ) {
    val baseHost = pageUrl.toHttpUrlOrNull()?.host?.lowercase()
    val anchorRegex = Regex("""<a\b([^>]*\bhref\s*=\s*["']([^"'\s>#]+)["'][^>]*)>([\s\S]{1,1600}?)</a>""", RegexOption.IGNORE_CASE)
    anchorRegex.findAll(html).forEach { match ->
      if (out.size >= 60) return
      val attrs = match.groupValues[1]
      val rawHref = unescapeHtmlEntities(match.groupValues[2])
      val innerHtml = match.groupValues[3]

      if (rawHref.startsWith("javascript:", true) || rawHref.startsWith("mailto:", true)) return@forEach
      val resolved = resolveRelativeUrl(pageUrl, rawHref) ?: return@forEach
      if (resolved == pageUrl || resolved.trimEnd('/') == pageUrl.trimEnd('/')) return@forEach

      val parsed = resolved.toHttpUrlOrNull() ?: return@forEach
      if (baseHost != null && parsed.host.lowercase() != baseHost && !parsed.host.lowercase().endsWith(".$baseHost")) {
        // Keep cross-domain links only if they look like a recognized video platform/stream
        if (YouTubeUrlParser.parse(resolved) == null && directMediaExtensions.none { parsed.encodedPath.lowercase().endsWith(it) }) {
          return@forEach
        }
      }

      val pathLower = parsed.encodedPath.lowercase()
      val pathSegs = pathLower.split('/').filter { it.isNotBlank() }
      if (pathSegs.any { it in boilerplatePathTokens }) return@forEach
      val queryLower = parsed.query.orEmpty().lowercase()

      val hasVideoUrlHint =
        directMediaExtensions.any { pathLower.endsWith(it) } ||
          Regex(
            """/(?:watch|video|videos|vid|vids|v|shorts|short|clip|clips|episode|episodes|ep|play|player|media|embed|w|movie|movies|film|films|reel|reels|vod|stream|streams|show|shows|view|view_video)/""",
            RegexOption.IGNORE_CASE,
          ).containsMatchIn("$pathLower/") ||
          queryLower.contains("v=") ||
          queryLower.contains("video=") ||
          queryLower.contains("vid=") ||
          queryLower.contains("viewkey=") ||
          queryLower.contains("clip=") ||
          queryLower.contains("episode=") ||
          queryLower.contains("stream=") ||
          Regex("""^/\d{5,12}/?$""").matches(pathLower)

      val rawImgCandidate =
        Regex(
          """<img\b[^>]*\b(?:data-src|data-lazy-src|data-original|data-thumb|data-thumbnail|src)\s*=\s*["']([^"'\s>]+)["']""",
          RegexOption.IGNORE_CASE,
        ).find(innerHtml)?.groupValues?.getOrNull(1)
          ?: Regex("""<img\b[^>]*\bsrcset\s*=\s*["']([^"'\s,>]+)""", RegexOption.IGNORE_CASE)
            .find(innerHtml)?.groupValues?.getOrNull(1)
      val thumbUrl =
        rawImgCandidate?.let { resolveRelativeUrl(pageUrl, unescapeHtmlEntities(it)) }

      val durationText =
        Regex("""\b(\d{1,2}:\d{2}(?::\d{2})?)\b""").find(stripTags(innerHtml))?.groupValues?.getOrNull(1)
      val hasCardVisualCue = thumbUrl != null && durationText != null

      if (!hasVideoUrlHint && !hasCardVisualCue) return@forEach
      // Skip non-video channel tabs like /channel/foo/about or /videos?sort=...
      if (pathLower.endsWith("/videos") || pathLower.endsWith("/shorts") || pathLower.endsWith("/streams")) {
        return@forEach
      }

      val attrTitle =
        Regex("""\b(?:data-title|data-name|title|aria-label)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(attrs)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()
      val imgAlt =
        Regex("""<img\b[^>]*\balt\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(innerHtml)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlEntities)?.trim()
      val innerTitle =
        stripTags(innerHtml)
          .replace(Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""), "")
          .replace(Regex("""\s+"""), " ")
          .trim()

      val title =
        listOfNotNull(
          attrTitle?.takeIf { it.length >= 2 },
          innerTitle.takeIf { it.length >= 2 },
          imgAlt?.takeIf { it.length >= 2 },
        ).firstOrNull() ?: return@forEach

      val durationMs = parseColonDurationToMs(durationText)
      out.putIfAbsent(
        resolved,
        ChannelVideoItem(
          id = "card_${resolved.hashCode()}",
          title = title,
          streamOrPageUrl = resolved,
          thumbnailUrl = thumbUrl,
          durationMs = durationMs,
          durationText = durationText,
          channelName = channelTitle,
        ),
      )
    }
  }

  internal fun parseColonDurationToMs(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    val parts = raw.trim().split(':').mapNotNull { it.toLongOrNull() }
    val seconds =
      when (parts.size) {
        2 -> parts[0] * 60L + parts[1]
        3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
        else -> 0L
      }
    return seconds.coerceAtLeast(0L) * 1_000L
  }

  internal fun parseIsoDurationToMs(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""", RegexOption.IGNORE_CASE).find(raw.trim())
      ?: return 0L
    val h = m.groupValues[1].toLongOrNull() ?: 0L
    val min = m.groupValues[2].toLongOrNull() ?: 0L
    val s = m.groupValues[3].toLongOrNull() ?: 0L
    return (h * 3600L + min * 60L + s) * 1_000L
  }

  internal fun unescapeHtmlEntities(text: String): String =
    text
      .replace("&amp;", "&")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&apos;", "'")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&#x2F;", "/")

  private fun stripTags(html: String): String =
    unescapeHtmlEntities(html.replace(Regex("""<[^>]+>"""), " "))

  private fun extractXmlTag(xml: String, tagName: String): String? {
    val escaped = Regex.escape(tagName)
    val raw =
      Regex("""<$escaped[^>]*>([\s\S]*?)</$escaped>""", RegexOption.IGNORE_CASE)
        .find(xml)?.groupValues?.getOrNull(1)?.trim() ?: return null
    return unescapeHtmlEntities(raw.removePrefix("<![CDATA[").removeSuffix("]]>").trim())
  }

  private fun resolveRelativeUrl(baseUrl: String, target: String?): String? {
    val cleaned = target?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return baseUrl.toHttpUrlOrNull()?.resolve(cleaned)?.toString()
  }

  private fun formatSecondsLabel(totalSeconds: Long): String {
    if (totalSeconds <= 0L) return "0:00"
    val h = totalSeconds / 3600L
    val m = (totalSeconds % 3600L) / 60L
    val s = totalSeconds % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
  }

  private fun arrObj(array: JSONArray, index: Int): JSONObject? =
    array.optJSONObject(index)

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
