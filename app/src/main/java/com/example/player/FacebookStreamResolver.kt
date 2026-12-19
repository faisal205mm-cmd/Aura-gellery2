package com.example.player

import androidx.media3.common.MimeTypes
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class FacebookVideoRef(
  val videoId: String,
  val canonicalUrl: String,
  val kind: FacebookVideoKind,
)

enum class FacebookVideoKind {
  WATCH,
  REEL,
  VIDEO,
  SHARE,
}

/**
 * Resolves publicly accessible Facebook video, Reel, Watch, and share links into progressive MP4 /
 * DASH stream URLs for Media3 SW playback without bypassing login walls or private content.
 */
object FacebookStreamResolver {

  private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
  private const val MAX_HTML_BYTES = 2_097_152L

  private val facebookHosts =
    setOf(
      "facebook.com",
      "www.facebook.com",
      "m.facebook.com",
      "mbasic.facebook.com",
      "web.facebook.com",
      "touch.facebook.com",
      "fb.watch",
      "www.fb.watch",
      "fb.com",
      "www.fb.com",
      "l.facebook.com",
      "lm.facebook.com",
    )

  private val client: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(7_000L, TimeUnit.MILLISECONDS)
      .readTimeout(10_000L, TimeUnit.MILLISECONDS)
      .writeTimeout(6_000L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  private val verifyClient: OkHttpClient by lazy {
    AuraHttpClientProvider.baseClient
      .newBuilder()
      .connectTimeout(4_000L, TimeUnit.MILLISECONDS)
      .readTimeout(4_500L, TimeUnit.MILLISECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }

  @Volatile
  internal var resolverOverrideForTest: (suspend (String, Set<String>) -> ResolvedNetworkStream)? =
    null

  @Volatile
  internal var embedBaseUrlOverrideForTest: String? = null

  @Volatile
  internal var legacyEmbedBaseUrlOverrideForTest: String? = null

  @Volatile
  internal var mobileBaseUrlOverrideForTest: String? = null

  @Volatile
  internal var candidateVerifierOverrideForTest: ((String, Map<String, String>) -> Boolean)? = null

  fun isFacebookUrl(rawUrl: String): Boolean {
    val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
    val host = parsed.host.lowercase()
    return host in facebookHosts || host.endsWith(".facebook.com") || host.endsWith(".fb.watch")
  }

  fun unwrapFacebookLinkRedirect(rawUrl: String): String {
    val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return rawUrl.trim()
    val host = parsed.host.lowercase()
    if ((host == "l.facebook.com" || host == "lm.facebook.com") && parsed.encodedPath.startsWith("/l.php")) {
      val target = parsed.queryParameter("u")?.trim()?.takeIf { it.startsWith("http", ignoreCase = true) }
      if (target != null) return target
    }
    if (host in facebookHosts && parsed.encodedPath.contains("/plugins/video.php")) {
      val href = parsed.queryParameter("href")?.trim()?.takeIf { it.startsWith("http", ignoreCase = true) }
      if (href != null) return href
    }
    if (host in facebookHosts && parsed.encodedPath.contains("/video/embed")) {
      val videoId = parsed.queryParameter("video_id")?.trim()?.takeIf { Regex("""^\d{5,22}$""").matches(it) }
      if (videoId != null) return "https://www.facebook.com/watch/?v=$videoId"
    }
    return rawUrl.trim()
  }

  fun parseVideoRef(rawUrl: String): FacebookVideoRef? {
    val unwrapped = unwrapFacebookLinkRedirect(rawUrl)
    val parsed = unwrapped.toHttpUrlOrNull() ?: return null
    val host = parsed.host.lowercase()
    if (host !in facebookHosts && !host.endsWith(".facebook.com") && !host.endsWith(".fb.watch")) {
      return null
    }

    val segs = parsed.pathSegments.filter { it.isNotBlank() }
    val path = parsed.encodedPath

    if (host == "fb.watch" || host == "www.fb.watch" || host.endsWith(".fb.watch")) {
      val token = segs.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
      return FacebookVideoRef(
        videoId = token,
        canonicalUrl = "https://fb.watch/$token/",
        kind = FacebookVideoKind.SHARE,
      )
    }

    // /watch/?v=123456 or /video.php?v=123456
    val queryVideoId =
      parsed.queryParameter("v")?.trim()?.takeIf { Regex("""^\d{5,22}$""").matches(it) }
        ?: parsed.queryParameter("video_id")?.trim()?.takeIf { Regex("""^\d{5,22}$""").matches(it) }
    if (queryVideoId != null) {
      return FacebookVideoRef(
        videoId = queryVideoId,
        canonicalUrl = "https://www.facebook.com/watch/?v=$queryVideoId",
        kind = FacebookVideoKind.WATCH,
      )
    }

    // /watch/1234567890 (numeric id)
    if (segs.size >= 2 && segs[0].equals("watch", ignoreCase = true)) {
      val numericId = segs[1].takeIf { Regex("""^\d{5,22}$""").matches(it) }
      if (numericId != null) {
        return FacebookVideoRef(
          videoId = numericId,
          canonicalUrl = "https://www.facebook.com/watch/?v=$numericId",
          kind = FacebookVideoKind.WATCH,
        )
      }
    }

    // /reel/1234567890 or /reels/1234567890
    val reelMatch =
      Regex("""^/reels?/([A-Za-z0-9_-]{5,32})/?""", RegexOption.IGNORE_CASE).find(path)
    if (reelMatch != null) {
      val id = reelMatch.groupValues[1]
      return FacebookVideoRef(
        videoId = id,
        canonicalUrl = "https://www.facebook.com/reel/$id",
        kind = FacebookVideoKind.REEL,
      )
    }

    // /<page>/videos/<optional_slug_or_vb.id>/<numeric_id>
    val pageVideosMatch =
      Regex("""^/[^/]+/videos/(?:[^/]+/)?(\d{5,22})/?""", RegexOption.IGNORE_CASE).find(path)
    if (pageVideosMatch != null) {
      val id = pageVideosMatch.groupValues[1]
      return FacebookVideoRef(
        videoId = id,
        canonicalUrl = unwrapped,
        kind = FacebookVideoKind.VIDEO,
      )
    }

    // /videos/<numeric_id>
    val directVideosMatch =
      Regex("""^/videos/(\d{5,22})/?""", RegexOption.IGNORE_CASE).find(path)
    if (directVideosMatch != null) {
      val id = directVideosMatch.groupValues[1]
      return FacebookVideoRef(
        videoId = id,
        canonicalUrl = "https://www.facebook.com/watch/?v=$id",
        kind = FacebookVideoKind.VIDEO,
      )
    }

    // /share/v/<token> or /share/r/<token> or /share/p/<token>
    val shareMatch =
      Regex("""^/share/(?:[vrp]/)?([A-Za-z0-9_-]{4,40})/?""", RegexOption.IGNORE_CASE).find(path)
    if (shareMatch != null) {
      val token = shareMatch.groupValues[1]
      return FacebookVideoRef(
        videoId = token,
        canonicalUrl = unwrapped,
        kind = FacebookVideoKind.SHARE,
      )
    }

    // /story.php?story_fbid=... or /permalink.php?story_fbid=...
    val storyFbid = parsed.queryParameter("story_fbid")?.trim()?.takeIf { it.isNotBlank() }
    if ((path.contains("story.php") || path.contains("permalink.php")) && storyFbid != null) {
      return FacebookVideoRef(
        videoId = storyFbid,
        canonicalUrl = unwrapped,
        kind = FacebookVideoKind.VIDEO,
      )
    }

    return null
  }

  suspend fun resolve(
    rawUrl: String,
    skipUrls: Set<String> = emptySet(),
  ): ResolvedNetworkStream =
    withContext(Dispatchers.IO) {
      resolverOverrideForTest?.let { return@withContext it(rawUrl, skipUrls) }

      val unwrapped = unwrapFacebookLinkRedirect(rawUrl)
      val ref = parseVideoRef(unwrapped)
      val canonicalTarget = ref?.canonicalUrl ?: unwrapped

      val candidates = ArrayList<FacebookCandidate>()
      var resolvedTitle: String? = null
      var resolvedAuthor: String? = null
      var resolvedDurationMs = 0L
      var capturedCookies: String? = null
      var finalResolvedPageUrl = unwrapped
      var discoveredRedirectUrl: String? = null
      var sawLoginWall = false
      var httpDeniedCode: Int? = null

      fun mergeMeta(meta: ExtractedFacebookPage) {
        if (resolvedTitle.isNullOrBlank() && !meta.title.isNullOrBlank()) {
          resolvedTitle = meta.title
        }
        if (resolvedAuthor.isNullOrBlank() && !meta.author.isNullOrBlank()) {
          resolvedAuthor = meta.author
        }
        if (resolvedDurationMs <= 0L && meta.durationMs > 0L) {
          resolvedDurationMs = meta.durationMs
        }
        if (discoveredRedirectUrl.isNullOrBlank() && !meta.discoveredCanonicalUrl.isNullOrBlank()) {
          discoveredRedirectUrl = meta.discoveredCanonicalUrl
        }
        if (meta.sawLoginWall) sawLoginWall = true
        candidates.addAll(meta.candidates)
      }

      // 1. Primary fetch of public watch/reel/share URL with clean Desktop Chrome navigation headers
      val primaryFetch = fetchHtml(unwrapped, desktopHeaders(referer = null, cookies = null))
      capturedCookies = mergeCookies(capturedCookies, primaryFetch.setCookies)
      if (primaryFetch.httpCode == 401 || primaryFetch.httpCode == 403) {
        httpDeniedCode = primaryFetch.httpCode
      }
      if (!primaryFetch.finalUrl.isNullOrBlank()) {
        finalResolvedPageUrl = primaryFetch.finalUrl
      }
      if (!primaryFetch.body.isNullOrBlank()) {
        mergeMeta(extractFacebookStreamCandidates(primaryFetch.body, primaryFetch.finalUrl ?: unwrapped))
      }

      // Resolve canonical URL from HTTP redirect OR HTML canonical/og:url/meta-refresh/JS redirect
      val redirectRef =
        listOfNotNull(
          discoveredRedirectUrl,
          finalResolvedPageUrl,
          canonicalTarget,
        ).firstNotNullOfOrNull { parseVideoRef(it)?.takeIf { r -> Regex("""^\d{5,22}$""").matches(r.videoId) } }
      val canonicalAfterRedirect =
        redirectRef?.canonicalUrl
          ?: discoveredRedirectUrl
          ?: parseVideoRef(finalResolvedPageUrl)?.canonicalUrl
          ?: canonicalTarget
      val numericVideoId =
        redirectRef?.videoId
          ?: ref?.videoId?.takeIf { Regex("""^\d{5,22}$""").matches(it) }

      if (candidates.none { it.url !in skipUrls } && canonicalAfterRedirect != unwrapped) {
        val canonicalFetch =
          fetchHtml(canonicalAfterRedirect, desktopHeaders(referer = unwrapped, cookies = capturedCookies))
        capturedCookies = mergeCookies(capturedCookies, canonicalFetch.setCookies)
        if (!canonicalFetch.body.isNullOrBlank()) {
          mergeMeta(
            extractFacebookStreamCandidates(
              canonicalFetch.body,
              canonicalFetch.finalUrl ?: canonicalAfterRedirect,
            )
          )
        }
      }

      // 2. Facebook public embed plugin (www.facebook.com/plugins/video.php?href=...)
      if (candidates.none { it.url !in skipUrls }) {
        val embedBase = embedBaseUrlOverrideForTest ?: "https://www.facebook.com/plugins/video.php"
        val encodedHref = URLEncoder.encode(canonicalAfterRedirect, "UTF-8")
        val sep = if (embedBase.contains('?')) '&' else '?'
        val embedUrl = "$embedBase${sep}href=$encodedHref&show_text=0"
        val embedFetch =
          fetchHtml(embedUrl, desktopHeaders(referer = "https://www.facebook.com/", cookies = capturedCookies))
        capturedCookies = mergeCookies(capturedCookies, embedFetch.setCookies)
        if (!embedFetch.body.isNullOrBlank()) {
          mergeMeta(extractFacebookStreamCandidates(embedFetch.body, embedFetch.finalUrl ?: embedUrl))
        }
      }

      // 3. Facebook legacy numeric embed endpoint (www.facebook.com/video/embed?video_id=<id>)
      if (candidates.none { it.url !in skipUrls } && numericVideoId != null) {
        val legacyBase = legacyEmbedBaseUrlOverrideForTest ?: "https://www.facebook.com/video/embed"
        val sep = if (legacyBase.contains('?')) '&' else '?'
        val legacyUrl = "$legacyBase${sep}video_id=$numericVideoId"
        val legacyFetch =
          fetchHtml(legacyUrl, desktopHeaders(referer = "https://www.facebook.com/", cookies = capturedCookies))
        capturedCookies = mergeCookies(capturedCookies, legacyFetch.setCookies)
        if (!legacyFetch.body.isNullOrBlank()) {
          mergeMeta(extractFacebookStreamCandidates(legacyFetch.body, legacyFetch.finalUrl ?: legacyUrl))
        }
      }

      // 4. Mobile web fallback (m.facebook.com) with Android mobile browser UA
      if (candidates.none { it.url !in skipUrls }) {
        val mobileUrl = buildMobileFallbackUrl(canonicalAfterRedirect)
        if (mobileUrl != null) {
          val mobileFetch =
            fetchHtml(mobileUrl, mobileHeaders(referer = null, cookies = capturedCookies))
          capturedCookies = mergeCookies(capturedCookies, mobileFetch.setCookies)
          if (!mobileFetch.body.isNullOrBlank()) {
            mergeMeta(extractFacebookStreamCandidates(mobileFetch.body, mobileFetch.finalUrl ?: mobileUrl))
          }
        }
      }

      val orderedCandidates =
        candidates
          .filter { it.url !in skipUrls }
          .distinctBy { "${it.url}|${it.companionAudioUrl.orEmpty()}" }
          .sortedByDescending { it.priority }

      val playbackHeaders =
        buildPlaybackHeaders(
          referer = "https://www.facebook.com/",
          cookies = capturedCookies,
          userAgent = DESKTOP_USER_AGENT,
        )

      if (orderedCandidates.isNotEmpty()) {
        val verifier = candidateVerifierOverrideForTest ?: ::verifyCandidateReachable
        val verifiedLive = ArrayList<FacebookCandidate>(orderedCandidates.size)
        val unverified = ArrayList<FacebookCandidate>(orderedCandidates.size)
        for ((index, candidate) in orderedCandidates.withIndex()) {
          if (verifiedLive.size >= 4) break
          if (index < 6 && verifier(candidate.url, playbackHeaders)) {
            val audioOk =
              candidate.companionAudioUrl == null ||
                verifier(candidate.companionAudioUrl, playbackHeaders)
            if (audioOk) {
              verifiedLive.add(candidate)
            }
          } else {
            unverified.add(candidate)
          }
        }
        val finalOrder = verifiedLive.ifEmpty { unverified.take(5) }
        val streams =
          finalOrder.map { candidate ->
            ResolvedNetworkStream(
              originalUrl = rawUrl,
              resolvedUrl = candidate.url,
              media3MimeType = candidate.media3MimeType,
              containerMimeType = candidate.containerMimeType,
              companionAudioUrl = candidate.companionAudioUrl,
              companionAudioMimeType = candidate.companionAudioMimeType,
              requestHeaders = playbackHeaders,
              resolvedTitle = resolvedTitle,
              resolvedAuthor = resolvedAuthor,
              resolvedDurationMs = resolvedDurationMs,
              sourceTag = candidate.sourceTag,
            )
          }
        return@withContext streams.first().copy(fallbackStreams = streams.drop(1))
      }

      val errorMessage =
        when {
          httpDeniedCode != null || sawLoginWall ->
            "This Facebook video requires sign-in or is not publicly shared. Aura Gellery only plays publicly accessible Facebook videos."
          else ->
            "No playable public Facebook video stream was found for this link."
        }

      ResolvedNetworkStream(
        originalUrl = rawUrl,
        resolvedUrl = canonicalAfterRedirect,
        media3MimeType = null,
        containerMimeType = "text/html",
        requestHeaders = playbackHeaders,
        resolvedTitle = resolvedTitle,
        resolvedAuthor = resolvedAuthor,
        resolvedDurationMs = resolvedDurationMs,
        resolutionError = errorMessage,
      )
    }

  internal data class FacebookCandidate(
    val url: String,
    val priority: Int,
    val media3MimeType: String? = null,
    val containerMimeType: String = "video/mp4",
    val companionAudioUrl: String? = null,
    val companionAudioMimeType: String? = null,
    val sourceTag: String,
  )

  internal data class ExtractedFacebookPage(
    val candidates: List<FacebookCandidate>,
    val title: String? = null,
    val author: String? = null,
    val durationMs: Long = 0L,
    val discoveredCanonicalUrl: String? = null,
    val sawLoginWall: Boolean = false,
  )

  internal fun extractFacebookStreamCandidates(
    html: String,
    pageUrl: String,
  ): ExtractedFacebookPage {
    val found = ArrayList<FacebookCandidate>()
    val seenKeys = HashSet<String>()

    fun addCandidate(candidate: FacebookCandidate, allowAudioCheck: Boolean = true) {
      val cleaned = unescapeFacebookUrl(candidate.url) ?: return
      if (!isLikelyVideoMediaUrl(cleaned)) return
      if (allowAudioCheck && isLikelyAudioOnlyUrl(cleaned)) return
      val cleanedAudio = candidate.companionAudioUrl?.let(::unescapeFacebookUrl)
      val key = "$cleaned|${cleanedAudio.orEmpty()}"
      if (seenKeys.add(key)) {
        found.add(candidate.copy(url = cleaned, companionAudioUrl = cleanedAudio))
      }
    }

    // 1. Named Facebook Relay/GraphQL & legacy player JSON properties (HD H.264 progressive first, then SD)
    val prioritizedKeys =
      listOf(
        Triple("browser_native_hd_url", 100, "fb_native_hd"),
        Triple("playable_url_quality_hd", 96, "fb_playable_hd"),
        Triple("hd_src_no_ratelimit", 94, "fb_hd_noratelimit"),
        Triple("hd_src", 92, "fb_hd_src"),
        Triple("hdUrl", 90, "fb_hd_url"),
        Triple("browser_native_sd_url", 86, "fb_native_sd"),
        Triple("playable_url", 84, "fb_playable_sd"),
        Triple("sd_src_no_ratelimit", 82, "fb_sd_noratelimit"),
        Triple("sd_src", 80, "fb_sd_src"),
        Triple("sdUrl", 78, "fb_sd_url"),
        Triple("progressive_url", 74, "fb_progressive"),
        Triple("video_url", 72, "fb_video_url"),
      )

    for ((key, rank, tag) in prioritizedKeys) {
      val escapedPattern =
        Regex("""(?:\\"|")${Regex.escape(key)}(?:\\"|")\s*:\s*(?:\\"|")(https?(?::\\?/|://)(?:\\.|[^"\\])+)(?:\\"|")""")
      escapedPattern.findAll(html).forEach { match ->
        addCandidate(
          FacebookCandidate(
            url = match.groupValues[1],
            priority = rank,
            media3MimeType = null,
            containerMimeType = "video/mp4",
            sourceTag = tag,
          ),
          allowAudioCheck = false,
        )
      }
    }

    // 2. Embedded DASH manifest XML inside JSON ("dash_manifest", "dash_manifest_xml", "dash_manifest_xml_string", "playable_url_dash")
    val dashKeyRegex =
      Regex("""(?:\\"|")dash_manifest(?:_xml(?:_string)?)?(?:\\"|")\s*:\s*(?:\\"|")((?:\\.|[^"\\])+)(?:\\"|")""")
    dashKeyRegex.findAll(html).forEach { match ->
      val unescapedXml = unescapeJsonString(match.groupValues[1])
      extractDashBaseUrls(unescapedXml).forEach { dashCandidate ->
        addCandidate(dashCandidate, allowAudioCheck = false)
      }
    }

    val dashUrlRegex =
      Regex("""(?:\\"|")playable_url_dash(?:\\"|")\s*:\s*(?:\\"|")(https?(?::\\?/|://)(?:\\.|[^"\\])+)(?:\\"|")""")
    dashUrlRegex.findAll(html).forEach { match ->
      addCandidate(
        FacebookCandidate(
          url = match.groupValues[1],
          priority = 66,
          media3MimeType = MimeTypes.APPLICATION_MPD,
          containerMimeType = MimeTypes.APPLICATION_MPD,
          sourceTag = "fb_dash_manifest",
        ),
        allowAudioCheck = false,
      )
    }

    // 3. Mobile m.facebook data-store JSON {"src":"https://...mp4"} or non-audio "base_url" fbcdn mp4
    val baseUrlPattern =
      Regex("""(?:\\"|")base_url(?:\\"|")\s*:\s*(?:\\"|")(https?(?::\\?/|://)(?:\\.|[^"\\])+)(?:\\"|")""")
    baseUrlPattern.findAll(html).forEach { match ->
      val raw = match.groupValues[1]
      if (raw.contains("fbcdn", ignoreCase = true) || raw.contains(".mp4", ignoreCase = true)) {
        addCandidate(
          FacebookCandidate(
            url = raw,
            priority = 65,
            media3MimeType = null,
            containerMimeType = "video/mp4",
            sourceTag = "fb_base_url",
          )
        )
      }
    }

    val dataStoreSrcRegex =
      Regex("""&quot;src&quot;:&quot;(https?://[^&]+?\.mp4[^&]*)&quot;|"src"\s*:\s*"(https?(?::\\?/|://)[^"\\]+?\.mp4[^"\\]*)"""")
    dataStoreSrcRegex.findAll(html).forEach { match ->
      val url = match.groupValues[1].ifBlank { match.groupValues[2] }
      addCandidate(
        FacebookCandidate(
          url = url,
          priority = 76,
          media3MimeType = null,
          containerMimeType = "video/mp4",
          sourceTag = "fb_mobile_datastore",
        )
      )
    }

    // 4. OpenGraph og:video / <video src=...> / <source src=...>
    val ogVideoRegex =
      Regex(
        """<meta\b[^>]*?(?:property|name)\s*=\s*["'](?:og:video(?::url|:secure_url)?|twitter:player:stream)["'][^>]*?\bcontent\s*=\s*["']([^"'\s>]+)["']""",
        RegexOption.IGNORE_CASE,
      )
    ogVideoRegex.findAll(html).forEach { match ->
      addCandidate(
        FacebookCandidate(
          url = match.groupValues[1],
          priority = 64,
          sourceTag = "fb_og_video",
        )
      )
    }

    val htmlVideoRegex =
      Regex("""<(?:video|source)\b[^>]*?\bsrc\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
    htmlVideoRegex.findAll(html).forEach { match ->
      addCandidate(
        FacebookCandidate(
          url = match.groupValues[1],
          priority = 62,
          sourceTag = "fb_html5_video",
        )
      )
    }

    // 5. Fallback scan for direct video.*.fbcdn.net MP4 URLs in inline JSON (excluding audio-only chunks)
    val fbcdnRegex =
      Regex("""https?(?::\\?/|://)video[^"'\s<>\\]*?fbcdn\.net[^"'\s<>\\]+?\.mp4[^"'\s<>\\]*""", RegexOption.IGNORE_CASE)
    fbcdnRegex.findAll(html).forEach { match ->
      addCandidate(
        FacebookCandidate(
          url = match.value,
          priority = 60,
          sourceTag = "fb_fbcdn_scan",
        )
      )
    }

    val discoveredCanonical = extractCanonicalOrRedirectUrl(html)
    val title = extractTitle(html)
    val author = extractAuthor(html)
    val durationMs = extractDurationMs(html)
    val lower = html.lowercase()
    val sawLoginWall =
      found.isEmpty() &&
        (lower.contains("id=\"login_form\"") ||
          lower.contains("log in or sign up to view") ||
          lower.contains("you must log in to continue") ||
          lower.contains("/login/?next=") ||
          pageUrl.contains("/login", ignoreCase = true))

    return ExtractedFacebookPage(
      candidates = found,
      title = title,
      author = author,
      durationMs = durationMs,
      discoveredCanonicalUrl = discoveredCanonical,
      sawLoginWall = sawLoginWall,
    )
  }

  private fun extractCanonicalOrRedirectUrl(html: String): String? {
    val candidates =
      listOfNotNull(
        Regex("""<meta\b[^>]*?http-equiv\s*=\s*["']refresh["'][^>]*?content\s*=\s*["'][^"']*url=([^"'\s;>]+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
        Regex("""<link\b[^>]*?rel\s*=\s*["']canonical["'][^>]*?href\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
        Regex("""<meta\b[^>]*?property\s*=\s*["']og:url["'][^>]*?content\s*=\s*["']([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
        Regex("""window\.location(?:\.replace|\.href)\s*(?:\(|=)\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
      )
    for (raw in candidates) {
      val cleaned = unescapeFacebookUrl(raw) ?: continue
      val ref = parseVideoRef(cleaned)
      if (ref != null && Regex("""^\d{5,22}$""").matches(ref.videoId)) {
        return ref.canonicalUrl
      }
    }
    return null
  }

  private fun extractDashBaseUrls(xml: String): List<FacebookCandidate> {
    if (!xml.contains("<MPD", ignoreCase = true)) return emptyList()
    val adaptationRegex =
      Regex("""<AdaptationSet\b([^>]*)>([\s\S]*?)</AdaptationSet>""", RegexOption.IGNORE_CASE)
    val repRegex =
      Regex("""<Representation\b([^>]*)>([\s\S]*?)</Representation>""", RegexOption.IGNORE_CASE)
    val baseUrlTagRegex =
      Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)

    data class VideoRep(val codecs: String, val height: Int, val bandwidth: Int, val url: String)
    val videoReps = ArrayList<VideoRep>()
    val audioReps = ArrayList<Pair<Int, String>>()

    adaptationRegex.findAll(xml).forEach { adapt ->
      val adaptAttrs = adapt.groupValues[1]
      val adaptBody = adapt.groupValues[2]
      val contentType =
        Regex("""\bcontentType\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(adaptAttrs)?.groupValues?.getOrNull(1)?.lowercase()
      val mimeAttr =
        Regex("""\bmimeType\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(adaptAttrs)?.groupValues?.getOrNull(1)?.lowercase()
      val adaptCodecs =
        Regex("""\bcodecs\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(adaptAttrs)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()

      repRegex.findAll(adaptBody).forEach { rep ->
        val repAttrs = rep.groupValues[1]
        val repBody = rep.groupValues[2]
        val baseUrl = baseUrlTagRegex.find(repBody)?.groupValues?.getOrNull(1)?.trim() ?: return@forEach
        val repMime =
          Regex("""\bmimeType\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(repAttrs)?.groupValues?.getOrNull(1)?.lowercase() ?: mimeAttr.orEmpty()
        val codecs =
          Regex("""\bcodecs\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(repAttrs)?.groupValues?.getOrNull(1)?.lowercase() ?: adaptCodecs
        val height =
          Regex("""\bheight\s*=\s*["'](\d+)["']""", RegexOption.IGNORE_CASE)
            .find(repAttrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val bandwidth =
          Regex("""\bbandwidth\s*=\s*["'](\d+)["']""", RegexOption.IGNORE_CASE)
            .find(repAttrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

        when {
          contentType == "audio" || repMime.startsWith("audio/") || codecs.startsWith("mp4a") ->
            audioReps.add(bandwidth to baseUrl)
          contentType == "video" || repMime.startsWith("video/") ->
            videoReps.add(VideoRep(codecs = codecs, height = height, bandwidth = bandwidth, url = baseUrl))
        }
      }
    }

    if (videoReps.isEmpty()) return emptyList()
    val bestAudio = audioReps.maxByOrNull { it.first }?.second

    // Prefer H.264 (avc1) for widest SW decoder compatibility, then VP9, then AV1
    fun codecScore(codecs: String): Int =
      when {
        codecs.contains("avc1") || codecs.contains("h264") -> 3
        codecs.contains("vp09") || codecs.contains("vp9") -> 2
        codecs.contains("av01") -> 0
        else -> 1
      }

    return videoReps
      .sortedWith(
        compareByDescending<VideoRep> { codecScore(it.codecs) }
          .thenByDescending { it.height in 360..1080 }
          .thenByDescending { it.bandwidth }
      )
      .take(2)
      .mapIndexed { idx, rep ->
        val isH264 = codecScore(rep.codecs) >= 3
        FacebookCandidate(
          url = rep.url,
          priority = if (idx == 0) (if (isH264) 77 else 69) else (if (isH264) 67 else 61),
          media3MimeType = null,
          containerMimeType = "video/mp4",
          companionAudioUrl = bestAudio,
          companionAudioMimeType = if (bestAudio != null) MimeTypes.AUDIO_AAC else null,
          sourceTag = if (idx == 0) "fb_dash_hd" else "fb_dash_sd",
        )
      }
  }

  private fun verifyCandidateReachable(url: String, headers: Map<String, String>): Boolean =
    runCatching {
      val req =
        Request.Builder()
          .url(url)
          .get()
          .header("Range", "bytes=0-1023")
          .apply { headers.forEach { (k, v) -> header(k, v) } }
          .build()
      verifyClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use false
        val ct = resp.header("Content-Type")?.lowercase().orEmpty()
        if (ct.contains("text/html") || ct.contains("application/xhtml")) return@use false
        val peek =
          resp.body?.source()?.let { src ->
            src.request(128L)
            val buf = src.buffer.clone()
            val len = minOf(buf.size, 128L)
            if (len > 0L) buf.readByteArray(len) else ByteArray(0)
          } ?: ByteArray(0)
        if (peek.isNotEmpty()) {
          val head = peek.decodeToString(0, minOf(peek.size, 128)).trimStart().lowercase()
          if (head.startsWith("<!doctype html") || head.startsWith("<html")) return@use false
        }
        true
      }
    }.getOrDefault(false)

  private fun isLikelyAudioOnlyUrl(url: String): Boolean {
    val lower = url.lowercase()
    if (lower.contains("bytestart=") || lower.contains("byteend=")) return true
    if (lower.contains("mime=audio") || lower.contains("audio_only") || lower.contains("dash_audio")) {
      return true
    }
    if (lower.contains("efg=")) {
      val efgIdx = lower.indexOf("efg=")
      val efgEncoded = url.substring(efgIdx + 4).substringBefore('&').substringBefore('#')
      runCatching {
        val rawEfg = java.net.URLDecoder.decode(efgEncoded, "UTF-8").replace('+', '-').replace('/', '_')
        val decodedBytes =
          android.util.Base64.decode(
            rawEfg,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
          )
        val decoded = String(decodedBytes, Charsets.UTF_8).lowercase()
        if (decoded.contains("audio") && !decoded.contains("video")) return true
      }
    }
    return false
  }

  private fun extractTitle(html: String): String? {
    val candidates =
      listOfNotNull(
        Regex("""<meta\b[^>]*?(?:property|name)\s*=\s*["']og:title["'][^>]*?\bcontent\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
        Regex("""<meta\b[^>]*?\bcontent\s*=\s*["']([^"']+)["'][^>]*?(?:property|name)\s*=\s*["']og:title["']""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
        Regex(""""title"\s*:\s*\{\s*"text"\s*:\s*"((?:\\.|[^"\\]){2,180})"""")
          .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString),
        Regex(""""message"\s*:\s*\{\s*"text"\s*:\s*"((?:\\.|[^"\\]){2,180})"""")
          .find(html)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString),
        Regex("""<title[^>]*>([\s\S]{2,180}?)</title>""", RegexOption.IGNORE_CASE)
          .find(html)?.groupValues?.getOrNull(1),
      )

    for (raw in candidates) {
      val cleaned =
        unescapeHtmlEntities(raw)
          .replace(Regex("""\s*\|\s*Facebook\s*$""", RegexOption.IGNORE_CASE), "")
          .replace(Regex("""\s*-\s*Facebook\s*$""", RegexOption.IGNORE_CASE), "")
          .replace(Regex("""\s+"""), " ")
          .trim()
      if (cleaned.length < 2) continue
      val lower = cleaned.lowercase()
      if (
        lower in setOf("facebook", "watch", "reels", "facebook watch", "error") ||
          lower.startsWith("log in") ||
          lower.startsWith("log into facebook")
      ) {
        continue
      }
      return cleaned.take(150)
    }
    return null
  }

  private fun extractAuthor(html: String): String? {
    val patterns =
      listOf(
        Regex(""""owner"\s*:\s*\{[^{}]{0,200}?"name"\s*:\s*"((?:\\.|[^"\\]){2,80})""""),
        Regex(""""actors"\s*:\s*\[\s*\{[^{}]{0,200}?"name"\s*:\s*"((?:\\.|[^"\\]){2,80})""""),
        Regex(""""author_name"\s*:\s*"((?:\\.|[^"\\]){2,80})""""),
        Regex("""<meta\b[^>]*?name\s*=\s*["']author["'][^>]*?\bcontent\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
      )
    for (pattern in patterns) {
      val match = pattern.find(html)?.groupValues?.getOrNull(1) ?: continue
      val cleaned = unescapeHtmlEntities(unescapeJsonString(match)).trim()
      if (cleaned.length >= 2 && !cleaned.equals("Facebook", ignoreCase = true)) {
        return cleaned.take(80)
      }
    }
    return null
  }

  private fun extractDurationMs(html: String): Long {
    val msMatch =
      Regex(""""playable_duration_in_ms"\s*:\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toLongOrNull()
    if (msMatch != null && msMatch > 0L) return msMatch
    val secMatch =
      (Regex(""""(?:duration_s|length_in_second|duration)"\s*:\s*(\d+(?:\.\d+)?)""").find(html)
        ?.groupValues?.getOrNull(1)?.toDoubleOrNull())
    if (secMatch != null && secMatch > 0.0) {
      return (secMatch * 1_000.0).toLong()
    }
    return 0L
  }

  private fun buildMobileFallbackUrl(url: String): String? {
    val override = mobileBaseUrlOverrideForTest
    if (!override.isNullOrBlank()) {
      val parsed = url.toHttpUrlOrNull() ?: return override
      val q = parsed.encodedQuery?.let { "?$it" }.orEmpty()
      return "${override.trimEnd('/')}${parsed.encodedPath}$q"
    }
    val parsed = url.toHttpUrlOrNull() ?: return null
    val host = parsed.host.lowercase()
    if (host == "m.facebook.com" || host == "mbasic.facebook.com") return null
    return parsed.newBuilder().host("m.facebook.com").build().toString()
  }

  private data class FetchResult(
    val httpCode: Int = 0,
    val finalUrl: String? = null,
    val body: String? = null,
    val setCookies: List<String> = emptyList(),
  )

  private fun fetchHtml(url: String, headers: Map<String, String>): FetchResult {
    val req =
      Request.Builder()
        .url(url)
        .get()
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .build()
    return runCatching {
      client.newCall(req).execute().use { resp ->
        val cookies = resp.headers("Set-Cookie")
        val finalUrl = resp.request.url.toString()
        if (!resp.isSuccessful) {
          return@use FetchResult(httpCode = resp.code, finalUrl = finalUrl, setCookies = cookies)
        }
        val ct = resp.header("Content-Type")?.lowercase().orEmpty()
        if (ct.startsWith("video/")) {
          return@use FetchResult(
            httpCode = resp.code,
            finalUrl = finalUrl,
            body = "<video src=\"$finalUrl\"></video>",
            setCookies = cookies,
          )
        }
        val text =
          resp.body?.source()?.let { src ->
            src.request(MAX_HTML_BYTES)
            val buf = src.buffer.clone()
            val count = minOf(buf.size, MAX_HTML_BYTES)
            if (count > 0L) buf.readUtf8(count) else ""
          }.orEmpty()
        FetchResult(
          httpCode = resp.code,
          finalUrl = finalUrl,
          body = text,
          setCookies = cookies,
        )
      }
    }.getOrDefault(FetchResult())
  }

  private fun desktopHeaders(referer: String?, cookies: String?): Map<String, String> =
    buildMap {
      put("User-Agent", DESKTOP_USER_AGENT)
      put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
      put("Accept-Language", "en-US,en;q=0.9")
      put("Sec-Fetch-Dest", "document")
      put("Sec-Fetch-Mode", "navigate")
      put("Sec-Fetch-Site", if (referer.isNullOrBlank()) "none" else "same-origin")
      put("Sec-Fetch-User", "?1")
      put("Upgrade-Insecure-Requests", "1")
      referer?.let { put("Referer", it) }
      if (!cookies.isNullOrBlank()) put("Cookie", cookies)
    }

  private fun mobileHeaders(referer: String?, cookies: String?): Map<String, String> =
    buildMap {
      put("User-Agent", NetworkStreamResolver.BROWSER_USER_AGENT)
      put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
      put("Accept-Language", "en-US,en;q=0.9")
      referer?.let { put("Referer", it) }
      if (!cookies.isNullOrBlank()) put("Cookie", cookies)
    }

  private fun buildPlaybackHeaders(
    referer: String,
    cookies: String?,
    userAgent: String,
  ): Map<String, String> =
    buildMap {
      put("User-Agent", userAgent)
      put("Accept", "*/*")
      put("Accept-Language", "en-US,en;q=0.9")
      put("Referer", referer)
      put("Origin", "https://www.facebook.com")
      if (!cookies.isNullOrBlank()) put("Cookie", cookies)
    }

  private fun mergeCookies(existing: String?, setCookieHeaders: List<String>): String? {
    if (setCookieHeaders.isEmpty()) return existing
    val pairs = LinkedHashMap<String, String>()
    existing
      ?.split(';')
      ?.map { it.trim() }
      ?.filter { it.contains('=') }
      ?.forEach { kv ->
        val k = kv.substringBefore('=').trim()
        val v = kv.substringAfter('=').trim()
        if (k.isNotEmpty()) pairs[k] = v
      }
    setCookieHeaders.forEach { header ->
      val nv = header.substringBefore(';').trim()
      if (nv.contains('=')) {
        val k = nv.substringBefore('=').trim()
        val v = nv.substringAfter('=').trim()
        if (k.isNotEmpty()) pairs[k] = v
      }
    }
    return if (pairs.isEmpty()) null else pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
  }

  private fun isLikelyVideoMediaUrl(url: String): Boolean {
    val lower = url.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return false
    val pathOnly = lower.substringBefore('?').substringBefore('#')
    if (
      pathOnly.endsWith(".jpg") ||
        pathOnly.endsWith(".jpeg") ||
        pathOnly.endsWith(".png") ||
        pathOnly.endsWith(".webp") ||
        pathOnly.endsWith(".gif") ||
        pathOnly.endsWith(".svg")
    ) {
      return false
    }
    return true
  }

  internal fun unescapeFacebookUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val unescaped =
      unescapeHtmlEntities(unescapeJsonString(trimmed))
        .trim()
        .trim('"')
        .trim('\'')
    return unescaped.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
  }

  private fun unescapeJsonString(raw: String): String {
    var s =
      raw
        .replace("\\\\/", "/")
        .replace("\\/", "/")
        .replace("\\\"", "\"")
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
    s = s.replace("\\\\u", "\\u")
    val unicodeRegex = Regex("""\\u([0-9a-fA-F]{4})""")
    s =
      unicodeRegex.replace(s) { m ->
        val code = m.groupValues[1].toIntOrNull(16)
        if (code != null) code.toChar().toString() else m.value
      }
    return s
  }

  private fun unescapeHtmlEntities(text: String): String =
    text
      .replace("&amp;", "&")
      .replace("&#038;", "&")
      .replace("&#38;", "&")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&apos;", "'")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&#x2F;", "/")
      .replace("&#x3A;", ":")
      .replace("&#x3D;", "=")
      .replace("&#x3F;", "?")
      .replace("&#x26;", "&")
}
