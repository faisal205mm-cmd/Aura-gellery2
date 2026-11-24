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
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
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
import com.example.player.YouTubeUrlParser
import com.example.ui.player.PlayerViewModel
import com.example.ui.stream.NetworkStreamViewModel
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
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
    assertTrue(NetworkStreamUrlValidator.validate("https://example.com/index.html") is StreamUrlValidationResult.Invalid)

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

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `PlayerViewModel loads YouTube stream into YouTubePlaybackState handles embed fallback and persists progress`() =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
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
        val collectJob = launch(Dispatchers.Unconfined) { vm.uiState.collect() }

        vm.loadAndPlay(youtubeVideo.id, playlistId = null)
        val loaded = withTimeout(3_000L) { vm.uiState.first { it.youTubePlayback != null } }
        assertEquals("M7lc1UVf-VE", loaded.youTubePlayback?.videoRef?.videoId)
        assertEquals(20_000L, loaded.youTubePlayback?.currentPositionMs)
        assertFalse(loaded.isLoadingSource)

        vm.onYouTubeReady()
        vm.onYouTubeProgress(positionMs = 42_000L, durationMs = 240_000L, title = "YouTube API Demo")
        val updated =
          withTimeout(3_000L) {
            vm.uiState.first { it.youTubePlayback?.resolvedTitle == "YouTube API Demo" }
          }
        assertEquals(42_000L, updated.youTubePlayback?.currentPositionMs)
        assertEquals(240_000L, updated.youTubePlayback?.durationMs)

        // Restricted embed error 150 automatically switches to Mobile Web fallback
        vm.onYouTubeEmbedError(150)
        val fallbackState =
          withTimeout(3_000L) {
            vm.uiState.first { it.youTubePlayback?.fallbackToMobileWeb == true }
          }
        assertNull(fallbackState.youTubePlayback?.errorMessage)

        vm.onLeavePlayer(preservePlayer = false)
        val cleared = withTimeout(3_000L) { vm.uiState.first { it.youTubePlayback == null } }
        assertNull(cleared.youTubePlayback)

        collectJob.cancel()
      } finally {
        Dispatchers.resetMain()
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
