package com.example

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.PlaylistRepositoryImpl
import com.example.data.repository.VideoRepositoryImpl
import com.example.database.AuraDatabase
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaMetadataExtractor
import com.example.media.MediaStoreVideoDataSource
import com.example.player.AuraHeaderAwareHttpDataSourceFactory
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.AuraStreamHeaderRegistry
import com.example.player.ChannelFeed
import com.example.player.ChannelFeedStore
import com.example.player.ChannelResolutionOutcome
import com.example.player.ChannelStreamResolver
import com.example.player.ChannelVideoItem
import com.example.player.DecoderMode
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.NetworkStreamResolver
import com.example.player.NetworkStreamUrlValidator
import com.example.player.PlaybackErrorClassifier
import com.example.player.PlayerModule
import com.example.player.ResolvedNetworkStream
import com.example.player.StreamProtocol
import com.example.player.StreamUrlValidationResult
import com.example.player.TrackInspector
import com.example.player.YouTubeChannelExtractor
import com.example.player.YouTubeStreamResolver
import com.example.player.YouTubeUrlParser
import com.example.ui.player.PlayerViewModel
import com.example.ui.stream.NetworkStreamViewModel
import org.json.JSONArray
import org.json.JSONObject
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkStreamingEngineTest {

  private lateinit var context: Context
  private lateinit var database: AuraDatabase
  private lateinit var repository: VideoRepositoryImpl
  private lateinit var playerManager: AuraPlayerManager

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    database =
      Room.inMemoryDatabaseBuilder(context, AuraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val errorHandler = ErrorHandler()
    repository =
      VideoRepositoryImpl(
        videoDao = database.videoDao(),
        playbackHistoryDao = database.playbackHistoryDao(),
        favoriteDao = database.favoriteDao(),
        resumePositionDao = database.resumePositionDao(),
        metadataExtractor = MediaMetadataExtractor(context, Dispatchers.Unconfined),
        mediaStoreDataSource = MediaStoreVideoDataSource(context, Dispatchers.Unconfined),
        errorHandler = errorHandler,
        ioDispatcher = Dispatchers.Unconfined,
      )
    val codecSelector = AuraMediaCodecSelector()
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    playerManager = AuraPlayerManager(factory, codecSelector, errorHandler)
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
    database.close()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun `NetworkStreamUrlValidator classifies HTTP HTTPS HLS and DASH and rejects unsupported schemes`() {
    val hls = NetworkStreamUrlValidator.validate("https://cdn.example.com/live/master.m3u8?token=abc")
    assertTrue(hls is StreamUrlValidationResult.Valid)
    hls as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.HLS, hls.protocol)
    assertEquals(MimeTypes.APPLICATION_M3U8, hls.protocol.media3MimeType)
    assertTrue(hls.protocol.supportsAdaptiveBitrate)
    assertFalse(hls.isCleartextHttp)

    val dash = NetworkStreamUrlValidator.validate("https://cdn.example.com/vod/manifest.mpd")
    assertTrue(dash is StreamUrlValidationResult.Valid)
    dash as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.DASH, dash.protocol)
    assertEquals(MimeTypes.APPLICATION_MPD, dash.protocol.media3MimeType)
    assertTrue(dash.protocol.supportsAdaptiveBitrate)

    val httpMp4 = NetworkStreamUrlValidator.validate("http://192.168.1.25:8080/media/movie.mp4")
    assertTrue(httpMp4 is StreamUrlValidationResult.Valid)
    httpMp4 as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.HTTP_PROGRESSIVE, httpMp4.protocol)
    assertNull(httpMp4.protocol.media3MimeType)
    assertFalse(httpMp4.protocol.supportsAdaptiveBitrate)
    assertTrue(httpMp4.isCleartextHttp)

    val httpsWebm = NetworkStreamUrlValidator.validate("https://media.example.org/trailer.webm")
    assertTrue(httpsWebm is StreamUrlValidationResult.Valid)
    assertEquals(StreamProtocol.HTTPS_PROGRESSIVE, (httpsWebm as StreamUrlValidationResult.Valid).protocol)
    assertEquals("video/webm", httpsWebm.inferredContainerMime)

    assertTrue(NetworkStreamUrlValidator.validate("") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/has space.mp4") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("ftp://example.com/video.mp4") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("rtmp://live.example.com/app/key") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/document.pdf") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/poster.jpg") is StreamUrlValidationResult.Invalid)
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/index.html") is StreamUrlValidationResult.Valid)

    assertEquals("HLS", NetworkStreamUrlValidator.detectProtocolBadge("https://a.test/out.m3u8"))
    assertEquals("DASH", NetworkStreamUrlValidator.detectProtocolBadge("https://a.test/out.mpd"))
    assertEquals("HTTP", NetworkStreamUrlValidator.detectProtocolBadge("http://a.test/clip"))
    assertEquals("HTTPS", NetworkStreamUrlValidator.detectProtocolBadge("https://a.test/clip"))
  }

  @Test
  fun `PlaybackErrorClassifier diagnoses HTTP statuses connection losses and DRM restrictions honestly`() {
    val dataSpec = DataSpec.Builder().setUri(Uri.parse("https://cdn.example.com/stream.m3u8")).build()

    val notFoundCause =
      HttpDataSource.InvalidResponseCodeException(404, "Not Found", null, emptyMap(), dataSpec, ByteArray(0))
    val notFoundErr =
      PlaybackException("404", notFoundCause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    val notFoundDiag = PlaybackErrorClassifier.classify(notFoundErr, null, false, true)
    assertEquals("HTTP 404 Error", notFoundDiag.title)
    assertFalse(notFoundDiag.appError.isRetryable)

    val serverBusyCause =
      HttpDataSource.InvalidResponseCodeException(503, "Unavailable", null, emptyMap(), dataSpec, ByteArray(0))
    val serverBusyErr =
      PlaybackException("503", serverBusyCause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    val serverBusyDiag = PlaybackErrorClassifier.classify(serverBusyErr, null, false, true)
    assertEquals("HTTP 503 Error", serverBusyDiag.title)
    assertTrue(serverBusyDiag.appError.isRetryable)

    val connFailed =
      PlaybackException("No network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
    val connDiag = PlaybackErrorClassifier.classify(connFailed, null, false, true)
    assertEquals("Connection Failed", connDiag.title)
    assertTrue(connDiag.appError.isRetryable)

    val timeoutErr =
      PlaybackException("Timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
    val timeoutDiag = PlaybackErrorClassifier.classify(timeoutErr, null, false, true)
    assertEquals("Connection Timed Out", timeoutDiag.title)
    assertTrue(timeoutDiag.appError.isRetryable)

    val drmErr =
      PlaybackException("License denied", null, PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED)
    val drmDiag = PlaybackErrorClassifier.classify(drmErr, null, false, true)
    assertEquals("DRM / Access Restricted", drmDiag.title)
    assertFalse(drmDiag.appError.isRetryable)
    assertTrue(drmDiag.appError.message.contains("cannot bypass", ignoreCase = true))
  }

  @Test
  fun `TrackInspector extracts and sorts adaptive video qualities from Media3 Tracks`() {
    val f480 =
      Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(854)
        .setHeight(480)
        .setAverageBitrate(900_000)
        .build()
    val f1080 =
      Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(1920)
        .setHeight(1080)
        .setAverageBitrate(4_500_000)
        .setFrameRate(60f)
        .build()
    val f720 =
      Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H265)
        .setWidth(1280)
        .setHeight(720)
        .setAverageBitrate(2_200_000)
        .build()

    val videoGroup =
      Tracks.Group(
        TrackGroup("abr", f480, f1080, f720),
        true,
        intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_HANDLED),
        booleanArrayOf(false, true, false),
      )

    val qualities = TrackInspector.extractVideoQualities(Tracks(listOf(videoGroup)))
    assertEquals(3, qualities.size)
    assertEquals(1080, qualities[0].height)
    assertTrue(qualities[0].isSelected)
    assertTrue(qualities[0].qualityLabel.contains("4.5 Mbps"))
    assertTrue(qualities[0].qualityLabel.contains("60fps"))
    assertEquals(720, qualities[1].height)
    assertEquals(480, qualities[2].height)
  }

  @Test
  fun `AuraPlayerManager assigns HLS and DASH MIME types for streaming MediaItems and sets protocol badge`() {
    val hlsItem =
      VideoItem(
        id = "hls1",
        uri = "https://cdn.example.com/channel/master.m3u8?exp=123",
        title = "Live Stream",
        folderName = "cdn.example.com",
        durationMs = 0L,
        width = 0,
        height = 0,
        sizeBytes = 0L,
        mimeType = MimeTypes.APPLICATION_M3U8,
        sourceType = VideoSourceType.NETWORK_STREAM,
        dateAddedMs = 100L,
      )
    val dashItem =
      VideoItem(
        id = "dash1",
        uri = "https://cdn.example.com/movie/manifest.mpd",
        title = "DASH Movie",
        folderName = "cdn.example.com",
        durationMs = 0L,
        width = 0,
        height = 0,
        sizeBytes = 0L,
        mimeType = MimeTypes.APPLICATION_MPD,
        sourceType = VideoSourceType.NETWORK_STREAM,
        dateAddedMs = 200L,
      )
    val mp4Item =
      VideoItem(
        id = "mp41",
        uri = "http://10.0.0.5/clip.mp4",
        title = "Progressive MP4",
        folderName = "10.0.0.5",
        durationMs = 0L,
        width = 0,
        height = 0,
        sizeBytes = 0L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.NETWORK_STREAM,
        dateAddedMs = 300L,
      )

    val mediaItems = playerManager.buildMediaItems(listOf(hlsItem, dashItem, mp4Item))
    assertEquals(MimeTypes.APPLICATION_M3U8, mediaItems[0].localConfiguration?.mimeType)
    assertEquals(MimeTypes.APPLICATION_MPD, mediaItems[1].localConfiguration?.mimeType)
    assertNull(mediaItems[2].localConfiguration?.mimeType)

    playerManager.playQueue(
      videos = listOf(hlsItem, dashItem),
      startIndex = 0,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertEquals("HLS", playerManager.state.value.streamProtocolBadge)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `VideoRepository and NetworkStreamViewModel persist validate and order recently played streams`() =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
      try {
        val addedDash =
          (repository.addNetworkStream("https://media.example.org/dash/manifest.mpd", "DASH Stream")
              as AppResult.Success)
            .data
        val addedHls =
          (repository.addNetworkStream("https://media.example.org/hls/live.m3u8", "HLS Stream")
              as AppResult.Success)
            .data

        // Simulate playback progress on DASH stream so it rises above HLS in recently played order
        repository.updatePlaybackProgress(addedDash.id, 12_000L, 120_000L)

        val viewModel = NetworkStreamViewModel(repository)
        val collectJob = launch(Dispatchers.Unconfined) { viewModel.uiState.collect() }

        // Wait for Room's initial emission through combine() before testing draft state updates
        withTimeout(3_000L) { viewModel.uiState.first { it.recentStreams.size == 2 } }

        viewModel.onUrlChanged("rtmp://unsupported.test/live")
        var playedId: String? = null
        viewModel.submitAndPlay { playedId = it }
        assertNull(playedId)
        val invalidState = withTimeout(3_000L) { viewModel.uiState.first { it.inlineError != null } }
        assertTrue(invalidState.inlineError?.contains("Unsupported protocol") == true)

        viewModel.onUrlChanged("http://nas.local/movies/feature.mp4")
        viewModel.onTitleChanged("NAS Feature")
        viewModel.submitAndPlay { playedId = it }

        val readyState =
          withTimeout(3_000L) {
            viewModel.uiState.first { it.recentStreams.size == 3 && !it.isSubmitting }
          }
        assertTrue(playedId != null)
        val recent = readyState.recentStreams
        assertEquals(3, recent.size)
        assertEquals(addedDash.id, recent.first().id)
        assertEquals(addedHls.id, recent[2].id)
        assertTrue(readyState.useSoftwareDecoder)

        viewModel.onUseSoftwareDecoderChanged(false)
        val swOffState = withTimeout(3_000L) { viewModel.uiState.first { !it.useSoftwareDecoder } }
        assertFalse(swOffState.useSoftwareDecoder)

        collectJob.cancel()
      } finally {
        Dispatchers.resetMain()
      }
    }

  @Test
  fun `NetworkStreamUrlValidator accepts dynamic php query, scheme-less, and extra video container URLs`() {
    val phpStream =
      NetworkStreamUrlValidator.validate("https://cdn.example.com/stream.php?id=942&token=abc")
    assertTrue(phpStream is StreamUrlValidationResult.Valid)
    assertEquals(
      StreamProtocol.HTTPS_PROGRESSIVE,
      (phpStream as StreamUrlValidationResult.Valid).protocol,
    )

    val hlsQuery = NetworkStreamUrlValidator.validate("https://cdn.example.com/play?format=m3u8")
    assertTrue(hlsQuery is StreamUrlValidationResult.Valid)
    assertEquals(StreamProtocol.HLS, (hlsQuery as StreamUrlValidationResult.Valid).protocol)

    val schemeLessDomain = NetworkStreamUrlValidator.validate("media.example.org/movie.mkv")
    assertTrue(schemeLessDomain is StreamUrlValidationResult.Valid)
    schemeLessDomain as StreamUrlValidationResult.Valid
    assertEquals("https://media.example.org/movie.mkv", schemeLessDomain.normalizedUrl)
    assertEquals("video/x-matroska", schemeLessDomain.inferredContainerMime)

    val schemeLessLan = NetworkStreamUrlValidator.validate("192.168.1.50:8080/live.flv")
    assertTrue(schemeLessLan is StreamUrlValidationResult.Valid)
    schemeLessLan as StreamUrlValidationResult.Valid
    assertEquals("http://192.168.1.50:8080/live.flv", schemeLessLan.normalizedUrl)
    assertEquals("video/x-flv", schemeLessLan.inferredContainerMime)
  }

  @Test
  fun `NetworkStreamResolver detects redirects, EXTM3U HLS manifests, and HTML video embeds via local HTTP server`() =
    runBlocking {
      val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val acceptThread =
        thread(start = true, isDaemon = true) {
          while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching {
              socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val headerLine = reader.readLine() ?: break
                  if (headerLine.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = s.getOutputStream()
                when {
                  path.startsWith("/redirect") -> {
                    val resp =
                      "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/extm3u\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    out.write(resp.toByteArray())
                  }
                  path.startsWith("/extm3u") -> {
                    val body = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10.0,\nseg0.ts\n"
                    val resp =
                      "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    out.write(resp.toByteArray())
                  }
                  path.startsWith("/page") -> {
                    val body =
                      "<html><body><video src=\"http://127.0.0.1:$port/direct.mp4\"></video></body></html>"
                    val resp =
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    out.write(resp.toByteArray())
                  }
                  else -> {
                    val resp =
                      "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    out.write(resp.toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val redirectedHls = NetworkStreamResolver.resolve("http://127.0.0.1:$port/redirect?id=7")
        assertEquals("http://127.0.0.1:$port/extm3u", redirectedHls.resolvedUrl)
        assertEquals(MimeTypes.APPLICATION_M3U8, redirectedHls.media3MimeType)

        val htmlWrapped = NetworkStreamResolver.resolve("http://127.0.0.1:$port/page")
        assertEquals("http://127.0.0.1:$port/direct.mp4", htmlWrapped.resolvedUrl)
        assertNull(htmlWrapped.media3MimeType)
      } finally {
        server.close()
        acceptThread.join(1_000L)
      }
    }

  @Test
  fun `AuraPlayerManager plays NetworkStream in SW decoder mode and applies resolved stream overrides`() {
    val dynamicItem =
      VideoItem(
        id = "dyn-1",
        uri = "https://cdn.example.com/watch?v=123",
        title = "Extensionless Stream",
        folderName = "cdn.example.com",
        durationMs = 0L,
        width = 0,
        height = 0,
        sizeBytes = 0L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.NETWORK_STREAM,
        dateAddedMs = 500L,
      )

    val resolvedOverride =
      ResolvedNetworkStream(
        originalUrl = dynamicItem.uri,
        resolvedUrl = "https://edge.example.com/live/playlist",
        media3MimeType = MimeTypes.APPLICATION_M3U8,
        containerMimeType = MimeTypes.APPLICATION_M3U8,
      )

    playerManager.playQueue(
      videos = listOf(dynamicItem),
      startIndex = 0,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
      preferSoftwareDecoder = true,
      streamOverrides = mapOf(dynamicItem.id to resolvedOverride),
    )

    assertTrue(playerManager.isPreferringSoftwareDecoder())
    assertEquals(DecoderMode.SOFTWARE_FALLBACK, playerManager.state.value.decoderMode)
    assertFalse(playerManager.state.value.isHardwareDecoder)
    assertEquals("HLS", playerManager.state.value.streamProtocolBadge)

    val mediaItem = playerManager.buildMediaItems(listOf(dynamicItem)).single()
    assertEquals("https://edge.example.com/live/playlist", mediaItem.localConfiguration?.uri.toString())
    assertEquals(MimeTypes.APPLICATION_M3U8, mediaItem.localConfiguration?.mimeType)
  }

  @Test
  fun `YouTubeUrlParser parses all YouTube URL formats timestamps and playlists`() {
    val watch = YouTubeUrlParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1m30s")
    assertNotNull(watch)
    assertEquals("dQw4w9WgXcQ", watch?.videoId)
    assertEquals(90L, watch?.startSeconds)
    assertTrue(watch?.embedUrl?.contains("origin=https%3A%2F%2Fwww.youtube.com") == true)

    val shortLink = YouTubeUrlParser.parse("https://youtu.be/M7lc1UVf-VE?t=45")
    assertEquals("M7lc1UVf-VE", shortLink?.videoId)
    assertEquals(45L, shortLink?.startSeconds)

    val shorts = YouTubeUrlParser.parse("https://www.youtube.com/shorts/abcDEF12345")
    assertEquals("abcDEF12345", shorts?.videoId)

    val live = YouTubeUrlParser.parse("https://m.youtube.com/live/LiveId_9988")
    assertEquals("LiveId_9988", live?.videoId)

    val music = YouTubeUrlParser.parse("https://music.youtube.com/watch?v=Music123456&list=PLxyz99")
    assertEquals("Music123456", music?.videoId)
    assertEquals("PLxyz99", music?.playlistId)

    val nocookie = YouTubeUrlParser.parse("https://www.youtube-nocookie.com/embed/EmbedId_123?start=15")
    assertEquals("EmbedId_123", nocookie?.videoId)
    assertEquals(15L, nocookie?.startSeconds)

    val schemeLess = YouTubeUrlParser.parse("youtube.com/watch?v=SchemeLess1")
    assertEquals("SchemeLess1", schemeLess?.videoId)

    val attribution =
      YouTubeUrlParser.parse("https://www.youtube.com/attribution_link?u=%2Fwatch%3Fv%3DAttribId999")
    assertEquals("AttribId999", attribution?.videoId)

    val studio = YouTubeUrlParser.parse("https://studio.youtube.com/video/StudioVid12/edit")
    assertEquals("StudioVid12", studio?.videoId)

    val withPipes = YouTubeUrlParser.parse("https://www.youtube.com/watch?v=PipeVid1234&ab_channel=A|B")
    assertEquals("PipeVid1234", withPipes?.videoId)

    assertNull(YouTubeUrlParser.parse("https://www.youtube.com/@SomeChannel"))
    assertNull(YouTubeUrlParser.parse("https://vimeo.com/12345678"))
    assertNull(YouTubeUrlParser.parse(""))

    val html = YouTubeUrlParser.buildIFramePlayerHtml(watch!!)
    assertTrue(html.contains("https://www.youtube.com/iframe_api"))
    assertTrue(html.contains("AuraYouTubeBridge"))
    assertTrue(html.contains("enablejsapi=1"))

    val resumed = YouTubeUrlParser.withStartSeconds(watch, 125L)
    assertEquals(125L, resumed.startSeconds)
    assertTrue(resumed.embedUrl.contains("start=125"))
    assertTrue(resumed.mobileWatchUrl.contains("t=125s"))
  }

  @Test
  fun `NetworkStreamUrlValidator and MediaMetadataExtractor classify YouTube links cleanly`() {
    val validation = NetworkStreamUrlValidator.validate("youtu.be/dQw4w9WgXcQ?t=12")
    assertTrue(validation is StreamUrlValidationResult.Valid)
    validation as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.YOUTUBE, validation.protocol)
    assertEquals("video/youtube", validation.inferredContainerMime)
    assertEquals("YouTube (dQw4w9WgXcQ)", validation.suggestedTitle)
    assertEquals("YouTube", NetworkStreamUrlValidator.detectProtocolBadge(validation.normalizedUrl))

    val extractor = MediaMetadataExtractor(context, Dispatchers.Unconfined)
    val item = extractor.createNetworkStreamItem("https://www.youtube.com/shorts/ShortVid123", null)
    assertEquals("video/youtube", item.mimeType)
    assertEquals("YouTube", item.folderName)
    assertEquals("YouTube (ShortVid123)", item.title)
  }

  @Test
  fun `AuraStreamHeaderRegistry matches exact URLs and adaptive YouTube hosts without affecting regular HTTP`() {
    AuraStreamHeaderRegistry.clear()
    try {
      val headers = mapOf("User-Agent" to "com.google.ios.youtube/19.45.4", "Origin" to "https://www.youtube.com")
      AuraStreamHeaderRegistry.registerStreamHeaders(
        urls = listOf("https://rr1---sn-abc.googlevideo.com/videoplayback?id=1"),
        headers = headers,
      )

      // Subdomain adaptive segments inherit exact client headers
      val segmentHeaders =
        AuraStreamHeaderRegistry.headersForUri("https://rr5---sn-xyz.googlevideo.com/videoplayback?id=2")
      assertEquals("com.google.ios.youtube/19.45.4", segmentHeaders["User-Agent"])

      // Regular HTTP stream URLs remain clean
      assertTrue(AuraStreamHeaderRegistry.headersForUri("https://cdn.example.com/movie.mp4").isEmpty())
    } finally {
      AuraStreamHeaderRegistry.clear()
    }
  }

  @Test
  fun `YouTubeStreamResolver parses adaptive pairs, HLS manifests, captions, and skips unreachable 403 URLs`() {
    val playerJson =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().apply { put("status", "OK") })
        put(
          "videoDetails",
          JSONObject().apply {
            put("title", "Aura Native Stream Test")
            put("author", "Aura Creator")
            put("lengthSeconds", "185")
            put("isLiveContent", false)
          },
        )
        put(
          "streamingData",
          JSONObject().apply {
            put("hlsManifestUrl", "https://manifest.googlevideo.com/api/manifest/hls_variant/master.m3u8")
            put(
              "formats",
              JSONArray().apply {
                put(
                  JSONObject().apply {
                    put("itag", 18)
                    put("url", "https://rr1.googlevideo.com/progressive360.mp4")
                    put("mimeType", "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"")
                    put("width", 640)
                    put("height", 360)
                    put("bitrate", 650000)
                    put("audioChannels", 2)
                  },
                )
              },
            )
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject().apply {
                    put("itag", 137)
                    put("url", "https://rr1.googlevideo.com/video1080.mp4")
                    put("mimeType", "video/mp4; codecs=\"avc1.640028\"")
                    put("width", 1920)
                    put("height", 1080)
                    put("bitrate", 3200000)
                  },
                )
                put(
                  JSONObject().apply {
                    put("itag", 140)
                    put("url", "https://rr1.googlevideo.com/audio128.m4a")
                    put("mimeType", "audio/mp4; codecs=\"mp4a.40.2\"")
                    put("bitrate", 128000)
                    put("audioChannels", 2)
                  },
                )
              },
            )
          },
        )
        put(
          "captions",
          JSONObject().apply {
            put(
              "playerCaptionsTracklistRenderer",
              JSONObject().apply {
                put(
                  "captionTracks",
                  JSONArray().apply {
                    put(
                      JSONObject().apply {
                        put("baseUrl", "https://www.youtube.com/api/timedtext?v=Test123&lang=en")
                        put("languageCode", "en")
                        put("name", JSONObject().apply { put("simpleText", "English") })
                      },
                    )
                  },
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("Test123", playerJson)
    assertEquals("Aura Native Stream Test", parsed.title)
    assertEquals("Aura Creator", parsed.author)
    assertEquals(185_000L, parsed.durationMs)
    assertFalse(parsed.isLive)
    assertEquals(1, parsed.captionTracks.size)
    assertEquals(MimeTypes.TEXT_VTT, parsed.captionTracks[0].mimeType)
    assertTrue(parsed.captionTracks[0].subtitleUri.contains("fmt=vtt"))

    // Simulator rejects HLS manifest (e.g. 403), accepts 1080p adaptive video + AAC audio pair
    val headers = mapOf("User-Agent" to "YouTubeTestClient/1.0")
    val picked =
      YouTubeStreamResolver.pickFirstReachableStream(
        originalUrl = "https://youtube.com/watch?v=Test123",
        parsed = parsed,
        headers = headers,
      ) { url, _, _ ->
        !url.contains("hls_variant")
      }

    assertNotNull(picked)
    assertEquals("https://rr1.googlevideo.com/video1080.mp4", picked?.resolvedUrl)
    assertEquals("https://rr1.googlevideo.com/audio128.m4a", picked?.companionAudioUrl)
    assertEquals(185_000L, picked?.resolvedDurationMs)
    assertEquals("YouTubeTestClient/1.0", picked?.requestHeaders?.get("User-Agent"))
    // Also collects progressive fallback candidate so ExoPlayer can fail over automatically
    assertEquals(1, picked?.fallbackStreams?.size)
    assertEquals("https://rr1.googlevideo.com/progressive360.mp4", picked?.fallbackStreams?.first()?.resolvedUrl)
  }

  @Test
  fun `YouTubeStreamResolver prefers SW-friendly H264 and VP9 codecs over AV1 and keeps fallbackStreams`() {
    val codecOrderJson =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().apply { put("status", "OK") })
        put(
          "videoDetails",
          JSONObject().apply {
            put("title", "SW Codec Priority")
            put("lengthSeconds", "60")
          },
        )
        put(
          "streamingData",
          JSONObject().apply {
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject().apply {
                    put("itag", 399)
                    put("url", "https://rr1.googlevideo.com/video1080_av1.mp4")
                    put("mimeType", "video/mp4; codecs=\"av01.0.08M.08\"")
                    put("width", 1920)
                    put("height", 1080)
                    put("bitrate", 2500000)
                  },
                )
                put(
                  JSONObject().apply {
                    put("itag", 248)
                    put("url", "https://rr1.googlevideo.com/video1080_vp9.webm")
                    put("mimeType", "video/webm; codecs=\"vp9\"")
                    put("width", 1920)
                    put("height", 1080)
                    put("bitrate", 2400000)
                  },
                )
                put(
                  JSONObject().apply {
                    put("itag", 140)
                    put("url", "https://rr1.googlevideo.com/audio_default.m4a")
                    put("mimeType", "audio/mp4; codecs=\"mp4a.40.2\"")
                    put("bitrate", 128000)
                    put("audioChannels", 2)
                  },
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("SwTest1", codecOrderJson)
    val resolved =
      YouTubeStreamResolver.pickFirstReachableStream(
        originalUrl = "https://youtube.com/watch?v=SwTest1",
        parsed = parsed,
        headers = emptyMap(),
      ) { _, _, _ -> true }

    assertNotNull(resolved)
    assertEquals("https://rr1.googlevideo.com/video1080_vp9.webm", resolved?.resolvedUrl)
    assertEquals("https://rr1.googlevideo.com/video1080_av1.mp4", resolved?.fallbackStreams?.first()?.resolvedUrl)
  }

  private suspend fun awaitPlayerUiState(
    vm: PlayerViewModel,
    predicate: (com.example.ui.player.PlayerUiState) -> Boolean,
  ): com.example.ui.player.PlayerUiState {
    val deadlineMs = System.currentTimeMillis() + 5_000L
    while (System.currentTimeMillis() < deadlineMs) {
      shadowOf(Looper.getMainLooper()).idle()
      val snapshot = vm.uiState.value
      if (predicate(snapshot)) return snapshot
      kotlinx.coroutines.delay(25L)
    }
    shadowOf(Looper.getMainLooper()).idle()
    return vm.uiState.value
  }

  @Test
  fun `PlayerViewModel loads YouTube stream into native ExoPlayer with SW decoder identically to HTTP URLs`() =
    runBlocking {
      try {
        val youtubeVideo =
          VideoItem(
            id = "yt_vid_1",
            uri = "https://www.youtube.com/watch?v=M7lc1UVf-VE&t=20s",
            title = "YouTube (M7lc1UVf-VE)",
            folderName = "YouTube",
            durationMs = 0L,
            width = 0,
            height = 0,
            sizeBytes = 0L,
            mimeType = "video/youtube",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 999L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = youtubeVideo.id,
            uri = youtubeVideo.uri,
            title = youtubeVideo.title,
            folderName = youtubeVideo.folderName,
            durationMs = youtubeVideo.durationMs,
            width = youtubeVideo.width,
            height = youtubeVideo.height,
            sizeBytes = youtubeVideo.sizeBytes,
            mimeType = youtubeVideo.mimeType,
            sourceType = youtubeVideo.sourceType.name,
            dateAddedMs = youtubeVideo.dateAddedMs,
          )
        )

        NetworkStreamResolver.resolverOverrideForTest = { originalUrl ->
          ResolvedNetworkStream(
            originalUrl = originalUrl,
            resolvedUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/master.m3u8",
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
            requestHeaders = mapOf("User-Agent" to "com.google.ios.youtube/19.45.4"),
            resolvedTitle = "YouTube Native ExoPlayer Title",
            resolvedAuthor = "Google Developers",
            resolvedDurationMs = 240_000L,
            subtitleTracks =
              listOf(
                com.example.domain.model.ExternalSubtitleAttachment(
                  videoId = youtubeVideo.id,
                  subtitleUri = "https://www.youtube.com/api/timedtext?v=M7lc1UVf-VE&fmt=vtt",
                  displayName = "English (YouTube CC)",
                  mimeType = MimeTypes.TEXT_VTT,
                  language = "en",
                  isAutoDiscovered = true,
                )
              ),
          )
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val settingsRepo = FakeStreamSettingsRepository()
        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = settingsRepo,
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(youtubeVideo.id, playlistId = null, forceSoftwareDecoder = true)
        val loaded =
          awaitPlayerUiState(vm) {
            !it.isLoadingSource && it.playback.currentVideo?.id == youtubeVideo.id
          }

        // Plays inside native ExoPlayer (not WebView), with SW decoder and resolved metadata
        assertNull(loaded.youTubePlayback)
        assertNull(loaded.playback.playerError)
        assertEquals("YouTube Native ExoPlayer Title", loaded.playback.currentVideo?.title)
        assertEquals("YouTube • Google Developers", loaded.playback.currentVideo?.folderName)
        assertEquals(240_000L, loaded.playback.durationMs)
        assertEquals(20_000L, loaded.playback.currentPositionMs)
        assertEquals(DecoderMode.SOFTWARE_FALLBACK, loaded.playback.decoderMode)
        assertEquals("YouTube • HLS", loaded.playback.streamProtocolBadge)
        assertEquals(1, loaded.playback.externalSubtitles.size)
        assertEquals(
          "com.google.ios.youtube/19.45.4",
          AuraStreamHeaderRegistry.headersForUri("https://rr2.googlevideo.com/seg.ts")["User-Agent"],
        )

        // Manual fallback remains available if user explicitly triggers it
        vm.openYouTubeWebFallback()
        val fallbackState = awaitPlayerUiState(vm) { it.youTubePlayback != null }
        assertTrue(fallbackState.youTubePlayback?.fallbackToMobileWeb == true)

        vm.onLeavePlayer(preservePlayer = false)
        val cleared = awaitPlayerUiState(vm) { it.youTubePlayback == null }
        assertNull(cleared.youTubePlayback)
      } finally {
        NetworkStreamResolver.resolverOverrideForTest = null
        AuraStreamHeaderRegistry.clear()
      }
    }

  @Test
  fun `PlayerViewModel surfaces resolution error without forcing WebView when YouTube extraction fails`() =
    runBlocking {
      try {
        val restrictedYt =
          VideoItem(
            id = "yt_vid_err",
            uri = "https://www.youtube.com/watch?v=PrivateVid1",
            title = "YouTube (PrivateVid1)",
            folderName = "YouTube",
            durationMs = 0L,
            width = 0,
            height = 0,
            sizeBytes = 0L,
            mimeType = "video/youtube",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1000L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = restrictedYt.id,
            uri = restrictedYt.uri,
            title = restrictedYt.title,
            folderName = restrictedYt.folderName,
            durationMs = restrictedYt.durationMs,
            width = restrictedYt.width,
            height = restrictedYt.height,
            sizeBytes = restrictedYt.sizeBytes,
            mimeType = restrictedYt.mimeType,
            sourceType = restrictedYt.sourceType.name,
            dateAddedMs = restrictedYt.dateAddedMs,
          )
        )

        NetworkStreamResolver.resolverOverrideForTest = { originalUrl ->
          ResolvedNetworkStream(
            originalUrl = originalUrl,
            resolvedUrl = originalUrl,
            media3MimeType = null,
            containerMimeType = "video/youtube",
            resolutionError = "This video is private or unavailable.",
          )
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = FakeStreamSettingsRepository(),
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(restrictedYt.id, playlistId = null)
        val failed =
          awaitPlayerUiState(vm) {
            !it.isLoadingSource && it.playback.playerError != null
          }

        assertNull(failed.youTubePlayback)
        assertEquals("YouTube Stream Unavailable", failed.playback.errorTitle)
        assertEquals("This video is private or unavailable.", failed.playback.playerError?.message)
      } finally {
        NetworkStreamResolver.resolverOverrideForTest = null
      }
    }

  @Test
  fun `YouTubeStreamResolver deep probe rejects HLS 200 manifests whose segments 403 and rejects HTML 200`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val requestLine = reader.readLine().orEmpty()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
              }
              val path = requestLine.split(" ").getOrNull(1).orEmpty()
              val out = s.getOutputStream()
              when (path) {
                "/master-403.m3u8" -> {
                  val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n/variant-403.m3u8\n"
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
                "/variant-403.m3u8" -> {
                  val body = "#EXTM3U\n#EXTINF:5.0,\n/seg-403.ts\n"
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
                "/seg-403.ts" -> {
                  out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
                "/master-ok.m3u8" -> {
                  val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n/variant-ok.m3u8\n"
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
                "/variant-ok.m3u8" -> {
                  val body = "#EXTM3U\n#EXTINF:5.0,\n/seg-ok.ts\n"
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
                "/seg-ok.ts" -> {
                  val bytes = ByteArray(188) { 0x47.toByte() }
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                  out.write(bytes)
                }
                "/html-200.mp4" -> {
                  val body = "<!doctype html><html><body>Access Denied</body></html>"
                  out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
                else -> {
                  out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
              }
              out.flush()
            }
          }
        }
      }

    try {
      assertFalse(
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/master-403.m3u8",
          headers = emptyMap(),
          isManifest = true,
        )
      )
      assertTrue(
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/master-ok.m3u8",
          headers = emptyMap(),
          isManifest = true,
        )
      )
      assertFalse(
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/html-200.mp4",
          headers = emptyMap(),
          isManifest = false,
        )
      )
    } finally {
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `YouTubeStreamResolver honors skipUrls and PlaybackErrorClassifier makes YouTube 403 retryable`() {
    val playerJson =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().apply { put("status", "OK") })
        put("videoDetails", JSONObject().apply { put("title", "Skip Test"); put("lengthSeconds", "90") })
        put(
          "streamingData",
          JSONObject().apply {
            put("hlsManifestUrl", "https://manifest.googlevideo.com/api/manifest/hls_variant/master.m3u8")
            put(
              "formats",
              JSONArray().apply {
                put(
                  JSONObject().apply {
                    put("itag", 18)
                    put("url", "https://rr2.googlevideo.com/working360.mp4")
                    put("mimeType", "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"")
                    put("width", 640)
                    put("height", 360)
                    put("bitrate", 650000)
                    put("audioChannels", 2)
                  },
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("SkipId1", playerJson)
    val picked =
      YouTubeStreamResolver.pickFirstReachableStream(
        originalUrl = "https://youtube.com/watch?v=SkipId1",
        parsed = parsed,
        headers = emptyMap(),
        skipUrls = setOf("https://manifest.googlevideo.com/api/manifest/hls_variant/master.m3u8"),
      ) { _, _, _ -> true }

    assertNotNull(picked)
    assertEquals("https://rr2.googlevideo.com/working360.mp4", picked?.resolvedUrl)

    val dataSpec = DataSpec.Builder().setUri(Uri.parse("https://rr1.googlevideo.com/videoplayback")).build()
    val err403 =
      PlaybackException(
        "403",
        HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0)),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
      )
    val nonYt403 = PlaybackErrorClassifier.classify(err403, null, false, true, isYouTubeStream = false)
    assertFalse(nonYt403.appError.isRetryable)

    val yt403 = PlaybackErrorClassifier.classify(err403, null, false, true, isYouTubeStream = true)
    assertTrue(yt403.appError.isRetryable)
  }

  @Test
  fun `PlayerViewModel automatically re-resolves YouTube stream via proxy fallback on HTTP 403 in SW mode`() =
    runBlocking {
      try {
        val youtubeVideo =
          VideoItem(
            id = "yt_403_recover",
            uri = "https://www.youtube.com/watch?v=Recover403",
            title = "YouTube (Recover403)",
            folderName = "YouTube",
            durationMs = 0L,
            width = 0,
            height = 0,
            sizeBytes = 0L,
            mimeType = "video/youtube",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1100L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = youtubeVideo.id,
            uri = youtubeVideo.uri,
            title = youtubeVideo.title,
            folderName = youtubeVideo.folderName,
            durationMs = youtubeVideo.durationMs,
            width = youtubeVideo.width,
            height = youtubeVideo.height,
            sizeBytes = youtubeVideo.sizeBytes,
            mimeType = youtubeVideo.mimeType,
            sourceType = youtubeVideo.sourceType.name,
            dateAddedMs = youtubeVideo.dateAddedMs,
          )
        )

        val badUrl = "https://rr1.googlevideo.com/forbidden.mp4"
        val goodUrl = "https://piped.example.org/recovered.m3u8"
        var capturedSkipUrls: Set<String> = emptySet()
        var capturedPreferProxy = false

        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = { originalUrl, skipUrls, preferProxy ->
          if (!preferProxy) {
            ResolvedNetworkStream(
              originalUrl = originalUrl,
              resolvedUrl = badUrl,
              media3MimeType = null,
              containerMimeType = "video/mp4",
              resolvedTitle = "Recovered YouTube Video",
            )
          } else {
            capturedSkipUrls = skipUrls
            capturedPreferProxy = preferProxy
            ResolvedNetworkStream(
              originalUrl = originalUrl,
              resolvedUrl = goodUrl,
              media3MimeType = MimeTypes.APPLICATION_M3U8,
              containerMimeType = MimeTypes.APPLICATION_M3U8,
              resolvedTitle = "Recovered YouTube Video",
            )
          }
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = FakeStreamSettingsRepository(),
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(youtubeVideo.id, playlistId = null, forceSoftwareDecoder = true)

        val initialLoaded =
          awaitPlayerUiState(vm) { state ->
            !state.isLoadingSource && state.playback.currentVideo?.id == youtubeVideo.id
          }
        assertEquals("YouTube", initialLoaded.playback.streamProtocolBadge)

        val dataSpec = DataSpec.Builder().setUri(Uri.parse(badUrl)).build()
        val err403 =
          PlaybackException(
            "403",
            HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0)),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
          )
        playerManager.dispatchPlayerErrorForTest(err403)

        val recovered =
          awaitPlayerUiState(vm) { state ->
            !state.isLoadingSource &&
              capturedPreferProxy &&
              state.playback.streamProtocolBadge == "YouTube • HLS"
          }

        assertTrue(capturedPreferProxy)
        assertTrue(badUrl in capturedSkipUrls)
        assertNull(recovered.youTubePlayback)
        assertNull(recovered.playback.playerError)
        assertEquals(DecoderMode.SOFTWARE_FALLBACK, recovered.playback.decoderMode)
        assertEquals("YouTube • HLS", recovered.playback.streamProtocolBadge)
      } finally {
        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = null
      }
    }

  @Test
  fun `NetworkStreamUrlValidator and YouTubeUrlParser extract embedded URLs from pasted share text`() {
    val ytShare =
      NetworkStreamUrlValidator.validate("Watch this clip: https://youtu.be/dQw4w9WgXcQ?t=15!")
    assertTrue(ytShare is StreamUrlValidationResult.Valid)
    ytShare as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.YOUTUBE, ytShare.protocol)
    assertEquals("dQw4w9WgXcQ", YouTubeUrlParser.parse("Check out https://youtu.be/dQw4w9WgXcQ")?.videoId)

    val hlsShare =
      NetworkStreamUrlValidator.validate("Cool live stream -> https://cdn.example.com/live.m3u8)")
    assertTrue(hlsShare is StreamUrlValidationResult.Valid)
    hlsShare as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.HLS, hlsShare.protocol)
    assertEquals("https://cdn.example.com/live.m3u8", hlsShare.normalizedUrl)

    // Genuine malformed URL starting with http/https containing whitespace remains Invalid
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/has space.mp4") is StreamUrlValidationResult.Invalid)
  }

  @Test
  fun `NetworkStreamResolver ignores 404 error HTML, strips UTF-8 BOM, and supports reversed og video`() =
    runBlocking {
      val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val acceptThread =
        thread(start = true, isDaemon = true) {
          while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching {
              socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val headerLine = reader.readLine() ?: break
                  if (headerLine.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = s.getOutputStream()
                when (path) {
                  "/error-404" -> {
                    val body =
                      "<html><body><video src=\"http://127.0.0.1:$port/fake.mp4\"></video></body></html>"
                    out.write(
                      "HTTP/1.1 404 Not Found\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        .toByteArray()
                    )
                  }
                  "/bom-hls" -> {
                    val bodyBytes = "\uFEFF#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:5.0,\nseg0.ts\n".toByteArray(Charsets.UTF_8)
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(bodyBytes)
                  }
                  "/bom-mpd" -> {
                    val bodyBytes =
                      "\uFEFF<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"><Period/></MPD>".toByteArray(Charsets.UTF_8)
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(bodyBytes)
                  }
                  "/og-reversed" -> {
                    val body =
                      "<html><head><meta content=\"http://127.0.0.1:$port/resolved.mp4\" property=\"og:video\"></head></html>"
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        .toByteArray()
                    )
                  }
                  else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val notFound = NetworkStreamResolver.resolve("http://127.0.0.1:$port/error-404")
        assertEquals("http://127.0.0.1:$port/error-404", notFound.resolvedUrl)

        val bomHls = NetworkStreamResolver.resolve("http://127.0.0.1:$port/bom-hls")
        assertEquals(MimeTypes.APPLICATION_M3U8, bomHls.media3MimeType)

        val bomMpd = NetworkStreamResolver.resolve("http://127.0.0.1:$port/bom-mpd")
        assertEquals(MimeTypes.APPLICATION_MPD, bomMpd.media3MimeType)

        val ogReversed = NetworkStreamResolver.resolve("http://127.0.0.1:$port/og-reversed")
        assertEquals("http://127.0.0.1:$port/resolved.mp4", ogReversed.resolvedUrl)
      } finally {
        server.close()
        acceptThread.join(1_000L)
      }
    }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable falls back to second HLS variant when first returns 403`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val requestLine = reader.readLine().orEmpty()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
              }
              val path = requestLine.split(" ").getOrNull(1).orEmpty()
              val out = s.getOutputStream()
              when (path) {
                "/master-multi.m3u8" -> {
                  val body =
                    "#EXTM3U\n" +
                      "#EXT-X-STREAM-INF:BANDWIDTH=2000000\n/variant-1.m3u8\n" +
                      "#EXT-X-STREAM-INF:BANDWIDTH=800000\n/variant-2.m3u8\n"
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                      .toByteArray()
                  )
                }
                "/variant-1.m3u8" -> {
                  out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
                "/variant-2.m3u8" -> {
                  val body = "#EXTM3U\n#EXTINF:5.0,\n/seg-2.ts\n"
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                      .toByteArray()
                  )
                }
                "/seg-2.ts" -> {
                  val bytes = ByteArray(188) { 0x47.toByte() }
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                  out.write(bytes)
                }
                else -> {
                  out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
              }
              out.flush()
            }
          }
        }
      }

    try {
      assertTrue(
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/master-multi.m3u8",
          headers = emptyMap(),
          isManifest = true,
        )
      )
    } finally {
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `PlayerViewModel stops spinner on resolver exception, re-resolves stale error, and forces SW on NETWORK_STREAM`() =
    runBlocking {
      try {
        val httpStream =
          VideoItem(
            id = "http_recover_1",
            uri = "https://cdn.example.com/live/stream.m3u8",
            title = "Live Test",
            folderName = "cdn.example.com",
            durationMs = 0L,
            width = 0,
            height = 0,
            sizeBytes = 0L,
            mimeType = MimeTypes.APPLICATION_M3U8,
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1200L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = httpStream.id,
            uri = httpStream.uri,
            title = httpStream.title,
            folderName = httpStream.folderName,
            durationMs = httpStream.durationMs,
            width = httpStream.width,
            height = httpStream.height,
            sizeBytes = httpStream.sizeBytes,
            mimeType = httpStream.mimeType,
            sourceType = httpStream.sourceType.name,
            dateAddedMs = httpStream.dateAddedMs,
          )
        )

        var shouldThrow = true
        NetworkStreamResolver.resolverOverrideForTest = { originalUrl ->
          if (shouldThrow) {
            throw java.io.IOException("Simulated resolver timeout")
          }
          ResolvedNetworkStream(
            originalUrl = originalUrl,
            resolvedUrl = originalUrl,
            media3MimeType = MimeTypes.APPLICATION_M3U8,
            containerMimeType = MimeTypes.APPLICATION_M3U8,
          )
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val settingsRepo = FakeStreamSettingsRepository()
        // Explicitly disable preferSoftwareDecoder in user settings to verify NETWORK_STREAM still enforces SW
        settingsRepo.setPreferSoftwareDecoder(false)

        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = settingsRepo,
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(httpStream.id, playlistId = null, forceSoftwareDecoder = false)
        val errored =
          awaitPlayerUiState(vm) {
            !it.isLoadingSource && it.playback.playerError != null
          }
        assertFalse(errored.isLoadingSource)
        assertEquals("Stream Unavailable", errored.playback.errorTitle)

        // Now resolver succeeds; re-calling loadAndPlay with same args must re-resolve instead of returning stale error
        shouldThrow = false
        vm.loadAndPlay(httpStream.id, playlistId = null, forceSoftwareDecoder = false)
        val recovered =
          awaitPlayerUiState(vm) {
            !it.isLoadingSource && it.playback.playerError == null && it.playback.currentVideo?.id == httpStream.id
          }
        assertNull(recovered.playback.playerError)
        assertEquals(DecoderMode.SOFTWARE_FALLBACK, recovered.playback.decoderMode)
        assertEquals("HLS", recovered.playback.streamProtocolBadge)
      } finally {
        NetworkStreamResolver.resolverOverrideForTest = null
      }
    }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable rejects HLS master when variant succeeds but audio playlist returns 403`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val requestLine = reader.readLine().orEmpty()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
              }
              val path = requestLine.split(" ").getOrNull(1).orEmpty()
              val out = s.getOutputStream()
              when (path) {
                "/master-audio-403.m3u8" -> {
                  val body =
                    "#EXTM3U\n" +
                      "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a1\",NAME=\"eng\",DEFAULT=YES,URI=\"/audio-403.m3u8\"\n" +
                      "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"a1\"\n/video-200.m3u8\n"
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                      .toByteArray()
                  )
                }
                "/video-200.m3u8" -> {
                  val body = "#EXTM3U\n#EXTINF:5.0,\n/video-seg.ts\n"
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                      .toByteArray()
                  )
                }
                "/video-seg.ts" -> {
                  val bytes = ByteArray(188) { 0x47.toByte() }
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                  out.write(bytes)
                }
                "/audio-403.m3u8" -> {
                  out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
                else -> {
                  out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
              }
              out.flush()
            }
          }
        }
      }

    try {
      assertFalse(
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/master-audio-403.m3u8",
          headers = emptyMap(),
          isManifest = true,
        )
      )
    } finally {
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable rejects googlevideo url when Range probe returns 403 and accepts on 206`() {
    var rangeStatusCode = 403
    val fakeClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          val isRangeRequest = req.header("Range") != null
          val code = if (isRangeRequest) rangeStatusCode else 200
          val message =
            when (code) {
              206 -> "Partial Content"
              403 -> "Forbidden"
              else -> "OK"
            }
          val bodyBytes = if (code in 200..299) ByteArray(128) { 0x01 } else ByteArray(0)
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(message)
            .header("Content-Type", "video/mp4")
            .body(bodyBytes.toResponseBody("video/mp4".toMediaType()))
            .build()
        }
        .build()

    val googleVideoUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=longvideo123&itag=18"
    assertFalse(
      YouTubeStreamResolver.verifyStreamReachable(
        url = googleVideoUrl,
        headers = emptyMap(),
        isManifest = false,
        client = fakeClient,
      )
    )

    rangeStatusCode = 206
    assertTrue(
      YouTubeStreamResolver.verifyStreamReachable(
        url = googleVideoUrl,
        headers = emptyMap(),
        isManifest = false,
        client = fakeClient,
      )
    )
  }

  @Test
  fun `YouTubeStreamResolver pickFirstReachableStream preserves progressive fallback when HLS and adaptive fill top slots`() {
    val root =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().put("status", "OK"))
        put(
          "videoDetails",
          JSONObject()
            .put("title", "Long Documentary")
            .put("author", "Aura")
            .put("lengthSeconds", "3600")
            .put("isLive", false),
        )
        put(
          "streamingData",
          JSONObject().apply {
            put("hlsManifestUrl", "https://manifest.example.com/long.m3u8")
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject()
                    .put("itag", 137)
                    .put("url", "https://cdn.example.com/video1080.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.640028"""")
                    .put("width", 1920)
                    .put("height", 1080)
                    .put("bitrate", 4_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 136)
                    .put("url", "https://cdn.example.com/video720.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.4d401f"""")
                    .put("width", 1280)
                    .put("height", 720)
                    .put("bitrate", 2_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 140)
                    .put("url", "https://cdn.example.com/audio140.m4a")
                    .put("mimeType", """audio/mp4; codecs="mp4a.40.2"""")
                    .put("audioChannels", 2)
                    .put("bitrate", 128_000)
                )
              },
            )
            put(
              "formats",
              JSONArray().apply {
                put(
                  JSONObject()
                    .put("itag", 18)
                    .put("url", "https://cdn.example.com/progressive360.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.42001E, mp4a.40.2"""")
                    .put("width", 640)
                    .put("height", 360)
                    .put("audioChannels", 2)
                    .put("bitrate", 500_000)
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("dQw4w9WgXcQ", root)
    val resolved =
      YouTubeStreamResolver.pickFirstReachableStream(
        originalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        parsed = parsed,
        headers = emptyMap(),
        verifier = { _, _, _ -> true },
      )

    assertNotNull(resolved)
    assertEquals("https://manifest.example.com/long.m3u8", resolved!!.resolvedUrl)
    val allUrls = listOf(resolved.resolvedUrl) + resolved.fallbackStreams.map { it.resolvedUrl }
    assertTrue(
      "Expected progressive itag 18 fallback to be retained",
      allUrls.contains("https://cdn.example.com/progressive360.mp4"),
    )
  }

  @Test
  fun `YouTubeStreamResolver parsePlayerResponseJson prefers standard stereo mp4a audio over surround ec3`() {
    val root =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().put("status", "OK"))
        put(
          "videoDetails",
          JSONObject()
            .put("title", "Long Music Concert")
            .put("lengthSeconds", "2400")
            .put("isLive", false),
        )
        put(
          "streamingData",
          JSONObject().apply {
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject()
                    .put("itag", 136)
                    .put("url", "https://cdn.example.com/video720.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.4d401f"""")
                    .put("width", 1280)
                    .put("height", 720)
                    .put("bitrate", 2_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 328)
                    .put("url", "https://cdn.example.com/audio_ec3_384k.mp4")
                    .put("mimeType", """audio/mp4; codecs="ec-3"""")
                    .put("audioChannels", 6)
                    .put("bitrate", 384_000)
                )
                put(
                  JSONObject()
                    .put("itag", 140)
                    .put("url", "https://cdn.example.com/audio_mp4a_128k.m4a")
                    .put("mimeType", """audio/mp4; codecs="mp4a.40.2"""")
                    .put("audioChannels", 2)
                    .put("bitrate", 128_000)
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("dQw4w9WgXcQ", root)
    assertTrue(parsed.candidates.isNotEmpty())
    assertEquals(
      "https://cdn.example.com/audio_mp4a_128k.m4a",
      parsed.candidates.first().companionAudioUrl,
    )
  }

  @Test
  fun `YouTubeStreamResolver parses player JS cipher ops and decrypts signatureCipher formats`() {
    val samplePlayerJs =
      """
      var Xy={
        rv:function(a){a.reverse()},
        sp:function(a,b){a.splice(0,b)},
        sw:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}
      };
      var dec=function(a){a=a.split("");Xy.sw(a,2);Xy.rv(a);Xy.sp(a,1);return a.join("")};
      """.trimIndent()

    val ops = YouTubeStreamResolver.parseSignatureOpsFromPlayerJs(samplePlayerJs)
    assertEquals(3, ops.size)

    // Input "ABCDEF":
    // 1. swap(2) -> "CBADEF"
    // 2. reverse -> "FEDABC"
    // 3. splice(1) -> "EDABC"
    val encryptedSig = "ABCDEF"
    val cipherPayload = "s=$encryptedSig&sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fitag%3D18"
    val decryptedUrl = YouTubeStreamResolver.decodeSignatureCipher(cipherPayload, ops)
    assertEquals("https://rr1.googlevideo.com/videoplayback?itag=18&sig=EDABC", decryptedUrl)

    val cipherJson =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().put("status", "OK"))
        put(
          "videoDetails",
          JSONObject().put("title", "Cipher Long Video").put("lengthSeconds", "1800"),
        )
        put(
          "streamingData",
          JSONObject().put(
            "formats",
            JSONArray().put(
              JSONObject()
                .put("itag", 18)
                .put("signatureCipher", cipherPayload)
                .put("mimeType", """video/mp4; codecs="avc1.42001E, mp4a.40.2"""")
                .put("width", 640)
                .put("height", 360)
                .put("bitrate", 600_000)
                .put("audioChannels", 2),
            ),
          ),
        )
      }

    val parsedWithOps = YouTubeStreamResolver.parsePlayerResponseJson("LongCipher1", cipherJson, ops)
    assertEquals(1, parsedWithOps.candidates.size)
    assertEquals(
      "https://rr1.googlevideo.com/videoplayback?itag=18&sig=EDABC",
      parsedWithOps.candidates.first().videoUrl,
    )
  }

  @Test
  fun `NetworkStreamResolver resolves redirected DASH, WebM magic bytes, large HTML5 page, and 403 error`() =
    runBlocking {
      val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val acceptThread =
        thread(start = true, isDaemon = true) {
          while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching {
              socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val line = reader.readLine() ?: break
                  if (line.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = s.getOutputStream()
                when {
                  path == "/dash-redir" -> {
                    out.write(
                      "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/vod/stream.mpd\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                  }
                  path == "/vod/stream.mpd" -> {
                    val mpd = "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\"><Period/></MPD>"
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: application/dash+xml\r\nContent-Length: ${mpd.length}\r\nConnection: close\r\n\r\n$mpd"
                        .toByteArray()
                    )
                  }
                  path == "/webm-bin" -> {
                    // EBML header + "webm" doctype served as generic application/octet-stream
                    val ebml = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) +
                      "....webm....".toByteArray(Charsets.US_ASCII)
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${ebml.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(ebml)
                  }
                  path == "/large-page.html" -> {
                    // Place <video> beyond 24 KB to verify extended HTML probe peek
                    val padding = "<!-- " + "x".repeat(24_000) + " -->"
                    val html =
                      "<html><body>$padding<video><source src=\"http://127.0.0.1:$port/webm-bin\"></video></body></html>"
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nSet-Cookie: sess=ok42; Path=/\r\nContent-Length: ${html.length}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  path == "/empty.html" -> {
                    val html = "<html><body><p>Article text only, no video</p></body></html>"
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.length}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  path == "/denied.html" -> {
                    out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                  else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val dashResolved = NetworkStreamResolver.resolve("http://127.0.0.1:$port/dash-redir")
        assertEquals("http://127.0.0.1:$port/vod/stream.mpd", dashResolved.resolvedUrl)
        assertEquals(MimeTypes.APPLICATION_MPD, dashResolved.media3MimeType)

        val webmResolved = NetworkStreamResolver.resolve("http://127.0.0.1:$port/webm-bin")
        assertEquals("video/webm", webmResolved.containerMimeType)

        val htmlResolved = NetworkStreamResolver.resolve("http://127.0.0.1:$port/large-page.html")
        assertNull(htmlResolved.resolutionError)
        assertEquals("http://127.0.0.1:$port/webm-bin", htmlResolved.resolvedUrl)
        assertEquals("video/webm", htmlResolved.containerMimeType)
        assertTrue(htmlResolved.requestHeaders["Cookie"]?.contains("sess=ok42") == true)
        assertEquals("http://127.0.0.1:$port/large-page.html", htmlResolved.requestHeaders["Referer"])

        val emptyHtml = NetworkStreamResolver.resolve("http://127.0.0.1:$port/empty.html")
        assertNotNull(emptyHtml.resolutionError)

        val deniedHtml = NetworkStreamResolver.resolve("http://127.0.0.1:$port/denied.html")
        assertNotNull(deniedHtml.resolutionError)
        assertTrue(deniedHtml.resolutionError?.contains("403") == true)
      } finally {
        server.close()
        acceptThread.join(1_000L)
      }
    }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable rejects googlevideo url when init succeeds but 128KB chunk returns 403`() {
    var chunkStatusCode = 403
    val fakeClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          val range = req.header("Range").orEmpty()
          val isChunkProbe = range.startsWith("bytes=131072-")
          val code = if (isChunkProbe) chunkStatusCode else 206
          val message = if (code == 206) "Partial Content" else "Forbidden"
          val bodyBytes = if (code == 206) ByteArray(256) { 0x22 } else ByteArray(0)
          val builder =
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(code)
              .message(message)
              .header("Content-Type", "video/mp4")
              .body(bodyBytes.toResponseBody("video/mp4".toMediaType()))
          if (!isChunkProbe) {
            builder.header("Content-Range", "bytes 0-2047/1048576")
          } else if (code == 206) {
            builder.header("Content-Range", "bytes 131072-133119/1048576")
          }
          builder.build()
        }
        .build()

    val url = "https://rr2---sn-test.googlevideo.com/videoplayback?id=chunk403&itag=18"
    assertFalse(
      YouTubeStreamResolver.verifyStreamReachable(
        url = url,
        headers = emptyMap(),
        isManifest = false,
        client = fakeClient,
      )
    )

    chunkStatusCode = 206
    assertTrue(
      YouTubeStreamResolver.verifyStreamReachable(
        url = url,
        headers = emptyMap(),
        isManifest = false,
        client = fakeClient,
      )
    )
  }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable rejects HLS playlist when first segment passes and second segment returns 403`() {
    val fakeClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          val path = req.url.encodedPath
          when (path) {
            "/playlist.m3u8" -> {
              val body = "#EXTM3U\n#EXTINF:5.0,\n/seg-sq0.ts\n#EXTINF:5.0,\n/seg-sq1.ts\n"
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/vnd.apple.mpegurl")
                .body(body.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                .build()
            }
            "/seg-sq0.ts" -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "video/mp2t")
                .body(ByteArray(188) { 0x47.toByte() }.toResponseBody("video/mp2t".toMediaType()))
                .build()
            }
            "/seg-sq1.ts" -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Forbidden")
                .body(ByteArray(0).toResponseBody(null))
                .build()
            }
            else -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body(ByteArray(0).toResponseBody(null))
                .build()
            }
          }
        }
        .build()

    assertFalse(
      YouTubeStreamResolver.verifyStreamReachable(
        url = "https://manifest.googlevideo.com/playlist.m3u8",
        headers = emptyMap(),
        isManifest = true,
        client = fakeClient,
      )
    )
  }

  @Test
  fun `AuraHeaderAwareHttpDataSourceFactory preserves headers across redirect and throws InvalidResponseCodeException on 403`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val recordedTargetHeaders = mutableListOf<Map<String, String>>()
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val requestLine = reader.readLine().orEmpty()
              val headers = LinkedHashMap<String, String>()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                  headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
                }
              }
              val path = requestLine.split(" ").getOrNull(1).orEmpty()
              val out = s.getOutputStream()
              when (path) {
                "/redir" -> {
                  out.write(
                    "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/target.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                }
                "/target.mp4" -> {
                  synchronized(recordedTargetHeaders) {
                    recordedTargetHeaders.add(headers)
                  }
                  val payload = "AURA_OK_STREAM".toByteArray(Charsets.US_ASCII)
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                  out.write(payload)
                }
                "/forbidden.mp4" -> {
                  out.write(
                    "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                }
                else -> {
                  out.write(
                    "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                      .toByteArray()
                  )
                }
              }
              out.flush()
            }
          }
        }
      }

    try {
      val redirUrl = "http://127.0.0.1:$port/redir"
      val targetUrl = "http://127.0.0.1:$port/target.mp4"
      AuraStreamHeaderRegistry.registerStreamHeaders(
        urls = listOf(redirUrl, targetUrl),
        headers =
          mapOf(
            "User-Agent" to "AuraTestAgent/2.0",
            "Referer" to "https://www.youtube.com/tv",
            "Origin" to "https://www.youtube.com",
          ),
      )

      val factory =
        AuraHeaderAwareHttpDataSourceFactory(
          defaultUserAgent = "DefaultFallback/1.0",
          connectTimeoutMs = 5_000,
          readTimeoutMs = 5_000,
        )
      val dataSource = factory.createDataSource()
      try {
        val length = dataSource.open(DataSpec(Uri.parse(redirUrl)))
        assertEquals(14L, length)
        val buffer = ByteArray(32)
        val total = StringBuilder()
        while (true) {
          val read = dataSource.read(buffer, 0, buffer.size)
          if (read == C.RESULT_END_OF_INPUT) break
          total.append(String(buffer, 0, read, Charsets.US_ASCII))
        }
        assertEquals("AURA_OK_STREAM", total.toString())
      } finally {
        dataSource.close()
      }

      synchronized(recordedTargetHeaders) {
        assertTrue(recordedTargetHeaders.isNotEmpty())
        val h = recordedTargetHeaders.first()
        assertEquals("AuraTestAgent/2.0", h["user-agent"])
        assertEquals("https://www.youtube.com/tv", h["referer"])
        assertEquals("https://www.youtube.com", h["origin"])
      }

      val deniedSource = factory.createDataSource()
      var caught: HttpDataSource.InvalidResponseCodeException? = null
      try {
        deniedSource.open(DataSpec(Uri.parse("http://127.0.0.1:$port/forbidden.mp4")))
      } catch (e: HttpDataSource.InvalidResponseCodeException) {
        caught = e
      } finally {
        deniedSource.close()
      }
      assertNotNull(caught)
      assertEquals(403, caught!!.responseCode)
    } finally {
      AuraStreamHeaderRegistry.clear()
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `YouTubeStreamResolver parsePlayerResponseJson keeps 1080x1920 portrait Shorts H264 ahead of AV1`() {
    val root =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().put("status", "OK"))
        put(
          "videoDetails",
          JSONObject()
            .put("title", "Vertical Short Clip")
            .put("lengthSeconds", "45")
            .put("isLive", false),
        )
        put(
          "streamingData",
          JSONObject().apply {
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject()
                    .put("itag", 401)
                    .put("url", "https://cdn.example.com/short_av1_1080x1920.mp4")
                    .put("mimeType", """video/mp4; codecs="av01.0.08M.08"""")
                    .put("width", 1080)
                    .put("height", 1920)
                    .put("bitrate", 3_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 137)
                    .put("url", "https://cdn.example.com/short_avc_1080x1920.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.640028"""")
                    .put("width", 1080)
                    .put("height", 1920)
                    .put("bitrate", 2_500_000)
                )
                put(
                  JSONObject()
                    .put("itag", 140)
                    .put("url", "https://cdn.example.com/short_audio.m4a")
                    .put("mimeType", """audio/mp4; codecs="mp4a.40.2"""")
                    .put("audioChannels", 2)
                    .put("bitrate", 128_000)
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("ShortTest01", root)
    assertTrue(parsed.candidates.isNotEmpty())
    assertEquals(
      "https://cdn.example.com/short_avc_1080x1920.mp4",
      parsed.candidates.first().videoUrl,
    )
    assertEquals(
      "https://cdn.example.com/short_audio.m4a",
      parsed.candidates.first().companionAudioUrl,
    )
  }

  @Test
  fun `AuraHeaderAwareHttpDataSource retries un-ranged googlevideo initial open HTTP 403 once with Range bytes 0-`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val observedRanges = mutableListOf<String?>()
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val headers = mutableMapOf<String, String>()
              reader.readLine()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                  headers[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
                }
              }
              val rangeHeader = headers["range"]
              synchronized(observedRanges) { observedRanges.add(rangeHeader) }
              val out = s.getOutputStream()
              if (rangeHeader == null) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
              } else {
                val payload = "AURA_RANGED_OK".toByteArray()
                out.write(
                  "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-${payload.size - 1}/${payload.size}\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                    .toByteArray()
                )
                out.write(payload)
              }
              out.flush()
            }
          }
        }
      }

    try {
      val factory =
        AuraHeaderAwareHttpDataSourceFactory(
          defaultUserAgent = "AuraTest/1.0",
          connectTimeoutMs = 5_000,
          readTimeoutMs = 5_000,
        )
      val dataSource = factory.createDataSource()
      try {
        val url = "http://127.0.0.1:$port/videoplayback?source=googlevideo.com"
        val length = dataSource.open(DataSpec(Uri.parse(url)))
        assertEquals(14L, length)
        val buffer = ByteArray(32)
        val total = StringBuilder()
        while (true) {
          val read = dataSource.read(buffer, 0, buffer.size)
          if (read == C.RESULT_END_OF_INPUT) break
          total.append(String(buffer, 0, read, Charsets.US_ASCII))
        }
        assertEquals("AURA_RANGED_OK", total.toString())
        synchronized(observedRanges) {
          assertEquals(listOf(null, "bytes=0-"), observedRanges)
        }
      } finally {
        dataSource.close()
      }
    } finally {
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable rejects googlevideo stream returning 403 at 1MB offset`() {
    val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val requestedRanges = mutableListOf<String?>()
    val acceptThread =
      thread(start = true, isDaemon = true) {
        while (!server.isClosed) {
          val socket = runCatching { server.accept() }.getOrNull() ?: break
          runCatching {
            socket.use { s ->
              val reader = BufferedReader(InputStreamReader(s.getInputStream()))
              val headers = mutableMapOf<String, String>()
              reader.readLine()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                  headers[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
                }
              }
              val range = headers["range"]
              synchronized(requestedRanges) { requestedRanges.add(range) }
              val out = s.getOutputStream()
              if (range?.startsWith("bytes=1048576-") == true) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
              } else {
                val chunk = ByteArray(256) { 0x41 }
                out.write(
                  "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 0-255/2500000\r\nContent-Length: ${chunk.size}\r\nConnection: close\r\n\r\n"
                    .toByteArray()
                )
                out.write(chunk)
              }
              out.flush()
            }
          }
        }
      }

    try {
      val ok =
        YouTubeStreamResolver.verifyStreamReachable(
          url = "http://127.0.0.1:$port/videoplayback?source=googlevideo.com",
          headers = emptyMap(),
          isManifest = false,
        )
      assertFalse(ok)
      synchronized(requestedRanges) {
        assertTrue(requestedRanges.any { it == "bytes=0-2047" })
        assertTrue(requestedRanges.any { it == "bytes=131072-133119" })
        assertTrue(requestedRanges.any { it == "bytes=1048576-1050623" })
      }
    } finally {
      server.close()
      acceptThread.join(1_000L)
    }
  }

  @Test
  fun `AuraPlayerManager tracks failed sourceTag on 403 and PlayerViewModel retry clears failed state for fresh resolve`(): Unit =
    runBlocking {
      try {
        val youtubeVideo =
          VideoItem(
            id = "yt_sourcetag_retry",
            uri = "https://www.youtube.com/watch?v=abcdefghijk",
            title = "YouTube Test",
            folderName = "YouTube",
            durationMs = 120_000L,
            width = 1280,
            height = 720,
            sizeBytes = 0L,
            mimeType = "video/youtube",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1100L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = youtubeVideo.id,
            uri = youtubeVideo.uri,
            title = youtubeVideo.title,
            folderName = youtubeVideo.folderName,
            durationMs = youtubeVideo.durationMs,
            width = youtubeVideo.width,
            height = youtubeVideo.height,
            sizeBytes = youtubeVideo.sizeBytes,
            mimeType = youtubeVideo.mimeType,
            sourceType = youtubeVideo.sourceType.name,
            dateAddedMs = youtubeVideo.dateAddedMs,
          )
        )

        var resolveCount = 0
        var lastPreferProxy = true
        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = { originalUrl, _, preferProxy ->
          resolveCount += 1
          lastPreferProxy = preferProxy
          ResolvedNetworkStream(
            originalUrl = originalUrl,
            resolvedUrl = "https://rr$resolveCount.googlevideo.com/stream.mp4",
            media3MimeType = null,
            containerMimeType = "video/mp4",
            resolvedTitle = "Fresh Stream",
            sourceTag = "ANDROID_VR:1.71.26",
          )
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = FakeStreamSettingsRepository(),
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(youtubeVideo.id, playlistId = null, forceSoftwareDecoder = true)
        awaitPlayerUiState(vm) { state ->
          !state.isLoadingSource && state.playback.currentVideo?.id == youtubeVideo.id
        }

        val dataSpec = DataSpec.Builder().setUri(Uri.parse("https://rr1.googlevideo.com/stream.mp4")).build()
        val err403 =
          PlaybackException(
            "403",
            HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0)),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
          )

        // Round 0 auto-recovery (records failed sourceTag and uses proxy fallback)
        playerManager.dispatchPlayerErrorForTest(err403)
        assertTrue("ANDROID_VR:1.71.26" in playerManager.getFailedSourceTags(youtubeVideo.id))
        awaitPlayerUiState(vm) { state -> !state.isLoadingSource && resolveCount >= 2 }
        assertTrue(lastPreferProxy)

        // Round 1 auto-recovery (uses alternate clients with preferProxy = false)
        playerManager.dispatchPlayerErrorForTest(err403)
        awaitPlayerUiState(vm) { state -> !state.isLoadingSource && resolveCount >= 3 }
        assertFalse(lastPreferProxy)

        // Round 2 auto-recovery (clears failed tags/URLs for clean fresh session)
        playerManager.dispatchPlayerErrorForTest(err403)
        awaitPlayerUiState(vm) { state -> !state.isLoadingSource && resolveCount >= 4 }

        // 4th 403 leaves playerError surfaced for manual Retry Playback
        playerManager.dispatchPlayerErrorForTest(err403)
        val erroredState =
          awaitPlayerUiState(vm) { state -> !state.isLoadingSource && state.playback.playerError != null }
        assertNotNull(erroredState.playback.playerError)
        assertTrue("ANDROID_VR:1.71.26" in playerManager.getFailedSourceTags(youtubeVideo.id))

        val countBeforeManualRetry = resolveCount
        vm.retry()
        val recoveredAfterManualRetry =
          awaitPlayerUiState(vm) { state ->
            !state.isLoadingSource && resolveCount > countBeforeManualRetry && state.playback.playerError == null
          }
        assertFalse(lastPreferProxy)
        assertNull(recoveredAfterManualRetry.playback.playerError)
        assertTrue(playerManager.getFailedSourceTags(youtubeVideo.id).isEmpty())
      } finally {
        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = null
      }
      Unit
    }

  @Test
  fun `YouTubeUrlParser parse extracts time_continue query parameter for watch and shorts urls`() {
    val watchRef = YouTubeUrlParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&time_continue=75")
    assertNotNull(watchRef)
    assertEquals("dQw4w9WgXcQ", watchRef!!.videoId)
    assertEquals(75L, watchRef.startSeconds)

    val shortsRef = YouTubeUrlParser.parse("https://www.youtube.com/shorts/dQw4w9WgXcQ?time_continue=12s")
    assertNotNull(shortsRef)
    assertEquals("dQw4w9WgXcQ", shortsRef!!.videoId)
    assertEquals(12L, shortsRef.startSeconds)
  }

  @Test
  fun `YouTubeStreamResolver verifyStreamReachable handles large HLS manifest over 150KB without truncating tail segment`() {
    val largePlaylist =
      buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n")
        // Create ~180 KB of valid HLS segments so tail segment sits beyond the old 128 KB limit
        for (i in 0 until 2_200) {
          append("#EXTINF:5.0,\n")
          append("/seg/long_video_chunk_").append(i).append("_with_extra_query_token=abcdef0123456789abcdef.ts\n")
        }
        append("#EXT-X-ENDLIST\n")
      }
    assertTrue(largePlaylist.toByteArray().size > 150_000)

    val fakeClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          val path = req.url.encodedPath
          when {
            path == "/large-long.m3u8" -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/vnd.apple.mpegurl")
                .body(largePlaylist.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                .build()
            }
            path.startsWith("/seg/long_video_chunk_") -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "video/mp2t")
                .body(ByteArray(188) { 0x47.toByte() }.toResponseBody("video/mp2t".toMediaType()))
                .build()
            }
            else -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body(ByteArray(0).toResponseBody(null))
                .build()
            }
          }
        }
        .build()

    assertTrue(
      YouTubeStreamResolver.verifyStreamReachable(
        url = "https://manifest.googlevideo.com/large-long.m3u8",
        headers = emptyMap(),
        isManifest = true,
        client = fakeClient,
      )
    )
  }

  @Test
  fun `YouTubeStreamResolver parsePlayerResponseJson builds 1080p to 720p to 480p software decoder ladder`() {
    val root =
      JSONObject().apply {
        put("playabilityStatus", JSONObject().put("status", "OK"))
        put(
          "videoDetails",
          JSONObject()
            .put("title", "Full Length Movie")
            .put("lengthSeconds", "5400")
            .put("isLive", false),
        )
        put(
          "streamingData",
          JSONObject().apply {
            put(
              "adaptiveFormats",
              JSONArray().apply {
                put(
                  JSONObject()
                    .put("itag", 299)
                    .put("url", "https://cdn.example.com/v1080p60.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.64002a"""")
                    .put("width", 1920)
                    .put("height", 1080)
                    .put("bitrate", 5_500_000)
                )
                put(
                  JSONObject()
                    .put("itag", 137)
                    .put("url", "https://cdn.example.com/v1080p30.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.640028"""")
                    .put("width", 1920)
                    .put("height", 1080)
                    .put("bitrate", 3_500_000)
                )
                put(
                  JSONObject()
                    .put("itag", 136)
                    .put("url", "https://cdn.example.com/v720p.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.4d401f"""")
                    .put("width", 1280)
                    .put("height", 720)
                    .put("bitrate", 2_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 135)
                    .put("url", "https://cdn.example.com/v480p.mp4")
                    .put("mimeType", """video/mp4; codecs="avc1.4d401e"""")
                    .put("width", 854)
                    .put("height", 480)
                    .put("bitrate", 1_000_000)
                )
                put(
                  JSONObject()
                    .put("itag", 140)
                    .put("url", "https://cdn.example.com/a140.m4a")
                    .put("mimeType", """audio/mp4; codecs="mp4a.40.2"""")
                    .put("audioChannels", 2)
                    .put("bitrate", 128_000)
                )
              },
            )
          },
        )
      }

    val parsed = YouTubeStreamResolver.parsePlayerResponseJson("LadderTest1", root)
    assertEquals(
      listOf(
        "https://cdn.example.com/v1080p60.mp4",
        "https://cdn.example.com/v720p.mp4",
        "https://cdn.example.com/v480p.mp4",
      ),
      parsed.candidates.map { it.videoUrl },
    )
  }

  @Test
  fun `PlayerViewModel auto-recovers YouTube stream on strict SW decoder init failure using alternate client`(): Unit =
    runBlocking {
      try {
        val ytItem =
          VideoItem(
            id = "yt_sw_decode_recover",
            uri = "https://www.youtube.com/watch?v=swrecover01",
            title = "YouTube SW Recovery",
            folderName = "YouTube",
            durationMs = 600_000L,
            width = 1920,
            height = 1080,
            sizeBytes = 0L,
            mimeType = "video/youtube",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1500L,
          )
        database.videoDao().upsertVideo(
          com.example.database.entity.VideoEntity(
            id = ytItem.id,
            uri = ytItem.uri,
            title = ytItem.title,
            folderName = ytItem.folderName,
            durationMs = ytItem.durationMs,
            width = ytItem.width,
            height = ytItem.height,
            sizeBytes = ytItem.sizeBytes,
            mimeType = ytItem.mimeType,
            sourceType = ytItem.sourceType.name,
            dateAddedMs = ytItem.dateAddedMs,
          )
        )

        var resolveCount = 0
        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = { originalUrl, _, _ ->
          resolveCount += 1
          if (resolveCount == 1) {
            ResolvedNetworkStream(
              originalUrl = originalUrl,
              resolvedUrl = "https://rr1.googlevideo.com/av1_high.mp4",
              media3MimeType = null,
              containerMimeType = "video/mp4",
              resolvedTitle = "First SW Stream",
              sourceTag = "ANDROID_VR:1.71.26",
            )
          } else {
            ResolvedNetworkStream(
              originalUrl = originalUrl,
              resolvedUrl = "https://manifest.googlevideo.com/hls_recovery.m3u8",
              media3MimeType = MimeTypes.APPLICATION_M3U8,
              containerMimeType = MimeTypes.APPLICATION_M3U8,
              resolvedTitle = "Recovered HLS SW Stream",
              sourceTag = "IOS:20.10.4",
            )
          }
        }

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val vm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = FakeStreamSettingsRepository(),
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )

        vm.loadAndPlay(ytItem.id, playlistId = null, forceSoftwareDecoder = true)
        awaitPlayerUiState(vm) { state ->
          !state.isLoadingSource && state.playback.currentVideo?.id == ytItem.id
        }

        val swInitError =
          PlaybackException(
            "SW decoder init failed",
            IllegalStateException("Simulated c2.android decoder init failure"),
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
          )
        // First SW decoder error triggers AuraPlayerManager's SurfaceView -> TextureView fallback
        playerManager.dispatchPlayerErrorForTest(swInitError)
        assertTrue(playerManager.state.value.hasAttemptedTextureFallbackForCurrentItem)

        // Second SW decoder error after TextureView surfaces to PlayerViewModel for alternate YouTube client recovery
        playerManager.dispatchPlayerErrorForTest(swInitError)

        val recovered =
          awaitPlayerUiState(vm) { state ->
            !state.isLoadingSource &&
              resolveCount >= 2 &&
              state.playback.streamProtocolBadge == "YouTube • HLS"
          }
        assertNull(recovered.playback.playerError)
        assertEquals(DecoderMode.SOFTWARE_FALLBACK, recovered.playback.decoderMode)
        assertEquals("YouTube • HLS", recovered.playback.streamProtocolBadge)
      } finally {
        NetworkStreamResolver.youtubeRetryResolverOverrideForTest = null
      }
      Unit
    }

  @Test
  fun `YouTubeUrlParser detects channels handles playlists and feeds while excluding single videos`() {
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/@mkbhd"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/@mkbhd/shorts"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/channel/UCBJycsmduvYEL83R_U4JriQ"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/c/GoogleDevelopers/videos"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/user/Google"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/playlist?list=PL123456"))
    assertTrue(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/feeds/videos.xml?channel_id=UCBJycsmduvYEL83R_U4JriQ"))

    assertFalse(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    assertFalse(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://www.youtube.com/shorts/abcDEF12345"))
    assertFalse(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://youtu.be/dQw4w9WgXcQ"))
    assertFalse(YouTubeUrlParser.isYouTubeChannelOrPlaylistUrl("https://vimeo.com/channels/staffpicks"))
  }

  @Test
  fun `YouTubeChannelExtractor parses channel videos Shorts and Atom XML feeds accurately`() {
    val initialData =
      JSONObject().apply {
        put(
          "metadata",
          JSONObject().put(
            "channelMetadataRenderer",
            JSONObject()
              .put("title", "Aura Creator Hub")
              .put("externalId", "UC_AURA_123456789012"),
          ),
        )
        put(
          "contents",
          JSONObject().put(
            "twoColumnBrowseResultsRenderer",
            JSONArray().apply {
              put(
                JSONObject().put(
                  "gridVideoRenderer",
                  JSONObject()
                    .put("videoId", "vidLong0001")
                    .put("title", JSONObject().put("simpleText", "Android Architecture Deep Dive"))
                    .put("lengthText", JSONObject().put("simpleText", "12:34"))
                    .put("shortViewCountText", JSONObject().put("simpleText", "45K views"))
                    .put("publishedTimeText", JSONObject().put("simpleText", "2 days ago")),
                )
              )
              put(
                JSONObject().put(
                  "reelItemRenderer",
                  JSONObject()
                    .put("videoId", "vidShort002")
                    .put("headline", JSONObject().put("simpleText", "Compose Trick Short"))
                    .put("lengthSeconds", "42"),
                )
              )
            },
          ),
        )
      }

    val parsed =
      YouTubeChannelExtractor.extractYouTubeChannelFromInitialData(
        initialData = initialData,
        fallbackChannelTitle = null,
        channelUrl = "https://www.youtube.com/@auracreator",
      )
    assertEquals("Aura Creator Hub", parsed.channelTitle)
    assertEquals("UC_AURA_123456789012", parsed.channelId)
    assertEquals(2, parsed.videos.size)
    assertEquals("https://www.youtube.com/watch?v=vidLong0001", parsed.videos[0].streamOrPageUrl)
    assertEquals("12:34", parsed.videos[0].durationText)
    assertEquals("https://www.youtube.com/shorts/vidShort002", parsed.videos[1].streamOrPageUrl)

    val atomXml =
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
        <yt:channelId>UC_RSS_987654321098</yt:channelId>
        <title>Aura RSS Channel</title>
        <entry>
          <yt:videoId>rssVid00001</yt:videoId>
          <title>Episode One</title>
          <published>2026-01-10T10:00:00+00:00</published>
          <media:thumbnail url="https://i.ytimg.com/vi/rssVid00001/hqdefault.jpg"/>
        </entry>
      </feed>
      """.trimIndent()
    val atomFeed =
      YouTubeChannelExtractor.parseYouTubeAtomFeed(
        xml = atomXml,
        fallbackChannelTitle = null,
        channelUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=UC_RSS_987654321098",
      )
    assertNotNull(atomFeed)
    assertEquals("Aura RSS Channel", atomFeed?.channelTitle)
    assertEquals(1, atomFeed?.videos?.size)
    assertEquals("https://www.youtube.com/watch?v=rssVid00001", atomFeed?.videos?.first()?.streamOrPageUrl)
  }

  @Test
  fun `ChannelStreamResolver resolves website HTML5 channels RSS feeds and skips single videos`() =
    runBlocking {
      val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val acceptThread =
        thread(start = true, isDaemon = true) {
          while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching {
              socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val headerLine = reader.readLine() ?: break
                  if (headerLine.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = s.getOutputStream()
                when (path) {
                  "/channel/creators" -> {
                    val html =
                      """
                      <!doctype html>
                      <html>
                        <head><title>Indie Cinema Channel</title></head>
                        <body>
                          <article class="video-card">
                            <a href="/watch/ep1.mp4" title="Mountain Sunrise">
                              <img src="/thumbs/ep1.jpg" />
                              <span class="duration">04:15</span>
                            </a>
                          </article>
                          <article class="video-card">
                            <a href="/videos/ep2.m3u8" title="Ocean Waves">
                              <img src="/thumbs/ep2.jpg" />
                              <span class="duration">08:40</span>
                            </a>
                          </article>
                        </body>
                      </html>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  "/feed.xml" -> {
                    val rss =
                      """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <rss version="2.0">
                        <channel>
                          <title>Podcast Video Feed</title>
                          <item>
                            <title>Studio Tour</title>
                            <enclosure url="http://127.0.0.1:$port/media/tour.mp4" type="video/mp4" />
                            <pubDate>Tue, 10 Feb 2026 09:00:00 GMT</pubDate>
                          </item>
                          <item>
                            <title>Behind The Scenes</title>
                            <enclosure url="http://127.0.0.1:$port/media/bts.mp4" type="video/mp4" />
                          </item>
                        </channel>
                      </rss>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: application/rss+xml\r\nContent-Length: ${rss.toByteArray().size}\r\nConnection: close\r\n\r\n$rss"
                        .toByteArray()
                    )
                  }
                  "/single-video" -> {
                    val singleHtml =
                      """
                      <!doctype html>
                      <html>
                        <head>
                          <title>Solo Watch Page</title>
                          <meta property="og:video" content="http://127.0.0.1:$port/media/solo.mp4" />
                        </head>
                        <body><video src="/media/solo.mp4"></video></body>
                      </html>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${singleHtml.toByteArray().size}\r\nConnection: close\r\n\r\n$singleHtml"
                        .toByteArray()
                    )
                  }
                  else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val htmlOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/channel/creators")
        assertTrue(htmlOutcome is ChannelResolutionOutcome.ChannelFound)
        val htmlFeed = (htmlOutcome as ChannelResolutionOutcome.ChannelFound).feed
        assertEquals("Indie Cinema Channel", htmlFeed.channelTitle)
        assertEquals(2, htmlFeed.videos.size)
        assertEquals("http://127.0.0.1:$port/watch/ep1.mp4", htmlFeed.videos[0].streamOrPageUrl)
        assertEquals("Mountain Sunrise", htmlFeed.videos[0].title)
        assertEquals("http://127.0.0.1:$port/videos/ep2.m3u8", htmlFeed.videos[1].streamOrPageUrl)

        val rssOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/feed.xml")
        assertTrue(rssOutcome is ChannelResolutionOutcome.ChannelFound)
        val rssFeed = (rssOutcome as ChannelResolutionOutcome.ChannelFound).feed
        assertEquals("Podcast Video Feed", rssFeed.channelTitle)
        assertEquals(2, rssFeed.videos.size)
        assertEquals("http://127.0.0.1:$port/media/tour.mp4", rssFeed.videos[0].streamOrPageUrl)

        val singleOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/single-video")
        assertTrue(singleOutcome is ChannelResolutionOutcome.NotAChannel)

        val directMp4Outcome = ChannelStreamResolver.resolveChannelOrPlaylist("https://cdn.example.com/movie.mp4")
        assertTrue(directMp4Outcome is ChannelResolutionOutcome.NotAChannel)
      } finally {
        server.close()
        acceptThread.join(1_000L)
      }
      Unit
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `NetworkStreamViewModel submitUrl routes channel links to ChannelFeedStore and single links to playback`(): Unit =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
      val channelStore = ChannelFeedStore()
      try {
        ChannelStreamResolver.channelResolverOverrideForTest = { url ->
          if (url.contains("/channel/")) {
            ChannelResolutionOutcome.ChannelFound(
              ChannelFeed(
                channelId = "ch_test_1",
                channelUrl = url,
                channelTitle = "Tech Showcase",
                sourceHost = "example.com",
                sourceBadge = "Web Channel",
                videos =
                  listOf(
                    ChannelVideoItem(
                      id = "v1",
                      title = "First Episode",
                      streamOrPageUrl = "https://cdn.example.com/ep1.mp4",
                      channelName = "Tech Showcase",
                    ),
                    ChannelVideoItem(
                      id = "v2",
                      title = "Second Episode",
                      streamOrPageUrl = "https://cdn.example.com/ep2.mp4",
                      channelName = "Tech Showcase",
                    ),
                  ),
              )
            )
          } else {
            ChannelResolutionOutcome.NotAChannel
          }
        }

        val vm = NetworkStreamViewModel(repository, channelStore)
        val collectJob = launch(Dispatchers.Unconfined) { vm.uiState.collect() }

        vm.onUrlChanged("https://example.com/channel/tech")
        var openedChannelId: String? = null
        var openedVideoId: String? = null
        vm.submitUrl(
          onStreamReady = { openedVideoId = it },
          onChannelReady = { openedChannelId = it },
        )
        withTimeout(3_000L) { vm.uiState.first { !it.isSubmitting && channelStore.activeChannelFeed.value != null } }

        assertEquals("ch_test_1", openedChannelId)
        assertNull(openedVideoId)
        assertEquals(2, channelStore.activeChannelFeed.value?.videos?.size)

        vm.onUrlChanged("https://cdn.example.com/direct_clip.mp4")
        openedChannelId = null
        vm.submitUrl(
          onStreamReady = { openedVideoId = it },
          onChannelReady = { openedChannelId = it },
        )
        withTimeout(3_000L) { vm.uiState.first { !it.isSubmitting && it.recentStreams.any { v -> v.uri.contains("direct_clip.mp4") } } }

        assertNotNull(openedVideoId)
        assertNull(openedChannelId)
        collectJob.cancel()
      } finally {
        ChannelStreamResolver.channelResolverOverrideForTest = null
        Dispatchers.resetMain()
      }
      Unit
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `NetworkStreamViewModel submitUrl saves first channel video and invokes onChannelFirstVideoReady`(): Unit =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
      val channelStore = ChannelFeedStore()
      try {
        ChannelStreamResolver.channelResolverOverrideForTest = { url ->
          ChannelResolutionOutcome.ChannelFound(
            ChannelFeed(
              channelId = "ch_autoplay_1",
              channelUrl = url,
              channelTitle = "World Cinema Hub",
              sourceHost = "cinema.example.org",
              sourceBadge = "Web Channel",
              videos =
                listOf(
                  ChannelVideoItem(
                    id = "ep_first",
                    title = "Opening Short Film",
                    streamOrPageUrl = "https://cdn.example.org/opening.mp4",
                    channelName = "World Cinema Hub",
                  ),
                  ChannelVideoItem(
                    id = "ep_second",
                    title = "Second Feature",
                    streamOrPageUrl = "https://cdn.example.org/second.mp4",
                    channelName = "World Cinema Hub",
                  ),
                ),
            )
          )
        }

        val vm = NetworkStreamViewModel(repository, channelStore)
        val collectJob = launch(Dispatchers.Unconfined) { vm.uiState.collect() }

        vm.onUrlChanged("https://cinema.example.org/@worldhub")
        var openedChannelId: String? = null
        var firstVideoId: String? = null
        var singleStreamVideoId: String? = null
        vm.submitUrl(
          onStreamReady = { singleStreamVideoId = it },
          onChannelReady = { openedChannelId = it },
          onChannelFirstVideoReady = { firstVideoId = it },
        )
        withTimeout(3_000L) { vm.uiState.first { !it.isSubmitting && firstVideoId != null } }

        assertEquals("ch_autoplay_1", openedChannelId)
        assertNotNull(firstVideoId)
        assertNull(singleStreamVideoId)
        val savedFirst = repository.getVideoById(firstVideoId!!)
        assertNotNull(savedFirst)
        assertEquals("https://cdn.example.org/opening.mp4", savedFirst?.uri)
        assertEquals("Opening Short Film", savedFirst?.title)
        assertEquals("World Cinema Hub", savedFirst?.folderName)

        // All videos in the channel (not only the first) must be loaded into local Room DB
        val allSavedStreams = repository.observeAllVideos().first()
        val savedSecond = allSavedStreams.firstOrNull { it.uri == "https://cdn.example.org/second.mp4" }
        assertNotNull(savedSecond)
        assertEquals("Second Feature", savedSecond?.title)
        assertEquals("World Cinema Hub", savedSecond?.folderName)
        collectJob.cancel()
      } finally {
        ChannelStreamResolver.channelResolverOverrideForTest = null
        Dispatchers.resetMain()
      }
      Unit
    }

  @Test
  fun `ChannelStreamResolver extracts universal channels from NextData JSON, data attributes, and alternate RSS link`(): Unit =
    runBlocking {
      val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val acceptThread =
        kotlin.concurrent.thread(isDaemon = true) {
          repeat(5) {
            runCatching {
              server.accept().use { socket ->
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val header = reader.readLine() ?: break
                  if (header.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = socket.getOutputStream()
                when (path) {
                  "/creator/spa-show" -> {
                    val html =
                      """
                      <!doctype html>
                      <html>
                        <head><title>SPA Creator Show</title></head>
                        <body>
                          <script id="__NEXT_DATA__" type="application/json">
                            {"props":{"pageProps":{"videos":[{"title":"Desert Dawn","streamUrl":"http://127.0.0.1:$port/cdn/dawn.mp4","durationSeconds":125},{"title":"Night Canyon","hlsUrl":"http://127.0.0.1:$port/cdn/canyon.m3u8","duration":240}]}}}
                          </script>
                        </body>
                      </html>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  "/creator/data-cards" -> {
                    val html =
                      """
                      <!doctype html>
                      <html>
                        <head><title>Data Card Channel</title></head>
                        <body>
                          <div class="tile" data-video-url="/media/alpha.mp4" data-title="Alpha Clip">Play Alpha</div>
                          <article class="tile" data-mp4="/media/beta.mp4" data-name="Beta Clip">Play Beta</article>
                        </body>
                      </html>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  "/creator/alt-rss" -> {
                    val html =
                      """
                      <!doctype html>
                      <html>
                        <head>
                          <title>Creator With RSS</title>
                          <link rel="alternate" type="application/rss+xml" href="/rss-discovered.xml" />
                        </head>
                        <body><p>Welcome to our studio page.</p></body>
                      </html>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                        .toByteArray()
                    )
                  }
                  "/rss-discovered.xml" -> {
                    val rss =
                      """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <rss version="2.0">
                        <channel>
                          <title>Auto Discovered Feed</title>
                          <item>
                            <title>Episode One</title>
                            <enclosure url="http://127.0.0.1:$port/cdn/ep1.mp4" type="video/mp4" />
                          </item>
                          <item>
                            <title>Episode Two</title>
                            <enclosure url="http://127.0.0.1:$port/cdn/ep2.mp4" type="video/mp4" />
                          </item>
                        </channel>
                      </rss>
                      """.trimIndent()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: application/rss+xml\r\nContent-Length: ${rss.toByteArray().size}\r\nConnection: close\r\n\r\n$rss"
                        .toByteArray()
                    )
                  }
                  else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val spaOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/creator/spa-show")
        assertTrue(spaOutcome is ChannelResolutionOutcome.ChannelFound)
        val spaFeed = (spaOutcome as ChannelResolutionOutcome.ChannelFound).feed
        assertEquals(2, spaFeed.videos.size)
        assertEquals("Desert Dawn", spaFeed.videos[0].title)
        assertEquals("http://127.0.0.1:$port/cdn/canyon.m3u8", spaFeed.videos[1].streamOrPageUrl)

        val dataOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/creator/data-cards")
        assertTrue(dataOutcome is ChannelResolutionOutcome.ChannelFound)
        val dataFeed = (dataOutcome as ChannelResolutionOutcome.ChannelFound).feed
        assertEquals(2, dataFeed.videos.size)
        assertEquals("Alpha Clip", dataFeed.videos[0].title)
        assertEquals("http://127.0.0.1:$port/media/beta.mp4", dataFeed.videos[1].streamOrPageUrl)

        val altRssOutcome = ChannelStreamResolver.resolveChannelOrPlaylist("http://127.0.0.1:$port/creator/alt-rss")
        assertTrue(altRssOutcome is ChannelResolutionOutcome.ChannelFound)
        val altRssFeed = (altRssOutcome as ChannelResolutionOutcome.ChannelFound).feed
        assertEquals("Auto Discovered Feed", altRssFeed.channelTitle)
        assertEquals(2, altRssFeed.videos.size)
      } finally {
        server.close()
        acceptThread.join(1_000L)
      }
      Unit
    }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `NetworkStreamViewModel loads website and YouTube video links into local DB first then plays with strict SW decoder`(): Unit =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
      NetworkStreamResolver.clearResolutionCache()
      val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      var htmlHitCount = 0
      val mp4Header =
        byteArrayOf(
          0x00, 0x00, 0x00, 0x18,
          'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          0x00, 0x00, 0x00, 0x00,
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
        )
      val acceptThread =
        kotlin.concurrent.thread(isDaemon = true) {
          while (!server.isClosed) {
            runCatching {
              server.accept().use { socket ->
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val requestLine = reader.readLine().orEmpty()
                while (true) {
                  val header = reader.readLine() ?: break
                  if (header.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                val out = socket.getOutputStream()
                when (path) {
                  "/watch/ocean-doc" -> {
                    htmlHitCount += 1
                    val html =
                      """
                      <!doctype html>
                      <html>
                        <head>
                          <title>Ocean Documentary</title>
                          <meta property="og:video" content="http://127.0.0.1:$port/cdn/ocean.mp4" />
                        </head>
                        <body><p>Watch Ocean Documentary</p></body>
                      </html>
                      """.trimIndent()
                    val bodyBytes = html.toByteArray()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(bodyBytes)
                  }
                  "/cdn/ocean.mp4" -> {
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Header.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(mp4Header)
                  }
                  else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                  }
                }
                out.flush()
              }
            }
          }
        }

      try {
        val vm = NetworkStreamViewModel(repository, ChannelFeedStore())
        val collectJob = launch(Dispatchers.Unconfined) { vm.uiState.collect() }

        // 1. Submit generic website link -> resolves metadata into local DB BEFORE callback
        val webUrl = "http://127.0.0.1:$port/watch/ocean-doc"
        vm.onUrlChanged(webUrl)
        var webSavedId: String? = null
        vm.submitUrl(
          onStreamReady = { webSavedId = it },
          onChannelReady = {},
        )
        withTimeout(5_000L) { vm.uiState.first { !it.isSubmitting && webSavedId != null } }

        val webDbItem = repository.getVideoById(webSavedId!!)
        assertNotNull(webDbItem)
        assertEquals("Ocean Documentary", webDbItem?.title)
        assertEquals(VideoSourceType.NETWORK_STREAM, webDbItem?.sourceType)

        // 2. Submit YouTube watch link -> pre-resolves metadata into local DB BEFORE callback
        NetworkStreamResolver.resolverOverrideForTest = { url ->
          ResolvedNetworkStream(
            originalUrl = url,
            resolvedUrl = "http://127.0.0.1:$port/cdn/ocean.mp4",
            media3MimeType = null,
            containerMimeType = "video/mp4",
            resolvedTitle = "Live Concert 4K",
            resolvedAuthor = "Music Vault",
            resolvedDurationMs = 185_000L,
          )
        }
        vm.onUrlChanged("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        var ytSavedId: String? = null
        vm.submitUrl(
          onStreamReady = { ytSavedId = it },
          onChannelReady = {},
        )
        withTimeout(5_000L) { vm.uiState.first { !it.isSubmitting && ytSavedId != null } }

        val ytDbItem = repository.getVideoById(ytSavedId!!)
        assertNotNull(ytDbItem)
        assertEquals("Live Concert 4K", ytDbItem?.title)
        assertEquals("YouTube • Music Vault", ytDbItem?.folderName)
        assertEquals(185_000L, ytDbItem?.durationMs)

        collectJob.cancel()
        Dispatchers.resetMain()

        // 3. Play both DB-saved entries on PlayerViewModel (real Android Main looper) using strict SW decoder
        val hitsBeforePlayer = htmlHitCount
        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val settingsRepo = FakeStreamSettingsRepository().apply { setPreferSoftwareDecoder(false) }
        val playerVm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = settingsRepo,
            externalSubtitleDiscovery = ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )
        playerVm.onPlayerScreenEntered()
        // Temporarily clear override so web link exercises cached resolution (0 extra HTML hits)
        val ytOverride = NetworkStreamResolver.resolverOverrideForTest
        NetworkStreamResolver.resolverOverrideForTest = null
        playerVm.loadAndPlay(
          videoId = webSavedId!!,
          playlistId = null,
          forceSoftwareDecoder = true,
        )
        val webPlaybackState =
          awaitPlayerUiState(playerVm) { state ->
            !state.isLoadingSource && state.playback.currentVideo?.id == webSavedId
          }
        assertEquals(webSavedId, webPlaybackState.playback.currentVideo?.id)
        assertEquals(hitsBeforePlayer, htmlHitCount)
        assertTrue(playerManager.isPreferringSoftwareDecoder())
        assertTrue(playerManager.isStrictSoftwareDecoder())

        NetworkStreamResolver.resolverOverrideForTest = ytOverride
        playerVm.loadAndPlay(
          videoId = ytSavedId!!,
          playlistId = null,
          forceSoftwareDecoder = true,
        )
        val ytPlaybackState =
          awaitPlayerUiState(playerVm) { state ->
            !state.isLoadingSource && state.playback.currentVideo?.id == ytSavedId
          }
        assertEquals(ytSavedId, ytPlaybackState.playback.currentVideo?.id)
        assertTrue(playerManager.isPreferringSoftwareDecoder())
        assertTrue(playerManager.isStrictSoftwareDecoder())
      } finally {
        NetworkStreamResolver.resolverOverrideForTest = null
        NetworkStreamResolver.clearResolutionCache()
        server.close()
        acceptThread.join(1_000L)
        Dispatchers.resetMain()
      }
      Unit
    }

  @Test
  fun `AddNetworkStreamUseCase loads entire channel batch into local Room database`(): Unit =
    runBlocking {
      try {
        ChannelStreamResolver.channelResolverOverrideForTest = { url ->
          ChannelResolutionOutcome.ChannelFound(
            ChannelFeed(
              channelId = "yt_ch_db_1",
              channelUrl = url,
              channelTitle = "Aura Science",
              sourceHost = "www.youtube.com",
              sourceBadge = "YouTube Channel",
              videos =
                listOf(
                  ChannelVideoItem(
                    id = "s1",
                    title = "Quantum Intro",
                    streamOrPageUrl = "https://www.youtube.com/watch?v=abc123def01",
                    durationMs = 95_000L,
                    channelName = "Aura Science",
                  ),
                  ChannelVideoItem(
                    id = "s2",
                    title = "Entanglement Lab",
                    streamOrPageUrl = "https://www.youtube.com/watch?v=xyz789ghi02",
                    durationMs = 210_000L,
                    channelName = "Aura Science",
                  ),
                ),
            )
          )
        }
        val useCase = com.example.domain.usecase.AddNetworkStreamUseCase(repository)
        val result = useCase("https://www.youtube.com/@aurascience", null)
        assertTrue(result is AppResult.Success)
        val allInDb = repository.observeAllVideos().first()
        val first = allInDb.firstOrNull { it.uri == "https://www.youtube.com/watch?v=abc123def01" }
        val second = allInDb.firstOrNull { it.uri == "https://www.youtube.com/watch?v=xyz789ghi02" }
        assertNotNull(first)
        assertNotNull(second)
        assertEquals("YouTube • Aura Science", first?.folderName)
        assertEquals("YouTube • Aura Science", second?.folderName)
        assertEquals(95_000L, first?.durationMs)
        assertEquals(210_000L, second?.durationMs)
      } finally {
        ChannelStreamResolver.channelResolverOverrideForTest = null
      }
      Unit
    }

  @Test
  fun `FacebookStreamResolver parseVideoRef supports watch reel video share and fb watch while excluding page tabs`() {
    val watchRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://www.facebook.com/watch/?v=1234567890123")
    assertNotNull(watchRef)
    assertEquals("1234567890123", watchRef?.videoId)
    assertEquals(com.example.player.FacebookVideoKind.WATCH, watchRef?.kind)

    val reelRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://m.facebook.com/reel/9876543210987")
    assertNotNull(reelRef)
    assertEquals("9876543210987", reelRef?.videoId)
    assertEquals(com.example.player.FacebookVideoKind.REEL, reelRef?.kind)

    val pageVideoRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://web.facebook.com/natgeo/videos/555666777888")
    assertNotNull(pageVideoRef)
    assertEquals("555666777888", pageVideoRef?.videoId)
    assertEquals(com.example.player.FacebookVideoKind.VIDEO, pageVideoRef?.kind)

    val shareRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://www.facebook.com/share/r/AbCdEfGh12/")
    assertNotNull(shareRef)
    assertEquals("AbCdEfGh12", shareRef?.videoId)
    assertEquals(com.example.player.FacebookVideoKind.SHARE, shareRef?.kind)

    val fbWatchRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://fb.watch/xYz123AbC/")
    assertNotNull(fbWatchRef)
    assertEquals("xYz123AbC", fbWatchRef?.videoId)

    val channelTabRef = com.example.player.FacebookStreamResolver.parseVideoRef("https://www.facebook.com/natgeo/videos")
    assertNull(channelTabRef)

    val validatedFb = NetworkStreamUrlValidator.validate("https://www.facebook.com/reel/9876543210987") as StreamUrlValidationResult.Valid
    assertEquals(StreamProtocol.FACEBOOK, validatedFb.protocol)
    assertEquals("Facebook", NetworkStreamUrlValidator.detectProtocolBadge(validatedFb.normalizedUrl))
    assertEquals("Facebook Reel (9876543210987)", validatedFb.suggestedTitle)
  }

  @Test
  fun `FacebookStreamResolver extracts HD SD fbcdn MP4 streams title author duration and DASH pair`() {
    val html =
      """
      <!doctype html>
      <html>
        <head>
          <meta property="og:title" content="Sunset Drone Aerials | Facebook" />
          <title>Sunset Drone Aerials | Facebook</title>
        </head>
        <body>
          <script>
            {"owner":{"name":"Skyline Studio"},"playable_duration_in_ms":94500,
             "browser_native_hd_url":"https:\/\/video.fdac14-1.fna.fbcdn.net\/v\/t42.1790-2\/hd_video.mp4?efg=eyJ2ZW5jb2RlX3RhZyI6InN2ZV9oZCJ9\u0026oh=abc123",
             "browser_native_sd_url":"https:\/\/video.fdac14-1.fna.fbcdn.net\/v\/t42.1790-2\/sd_video.mp4?oh=def456",
             "dash_manifest":"<MPD><Period><AdaptationSet contentType=\"video\" mimeType=\"video\/mp4\"><Representation bandwidth=\"2400000\"><BaseURL>https:\/\/video.fbcdn.net\/dash_1080.mp4<\/BaseURL><\/Representation><\/AdaptationSet><AdaptationSet contentType=\"audio\" mimeType=\"audio\/mp4\"><Representation bandwidth=\"128000\"><BaseURL>https:\/\/video.fbcdn.net\/dash_audio.mp4<\/BaseURL><\/Representation><\/AdaptationSet><\/Period><\/MPD>"}
          </script>
        </body>
      </html>
      """.trimIndent()

    val extracted =
      com.example.player.FacebookStreamResolver.extractFacebookStreamCandidates(
        html = html,
        pageUrl = "https://www.facebook.com/watch/?v=1234567890",
      )

    assertEquals("Sunset Drone Aerials", extracted.title)
    assertEquals("Skyline Studio", extracted.author)
    assertEquals(94_500L, extracted.durationMs)
    assertFalse(extracted.sawLoginWall)
    assertTrue(extracted.candidates.size >= 3)
    assertEquals(
      "https://video.fdac14-1.fna.fbcdn.net/v/t42.1790-2/hd_video.mp4?efg=eyJ2ZW5jb2RlX3RhZyI6InN2ZV9oZCJ9&oh=abc123",
      extracted.candidates.first().url,
    )
    assertEquals(
      "https://video.fdac14-1.fna.fbcdn.net/v/t42.1790-2/sd_video.mp4?oh=def456",
      extracted.candidates[1].url,
    )
    val dashCandidate = extracted.candidates.firstOrNull { it.sourceTag == "fb_dash_hd" }
    assertNotNull(dashCandidate)
    assertEquals("https://video.fbcdn.net/dash_1080.mp4", dashCandidate?.url)
    assertEquals("https://video.fbcdn.net/dash_audio.mp4", dashCandidate?.companionAudioUrl)
  }

  @Test
  fun `FacebookStreamResolver detects login wall cleanly without bypassing access`() {
    val loginHtml =
      """
      <html><head><title>Log into Facebook</title></head>
      <body><form id="login_form"><input type="password" /></form><div>You must log in to continue.</div></body></html>
      """.trimIndent()
    val extracted =
      com.example.player.FacebookStreamResolver.extractFacebookStreamCandidates(
        html = loginHtml,
        pageUrl = "https://www.facebook.com/login/?next=https%3A%2F%2Fwww.facebook.com%2Fwatch%2F%3Fv%3D999",
      )
    assertTrue(extracted.candidates.isEmpty())
    assertTrue(extracted.sawLoginWall)
  }

  @Test
  fun `Facebook video submits DB-first and plays with strict SW decoder via NetworkStreamViewModel and PlayerViewModel`(): Unit =
    runBlocking {
      val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val mp4Sample =
        byteArrayOf(
          0x00, 0x00, 0x00, 0x18,
          'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
          'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
          0x00, 0x00, 0x02, 0x00,
          'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte(),
        )
      val acceptThread =
        Thread {
          while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: Exception) { break }
            Thread {
              try {
                socket.use { s ->
                  val reader = s.getInputStream().bufferedReader()
                  val requestLine = reader.readLine() ?: return@Thread
                  while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                  }
                  val path = requestLine.split(" ").getOrNull(1).orEmpty()
                  val out = s.getOutputStream()
                  if (path.startsWith("/watch") || path.startsWith("/plugins/video.php")) {
                    val html =
                      """
                      <html>
                        <head><meta property="og:title" content="River Rapids Reel | Facebook" /></head>
                        <body>
                          <script>
                            {"owner":{"name":"Adventure Daily"},"playable_duration_in_ms":42000,
                             "playable_url_quality_hd":"http://127.0.0.1:$port/fbcdn/rapids_hd.mp4",
                             "playable_url":"http://127.0.0.1:$port/fbcdn/rapids_sd.mp4"}
                          </script>
                        </body>
                      </html>
                      """.trimIndent().toByteArray()
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(html)
                  } else {
                    out.write(
                      "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Sample.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                    )
                    out.write(mp4Sample)
                  }
                  out.flush()
                }
              } catch (_: Exception) {}
            }.start()
          }
        }.apply { isDaemon = true; start() }

      try {
        NetworkStreamResolver.clearResolutionCache()
        val fbWatchUrl = "http://127.0.0.1:$port/watch/?v=1122334455"
        // Verify FacebookStreamResolver parses the escaped HTML from local server directly
        com.example.player.FacebookStreamResolver.embedBaseUrlOverrideForTest = "http://127.0.0.1:$port/plugins/video.php"
        val resolvedDirect =
          com.example.player.FacebookStreamResolver.resolve(fbWatchUrl)
        assertNull(resolvedDirect.resolutionError)
        assertEquals("http://127.0.0.1:$port/fbcdn/rapids_hd.mp4", resolvedDirect.resolvedUrl)
        assertEquals("River Rapids Reel", resolvedDirect.resolvedTitle)
        assertEquals("Adventure Daily", resolvedDirect.resolvedAuthor)
        assertEquals(42_000L, resolvedDirect.resolvedDurationMs)
        assertEquals("https://www.facebook.com/", resolvedDirect.requestHeaders["Referer"])

        // Verify ChannelStreamResolver excludes single Facebook video and extracts public page video feed
        val singleChannelCheck =
          ChannelStreamResolver.resolveChannelOrPlaylist("https://www.facebook.com/watch/?v=1122334455")
        assertTrue(singleChannelCheck is ChannelResolutionOutcome.NotAChannel)

        val fbChannelHtml =
          """
          <html><head><meta property="og:title" content="Nature Clips | Facebook" /></head><body>
          <a href="https://www.facebook.com/NatureClips/videos/111222333444/">Clip 1</a>
          <a href="https://www.facebook.com/reel/555666777888/">Clip 2</a>
          </body></html>
          """.trimIndent()
        val fbChannelOutcome =
          ChannelStreamResolver.extractGenericChannelFromHtml(
            html = fbChannelHtml,
            pageUrl = "https://www.facebook.com/NatureClips/videos",
            host = "www.facebook.com",
          )
        assertTrue(fbChannelOutcome is ChannelResolutionOutcome.ChannelFound)
        assertEquals(2, (fbChannelOutcome as ChannelResolutionOutcome.ChannelFound).feed.videos.size)

        // End-to-end DB-first save + strict SW playback via ViewModels
        Dispatchers.setMain(Dispatchers.Unconfined)
        val fbPageUrl = "https://www.facebook.com/watch/?v=1122334455"
        com.example.player.FacebookStreamResolver.resolverOverrideForTest = { url, _ ->
          resolvedDirect.copy(originalUrl = url)
        }
        val streamVm = NetworkStreamViewModel(repository)
        val collectJob = launch { streamVm.uiState.collect {} }
        streamVm.onUrlChanged(fbPageUrl)
        var savedId: String? = null
        streamVm.submitUrl(
          onStreamReady = { savedId = it },
          onChannelReady = {},
        )
        withTimeout(5_000L) { streamVm.uiState.first { !it.isSubmitting && savedId != null } }

        val savedDb = repository.getVideoById(savedId!!)
        assertNotNull(savedDb)
        assertEquals("River Rapids Reel", savedDb?.title)
        assertEquals("Facebook • Adventure Daily", savedDb?.folderName)
        assertEquals(42_000L, savedDb?.durationMs)

        collectJob.cancel()
        Dispatchers.resetMain()

        val playlistRepo =
          PlaylistRepositoryImpl(
            playlistDao = database.playlistDao(),
            errorHandler = ErrorHandler(),
            ioDispatcher = Dispatchers.Unconfined,
          )
        val settingsRepo = FakeStreamSettingsRepository().apply { setPreferSoftwareDecoder(false) }
        val playerVm =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = repository,
            playlistRepository = playlistRepo,
            settingsRepository = settingsRepo,
            externalSubtitleDiscovery = ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repository),
          )
        playerVm.onPlayerScreenEntered()
        playerVm.loadAndPlay(
          videoId = savedId!!,
          playlistId = null,
          forceSoftwareDecoder = true,
        )
        val playbackState =
          awaitPlayerUiState(playerVm) { state ->
            !state.isLoadingSource && state.playback.currentVideo?.id == savedId
          }
        assertEquals(savedId, playbackState.playback.currentVideo?.id)
        assertTrue(playerManager.isPreferringSoftwareDecoder())
        assertTrue(playerManager.isStrictSoftwareDecoder())
      } finally {
        com.example.player.FacebookStreamResolver.resolverOverrideForTest = null
        com.example.player.FacebookStreamResolver.embedBaseUrlOverrideForTest = null
        NetworkStreamResolver.clearResolutionCache()
        server.close()
        acceptThread.join(1_000L)
        Dispatchers.resetMain()
      }
      Unit
    }

  @Test
  fun `Facebook canonical redirect, dash H264 preference, audio-only filtering, and live SD promotion work`() =
    runBlocking {
      // 1. Meta-refresh / canonical ID discovery + embed redirect unwrap
      assertEquals(
        "https://www.facebook.com/watch/?v=9988776655",
        com.example.player.FacebookStreamResolver.unwrapFacebookLinkRedirect(
          "https://www.facebook.com/video/embed?video_id=9988776655",
        ),
      )
      val redirectHtml =
        """
        <html><head>
          <meta http-equiv="refresh" content="0;url=https://www.facebook.com/watch/?v=4455667788" />
        </head><body></body></html>
        """.trimIndent()
      val redirectExtracted =
        com.example.player.FacebookStreamResolver.extractFacebookStreamCandidates(
          html = redirectHtml,
          pageUrl = "https://fb.watch/abc123/",
        )
      assertEquals("https://www.facebook.com/watch/?v=4455667788", redirectExtracted.discoveredCanonicalUrl)

      // 2. Audio-only filtering (base_url / efg / bytestart) + H.264 preference over AV1 in dash_manifest_xml_string
      val audioEfg =
        java.util.Base64.getEncoder().encodeToString("""{"vencode_tag":"dash_audio_heaac"}""".toByteArray())
      val av1Url = "https://video.fbcdn.net/v/av1_720.mp4"
      val h264Url = "https://video.fbcdn.net/v/h264_720.mp4"
      val audioUrl = "https://video.fbcdn.net/v/audio_only.mp4"
      val dashXml =
        """<MPD><Period><AdaptationSet mimeType="video/mp4">""" +
          """<Representation id="1" codecs="av01.0.05M.08" height="720"><BaseURL>$av1Url</BaseURL></Representation>""" +
          """<Representation id="2" codecs="avc1.4d401f" height="720"><BaseURL>$h264Url</BaseURL></Representation>""" +
          """</AdaptationSet><AdaptationSet mimeType="audio/mp4">""" +
          """<Representation id="3" codecs="mp4a.40.2"><BaseURL>$audioUrl</BaseURL></Representation>""" +
          """</AdaptationSet></Period></MPD>"""
      val escapedDashXml = dashXml.replace("\"", "\\\"").replace("/", "\\/")
      val mixedHtml =
        """
        <script>
          {"base_url":"https:\/\/video.fbcdn.net\/v\/chunk.mp4?bytestart=0&byteend=999",
           "src":"https:\/\/video.fbcdn.net\/v\/efg_audio.mp4?efg=$audioEfg",
           "dash_manifest_xml_string":"$escapedDashXml"}
        </script>
        """.trimIndent()
      val dashExtracted =
        com.example.player.FacebookStreamResolver.extractFacebookStreamCandidates(
          html = mixedHtml,
          pageUrl = "https://www.facebook.com/watch/?v=4455667788",
        )
      assertTrue(dashExtracted.candidates.none { it.url.contains("chunk.mp4") })
      assertTrue(dashExtracted.candidates.none { it.url.contains("efg_audio.mp4") })
      assertTrue(dashExtracted.candidates.none { it.url == audioUrl })
      val topCandidate = dashExtracted.candidates.maxByOrNull { it.priority }
      assertEquals(h264Url, topCandidate?.url)
      assertEquals(audioUrl, topCandidate?.companionAudioUrl)

      // 3. Live candidate verification promotes reachable SD URL when HD returns 403
      val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
      val port = server.localPort
      val hdUrl = "http://127.0.0.1:$port/fbcdn/dead_hd.mp4"
      val sdUrl = "http://127.0.0.1:$port/fbcdn/live_sd.mp4"
      val acceptThread =
        Thread {
          while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: Exception) { break }
            Thread {
              try {
                socket.use { s ->
                  val reader = s.getInputStream().bufferedReader()
                  reader.readLine() ?: return@Thread
                  while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                  }
                  val html =
                    """
                    <html><body><script>
                      {"playable_url_quality_hd":"$hdUrl","playable_url":"$sdUrl"}
                    </script></body></html>
                    """.trimIndent().toByteArray()
                  val out = s.getOutputStream()
                  out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n"
                      .toByteArray(),
                  )
                  out.write(html)
                  out.flush()
                }
              } catch (_: Exception) {}
            }.start()
          }
        }.apply { isDaemon = true; start() }

      try {
        com.example.player.FacebookStreamResolver.embedBaseUrlOverrideForTest =
          "http://127.0.0.1:$port/plugins/video.php"
        com.example.player.FacebookStreamResolver.candidateVerifierOverrideForTest = { url, _ ->
          url == sdUrl
        }
        val resolved =
          com.example.player.FacebookStreamResolver.resolve("http://127.0.0.1:$port/watch/?v=4455667788")
        assertNull(resolved.resolutionError)
        assertEquals(sdUrl, resolved.resolvedUrl)
      } finally {
        com.example.player.FacebookStreamResolver.embedBaseUrlOverrideForTest = null
        com.example.player.FacebookStreamResolver.candidateVerifierOverrideForTest = null
        server.close()
        acceptThread.join(1_000L)
      }
      Unit
    }

  @Test
  fun `AuraStreamHeaderRegistry preserves headers across Facebook Dailymotion and Vimeo CDN hops`() {
    AuraStreamHeaderRegistry.clear()
    try {
      AuraStreamHeaderRegistry.registerStreamHeaders(
        urls =
          listOf(
            "https://video-sin6-2.xx.fbcdn.net/v/t42.mp4",
            "https://vod3.cf.dmcdn.net/sec2/master.m3u8",
            "https://vod-progressive.akamaized.net/vimeo.mp4",
            "https://skyfire.vimeocdn.com/seg1.m4s",
          ),
        headers = mapOf("Referer" to "https://www.example-ref.test/", "User-Agent" to "TestUA/1.0"),
      )
      assertEquals(
        "https://www.example-ref.test/",
        AuraStreamHeaderRegistry.headersForUri("https://video-kul1-1.xx.fbcdn.net/other/chunk.mp4")["Referer"],
      )
      assertEquals(
        "https://www.example-ref.test/",
        AuraStreamHeaderRegistry.headersForUri("https://proxy-01.dmcdn.net/video/seg2.ts")["Referer"],
      )
      assertEquals(
        "https://www.example-ref.test/",
        AuraStreamHeaderRegistry.headersForUri("https://123vod-adaptive.vimeocdn.com/exp/seg3.m4s")["Referer"],
      )
    } finally {
      AuraStreamHeaderRegistry.clear()
    }
  }

  @Test
  fun `ChannelStreamResolver excludes single Vimeo Dailymotion dai_ly and PeerTube video links`() =
    runBlocking {
      val singleVideoUrls =
        listOf(
          "https://vimeo.com/76979871",
          "https://player.vimeo.com/video/76979871",
          "https://www.dailymotion.com/video/x84sh87",
          "https://dai.ly/x84sh87",
          "https://tilvids.com/w/12345abcde",
          "https://peertube.example.org/videos/watch/01234567-89ab-cdef-0123-456789abcdef",
        )
      for (url in singleVideoUrls) {
        val outcome = ChannelStreamResolver.resolveChannelOrPlaylist(url)
        assertTrue(
          "Expected NotAChannel for $url but got $outcome",
          outcome is ChannelResolutionOutcome.NotAChannel,
        )
      }
    }

  private class FakeStreamSettingsRepository : SettingsRepository {
    private val flow = MutableStateFlow(PlaybackSettings())
    override val settings: Flow<PlaybackSettings> = flow
    override suspend fun setThemeMode(mode: ThemeMode) { flow.value = flow.value.copy(themeMode = mode) }
    override suspend fun setDynamicColor(enabled: Boolean) { flow.value = flow.value.copy(dynamicColor = enabled) }
    override suspend fun setDefaultPlaybackSpeed(speed: Float) { flow.value = flow.value.copy(defaultPlaybackSpeed = speed) }
    override suspend fun setResumePlayback(enabled: Boolean) { flow.value = flow.value.copy(resumePlayback = enabled) }
    override suspend fun setAutoPlayNext(enabled: Boolean) { flow.value = flow.value.copy(autoPlayNext = enabled) }
    override suspend fun setBackgroundAudioPlayback(enabled: Boolean) { flow.value = flow.value.copy(backgroundAudioPlayback = enabled) }
    override suspend fun setAutoEnterPipOnHome(enabled: Boolean) { flow.value = flow.value.copy(autoEnterPipOnHome = enabled) }
    override suspend fun setDefaultAspectMode(mode: AspectResizeMode) { flow.value = flow.value.copy(defaultAspectMode = mode) }
    override suspend fun setDoubleTapSeekSeconds(seconds: Int) { flow.value = flow.value.copy(doubleTapSeekSeconds = seconds) }
    override suspend fun setControlsAutoHideSeconds(seconds: Int) { flow.value = flow.value.copy(controlsAutoHideSeconds = seconds) }
    override suspend fun setLibraryLayoutMode(mode: LibraryLayoutMode) { flow.value = flow.value.copy(libraryLayoutMode = mode) }
    override suspend fun setDefaultSortOption(option: VideoSortOption) { flow.value = flow.value.copy(defaultSortOption = option) }
    override suspend fun setGestureControlsEnabled(enabled: Boolean) { flow.value = flow.value.copy(gestureControlsEnabled = enabled) }
    override suspend fun setGestureSensitivity(sensitivity: GestureSensitivity) { flow.value = flow.value.copy(gestureSensitivity = sensitivity) }
    override suspend fun setLongPressSpeed(speed: Float) { flow.value = flow.value.copy(longPressSpeed = speed) }
    override suspend fun setRememberBrightness(enabled: Boolean) { flow.value = flow.value.copy(rememberBrightness = enabled) }
    override suspend fun setPreferredBrightness(brightness: Float) { flow.value = flow.value.copy(preferredBrightness = brightness) }
    override suspend fun setSubtitlesEnabled(enabled: Boolean) { flow.value = flow.value.copy(subtitlesEnabled = enabled) }
    override suspend fun setSubtitleFontSize(fontSize: SubtitleFontSize) { flow.value = flow.value.copy(subtitleFontSize = fontSize) }
    override suspend fun setSubtitleTextColor(textColor: SubtitleTextColor) { flow.value = flow.value.copy(subtitleTextColor = textColor) }
    override suspend fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) { flow.value = flow.value.copy(subtitleBackgroundStyle = style) }
    override suspend fun setPreferredAudioLanguage(languageCode: String?) { flow.value = flow.value.copy(preferredAudioLanguage = languageCode) }
    override suspend fun setPreferSoftwareDecoder(enabled: Boolean) { flow.value = flow.value.copy(preferSoftwareDecoder = enabled) }
    override suspend fun resetToDefaults() { flow.value = PlaybackSettings() }
  }
}
