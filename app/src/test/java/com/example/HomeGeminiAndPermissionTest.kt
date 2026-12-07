package com.example

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiStreamEvent
import com.example.ai.GeminiVideoContext
import com.example.ai.VideoAiAssistant
import com.example.ai.VideoFrameSampler
import com.example.database.AuraDatabase
import com.example.domain.model.AiProvider
import com.example.domain.model.AiProviderSettingsState
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.GestureSensitivity
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.PlaybackSettings
import com.example.domain.model.ProviderCredentialEntry
import com.example.domain.model.SubtitleBackgroundStyle
import com.example.domain.model.SubtitleFontSize
import com.example.domain.model.SubtitleTextColor
import com.example.domain.model.ThemeMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.domain.model.VideoSortOption
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.AiProviderConfigRepository
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.VideoRepository
import com.example.domain.usecase.ImportLocalVideosUseCase
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaStoreVideoDataSource
import com.example.media.StreamDownloadResult
import com.example.media.StreamDownloadStatus
import com.example.media.StreamGalleryDownloader
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.ChannelFeed
import com.example.player.ChannelFeedStore
import com.example.player.ChannelVideoItem
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.PlayerModule
import com.example.player.ResolvedNetworkStream
import com.example.ui.HomePlaybackRequest
import com.example.ui.MainViewModel
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import java.io.File
import java.net.ServerSocket
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeGeminiAndPermissionTest {

  @get:Rule val composeTestRule = createComposeRule()

  private lateinit var context: Context
  private lateinit var database: AuraDatabase
  private lateinit var playerManager: AuraPlayerManager
  private lateinit var videoRepository: FakeVideoRepository
  private lateinit var playlistRepository: FakePlaylistRepository
  private lateinit var settingsRepository: FakeSettingsRepository
  private lateinit var syncManager: MediaLibrarySyncManager
  private lateinit var fakeAiAssistant: FakeVideoAiAssistant
  private lateinit var homeViewModel: HomeViewModel

  private val sampleVideos =
    listOf(
      VideoItem(
        id = "vid_1",
        uri = "content://media/external/video/media/1",
        title = "Sunset_Drone.mp4",
        folderName = "Downloads",
        durationMs = 60_000L,
        width = 1280,
        height = 720,
        sizeBytes = 12_000_000L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.MEDIASTORE,
        dateAddedMs = 1_700_000_000_000L,
      ),
      VideoItem(
        id = "vid_2",
        uri = "content://media/external/video/media/2",
        title = "Tutorial_Clip.mkv",
        folderName = "Downloads",
        durationMs = 95_000L,
        width = 1920,
        height = 1080,
        sizeBytes = 25_000_000L,
        mimeType = "video/x-matroska",
        sourceType = VideoSourceType.MEDIASTORE,
        dateAddedMs = 1_700_000_100_000L,
      ),
      VideoItem(
        id = "vid_3",
        uri = "content://media/external/video/media/3",
        title = "Camera_Walk.mp4",
        folderName = "Camera",
        durationMs = 30_000L,
        width = 1280,
        height = 720,
        sizeBytes = 8_000_000L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.MEDIASTORE,
        dateAddedMs = 1_700_000_200_000L,
      ),
    )

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    database =
      Room.inMemoryDatabaseBuilder(context, AuraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val codecSelector = AuraMediaCodecSelector()
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    playerManager = AuraPlayerManager(factory, codecSelector, ErrorHandler())
    videoRepository = FakeVideoRepository(sampleVideos)
    playlistRepository = FakePlaylistRepository()
    settingsRepository = FakeSettingsRepository()
    val mediaStoreDataSource = MediaStoreVideoDataSource(context, Dispatchers.IO)
    syncManager = MediaLibrarySyncManager(context, videoRepository, mediaStoreDataSource)
    fakeAiAssistant = FakeVideoAiAssistant()

    homeViewModel =
      HomeViewModel(
        playerManager = playerManager,
        videoRepository = videoRepository,
        playlistRepository = playlistRepository,
        settingsRepository = settingsRepository,
        mediaLibrarySyncManager = syncManager,
        externalSubtitleDiscovery =
          ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
        savePlaybackProgressUseCase = SavePlaybackProgressUseCase(videoRepository),
        toggleFavoriteUseCase = ToggleFavoriteUseCase(videoRepository),
        videoFrameSampler = VideoFrameSampler(context),
        videoAiAssistant = fakeAiAssistant,
        aiProviderConfigRepository = FakeAiProviderConfigRepository(),
        streamGalleryDownloader = StreamGalleryDownloader(context, videoRepository),
      )
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
    database.close()
    shadowOf(Looper.getMainLooper()).idle()
  }

  private suspend fun drainCoroutinesAndLooper() {
    repeat(6) {
      delay(35L)
      shadowOf(Looper.getMainLooper()).idle()
    }
  }

  @Test
  fun `HomeViewModel starts completely cleared with no active video or Gemini panel open`() {
    val state = homeViewModel.uiState.value
    assertNull(state.activeVideo)
    assertFalse(state.isGeminiOpen)
    assertTrue(state.geminiMessages.isEmpty())
    assertNull(state.geminiError)
  }

  @Test
  fun `clicking folder video loads folder queue directly onto Home and close returns to cleared state`() =
    runBlocking {
      homeViewModel.loadVideoForHome(
        HomePlaybackRequest(videoId = "vid_1", folderName = "Downloads")
      )
      drainCoroutinesAndLooper()

      val state = homeViewModel.uiState.value
      assertNotNull(state.activeVideo)
      assertEquals("vid_1", state.activeVideo?.id)
      assertEquals("Sunset_Drone.mp4", state.activeVideo?.title)
      assertEquals(listOf("vid_1", "vid_2"), state.playback.queue.map { it.id })

      homeViewModel.closeActiveVideo()
      drainCoroutinesAndLooper()

      val cleared = homeViewModel.uiState.value
      assertNull(cleared.activeVideo)
      assertFalse(cleared.isGeminiOpen)
      assertNull(playerManager.currentPlayer)
    }

  @Test
  fun `toggling Gemini bar and asking questions streams answer with active video context`() =
    runBlocking {
      homeViewModel.loadVideoForHome(
        HomePlaybackRequest(videoId = "vid_1", folderName = "Downloads")
      )
      drainCoroutinesAndLooper()

      assertFalse(homeViewModel.uiState.value.isGeminiOpen)
      homeViewModel.toggleGeminiBar()
      drainCoroutinesAndLooper()
      assertTrue(homeViewModel.uiState.value.isGeminiOpen)

      fakeAiAssistant.eventsToEmit =
        listOf(
          GeminiStreamEvent.Streaming("This video "),
          GeminiStreamEvent.Completed("This video shows an aerial sunset clip."),
        )

      homeViewModel.sendGeminiQuestion("What is in this video?")
      drainCoroutinesAndLooper()

      val state = homeViewModel.uiState.value
      assertFalse(state.isGeminiStreaming)
      assertNull(state.geminiError)
      assertEquals(2, state.geminiMessages.size)
      assertTrue(state.geminiMessages[0].isUser)
      assertEquals("What is in this video?", state.geminiMessages[0].text)
      assertFalse(state.geminiMessages[1].isUser)
      assertEquals("This video shows an aerial sunset clip.", state.geminiMessages[1].text)
      assertEquals("vid_1", fakeAiAssistant.lastVideoContext?.video?.id)
      assertEquals("What is in this video?", fakeAiAssistant.lastQuestion)
    }

  @Test
  fun `Gemini API failure surfaces real error state without generating fake response`() =
    runBlocking {
      homeViewModel.loadVideoForHome(
        HomePlaybackRequest(videoId = "vid_2", folderName = "Downloads")
      )
      drainCoroutinesAndLooper()

      fakeAiAssistant.eventsToEmit =
        listOf(GeminiStreamEvent.Error("Network unreachable while contacting Gemini"))

      homeViewModel.sendGeminiQuestion("Explain Quantum Computing")
      drainCoroutinesAndLooper()

      val state = homeViewModel.uiState.value
      assertFalse(state.isGeminiStreaming)
      assertEquals("Network unreachable while contacting Gemini", state.geminiError)
      assertTrue(state.canRetryGemini)
      assertEquals(1, state.geminiMessages.size)
      assertTrue(state.geminiMessages.single().isUser)

      // Retry succeeds and clears error state
      fakeAiAssistant.eventsToEmit =
        listOf(GeminiStreamEvent.Completed("Quantum computing uses qubits."))
      homeViewModel.retryLastGeminiQuestion()
      drainCoroutinesAndLooper()

      val retried = homeViewModel.uiState.value
      assertNull(retried.geminiError)
      assertFalse(retried.canRetryGemini)
      assertEquals("Quantum computing uses qubits.", retried.geminiMessages.last().text)
    }

  @Test
  fun `switching active folder video resets Gemini session`() = runBlocking {
    homeViewModel.loadVideoForHome(HomePlaybackRequest(videoId = "vid_1", folderName = "Downloads"))
    drainCoroutinesAndLooper()
    homeViewModel.toggleGeminiBar()
    homeViewModel.sendGeminiQuestion("Hello")
    drainCoroutinesAndLooper()

    homeViewModel.loadVideoForHome(HomePlaybackRequest(videoId = "vid_3", folderName = "Camera"))
    drainCoroutinesAndLooper()

    assertTrue(fakeAiAssistant.resetCount >= 1)
    assertTrue(homeViewModel.uiState.value.geminiMessages.isEmpty())
    assertEquals("vid_3", homeViewModel.uiState.value.activeVideo?.id)
  }

  @Test
  fun `MainViewModel openVideoOnHome updates and clears HomePlaybackRequest`() {
    val mainViewModel =
      MainViewModel(
        settingsRepository = settingsRepository,
        errorHandler = ErrorHandler(),
        playerManager = playerManager,
        importLocalVideosUseCase = ImportLocalVideosUseCase(videoRepository),
        mediaLibrarySyncManager = syncManager,
      )

    assertNull(mainViewModel.homePlaybackRequest.value)
    mainViewModel.openVideoOnHome(videoId = "vid_2", folderName = "Downloads", playlistId = null)
    val req = mainViewModel.homePlaybackRequest.value
    assertNotNull(req)
    assertEquals("vid_2", req?.videoId)
    assertEquals("Downloads", req?.folderName)

    mainViewModel.clearHomePlaybackRequest()
    assertNull(mainViewModel.homePlaybackRequest.value)
  }

  @Test
  fun `GeminiMiniChatPanel inside verticalScroll renders AI answer visibly with non-zero height`() {
    composeTestRule.setContent {
      MaterialTheme {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
          com.example.ui.home.GeminiMiniChatPanel(
            messages =
              listOf(
                com.example.ui.home.GeminiChatMessage(
                  id = "u1",
                  isUser = true,
                  text = "Summarize this video",
                ),
                com.example.ui.home.GeminiChatMessage(
                  id = "a1",
                  isUser = false,
                  text = "This clip introduces Money Plant care with Ai Health Boss.",
                ),
              ),
            isStreaming = false,
            errorMessage = null,
            currentPositionMs = 5_000L,
            hasVideoContext = true,
            onSendQuestion = {},
            onClearChat = {},
            onClose = {},
          )
        }
      }
    }

    composeTestRule.onNodeWithTag("gemini_messages_list").assertIsDisplayed()
    val bounds = composeTestRule.onNodeWithTag("gemini_messages_list").fetchSemanticsNode().boundsInRoot
    assertTrue("Messages container collapsed to zero height!", bounds.height > 40f)
    composeTestRule.onNodeWithText("Summarize this video").assertIsDisplayed()
    composeTestRule
      .onNodeWithText("This clip introduces Money Plant care with Ai Health Boss.")
      .assertIsDisplayed()
  }

  @Test
  fun `HomeScreen shows Download button directly right of Ask Gemini for playing URL video`() {
    val streamUrl = "https://cdn.example.com/demo/clip.mp4"
    com.example.player.NetworkStreamResolver.resolverOverrideForTest = { url ->
      ResolvedNetworkStream(
        originalUrl = url,
        resolvedUrl = url,
        media3MimeType = "video/mp4",
        containerMimeType = "video/mp4",
        resolvedTitle = "Demo Stream Clip",
      )
    }
    try {
      val streamVideo =
        VideoItem(
          id = "stream_1",
          uri = streamUrl,
          title = "Demo Stream Clip",
          folderName = "URL Stream",
          durationMs = 45_000L,
          width = 1280,
          height = 720,
          sizeBytes = 0L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 1_700_000_300_000L,
        )
      val streamRepo = FakeVideoRepository(sampleVideos + streamVideo)
      val customHomeVm =
        HomeViewModel(
          playerManager = playerManager,
          videoRepository = streamRepo,
          playlistRepository = playlistRepository,
          settingsRepository = settingsRepository,
          mediaLibrarySyncManager = syncManager,
          externalSubtitleDiscovery =
            ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
          savePlaybackProgressUseCase = SavePlaybackProgressUseCase(streamRepo),
          toggleFavoriteUseCase = ToggleFavoriteUseCase(streamRepo),
          videoFrameSampler = VideoFrameSampler(context),
          videoAiAssistant = fakeAiAssistant,
          aiProviderConfigRepository = FakeAiProviderConfigRepository(),
          streamGalleryDownloader = StreamGalleryDownloader(context, streamRepo),
        )

      composeTestRule.setContent {
        MaterialTheme {
          HomeScreen(
            playbackRequest = HomePlaybackRequest(videoId = "stream_1"),
            playerManager = playerManager,
            onClearPlaybackRequest = {},
            onOpenFolders = {},
            onOpenFullscreen = { _, _ -> },
            onMediaPermissionGranted = {},
            viewModel = customHomeVm,
          )
        }
      }

      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onAllNodesWithTag("home_gemini_button").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("home_player_actions_row").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_gemini_button").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_download_button").assertIsDisplayed()

      val geminiBounds =
        composeTestRule.onNodeWithTag("home_gemini_button").fetchSemanticsNode().boundsInRoot
      val downloadBounds =
        composeTestRule.onNodeWithTag("home_download_button").fetchSemanticsNode().boundsInRoot
      assertTrue(
        "Download button (${downloadBounds.left}) must appear to the right of Ask Gemini (${geminiBounds.right})",
        downloadBounds.left >= geminiBounds.right,
      )
    } finally {
      com.example.player.NetworkStreamResolver.resolverOverrideForTest = null
    }
  }

  @Test
  fun `HomeScreen hides Download button when playing local MediaStore video`() {
    composeTestRule.setContent {
      MaterialTheme {
        HomeScreen(
          playbackRequest = HomePlaybackRequest(videoId = "vid_1", folderName = "Downloads"),
          playerManager = playerManager,
          onClearPlaybackRequest = {},
          onOpenFolders = {},
          onOpenFullscreen = { _, _ -> },
          onMediaPermissionGranted = {},
          viewModel = homeViewModel,
        )
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      shadowOf(Looper.getMainLooper()).idle()
      composeTestRule.onAllNodesWithTag("home_gemini_button").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("home_gemini_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_download_button").assertDoesNotExist()
  }

  @Test
  fun `StreamGalleryDownloader saves progressive MP4 with headers and imports into VideoRepository`() =
    runBlocking {
      val mp4Bytes =
        byteArrayOf(
          0x00, 0x00, 0x00, 0x18,
          'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          0x00, 0x00, 0x00, 0x00,
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
        )
      var capturedReferer: String? = null
      val mockClient =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val req = chain.request()
            capturedReferer = req.header("Referer")
            Response.Builder()
              .request(req)
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .header("Content-Type", "video/mp4")
              .body(mp4Bytes.toResponseBody("video/mp4".toMediaType()))
              .build()
          }
          .build()

      var savedFileSize = 0L
      var savedName: String? = null
      var savedMime: String? = null
      val fakeGalleryFile = File(context.cacheDir, "saved_gallery_test.mp4")
      val downloader =
        StreamGalleryDownloader(
          context = context,
          videoRepository = videoRepository,
          httpClient = mockClient,
          customSaver = { tempFile, _, fileName, mime ->
            savedFileSize = tempFile.length()
            savedName = fileName
            savedMime = mime
            tempFile.copyTo(fakeGalleryFile, overwrite = true)
            Uri.fromFile(fakeGalleryFile)
          },
        )

      val video =
        VideoItem(
          id = "yt_dl_1",
          uri = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
          title = "YouTube (dQw4w9WgXcQ)",
          folderName = "URL Stream",
          durationMs = 0L,
          width = 1280,
          height = 720,
          sizeBytes = 0L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 1_700_000_300_000L,
        )
      val activeStream =
        ResolvedNetworkStream(
          originalUrl = video.uri,
          resolvedUrl = "https://cdn.example.com/videoplayback?itag=18",
          media3MimeType = "video/mp4",
          containerMimeType = "video/mp4",
          resolvedTitle = "Sample Sunset: Clip",
          requestHeaders = mapOf("Referer" to "https://www.youtube.com/"),
        )

      val result = downloader.downloadToGallery(video, activeStream)
      assertTrue(result is StreamDownloadResult.Success)
      val success = result as StreamDownloadResult.Success
      assertEquals("https://www.youtube.com/", capturedReferer)
      assertEquals("Sample Sunset Clip.mp4", savedName)
      assertEquals("video/mp4", savedMime)
      assertEquals(mp4Bytes.size.toLong(), savedFileSize)
      assertEquals(Uri.fromFile(fakeGalleryFile), success.savedUri)
      assertTrue(videoRepository.importedUris.contains(success.savedUri))
      fakeGalleryFile.delete()
      Unit
    }

  @Test
  fun `StreamGalleryDownloader rejects HTTP 403 and HTML payloads and falls back cleanly`() =
    runBlocking {
      val htmlBytes = "<!DOCTYPE html><html><body>Sign in</body></html>".toByteArray()
      val mockClient =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            if (url.contains("expired")) {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Forbidden")
                .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                .build()
            } else {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "text/html")
                .body(htmlBytes.toResponseBody("text/html".toMediaType()))
                .build()
            }
          }
          .build()

      val downloader =
        StreamGalleryDownloader(
          context = context,
          videoRepository = videoRepository,
          httpClient = mockClient,
          customSaver = { _, _, _, _ -> Uri.parse("content://media/external/video/media/999") },
        )

      val video =
        VideoItem(
          id = "stream_fail",
          uri = "https://example.com/watch",
          title = "Blocked Stream",
          folderName = "URL Stream",
          durationMs = 0L,
          width = 0,
          height = 0,
          sizeBytes = 0L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 1_700_000_300_000L,
        )
      val activeStream =
        ResolvedNetworkStream(
          originalUrl = video.uri,
          resolvedUrl = "https://cdn.example.com/expired.mp4",
          media3MimeType = "video/mp4",
          containerMimeType = "video/mp4",
          fallbackStreams =
            listOf(
              ResolvedNetworkStream(
                originalUrl = video.uri,
                resolvedUrl = "https://cdn.example.com/login_page.mp4",
                media3MimeType = "video/mp4",
                containerMimeType = "video/mp4",
              )
            ),
        )

      val result = downloader.downloadToGallery(video, activeStream)
      assertTrue(result is StreamDownloadResult.Failure)
      assertTrue(videoRepository.importedUris.isEmpty())
    }

  @Test
  fun `HomeViewModel downloadActiveStreamToGallery updates state to COMPLETED for local HTTP stream`() =
    runBlocking {
      val mp4Payload =
        byteArrayOf(
          0x00, 0x00, 0x00, 0x18,
          'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          0x00, 0x00, 0x00, 0x00,
          'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
          'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
        )
      val server = ServerSocket(0)
      val port = server.localPort
      val serverThread =
        Thread {
          repeat(3) {
            runCatching {
              server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (true) {
                  val line = reader.readLine() ?: break
                  if (line.isEmpty()) break
                }
                val out = socket.getOutputStream()
                val header =
                  "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: video/mp4\r\n" +
                    "Content-Length: ${mp4Payload.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write(mp4Payload)
                out.flush()
              }
            }
          }
        }.apply {
          isDaemon = true
          start()
        }

      try {
        val localUrl = "http://127.0.0.1:$port/local_clip.mp4"
        val streamVideo =
          VideoItem(
            id = "local_http_1",
            uri = localUrl,
            title = "Local Test Clip",
            folderName = "URL Stream",
            durationMs = 0L,
            width = 1280,
            height = 720,
            sizeBytes = 0L,
            mimeType = "video/mp4",
            sourceType = VideoSourceType.NETWORK_STREAM,
            dateAddedMs = 1_700_000_300_000L,
          )
        val repo = FakeVideoRepository(sampleVideos + streamVideo)
        val fakeSavedFile = File(context.cacheDir, "vm_saved_test.mp4")
        val customDownloader =
          StreamGalleryDownloader(
            context = context,
            videoRepository = repo,
            httpClient = OkHttpClient(),
            customSaver = { temp, _, _, _ ->
              temp.copyTo(fakeSavedFile, overwrite = true)
              Uri.fromFile(fakeSavedFile)
            },
          )
        val vm =
          HomeViewModel(
            playerManager = playerManager,
            videoRepository = repo,
            playlistRepository = playlistRepository,
            settingsRepository = settingsRepository,
            mediaLibrarySyncManager = syncManager,
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repo),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(repo),
            videoFrameSampler = VideoFrameSampler(context),
            videoAiAssistant = fakeAiAssistant,
            aiProviderConfigRepository = FakeAiProviderConfigRepository(),
            streamGalleryDownloader = customDownloader,
          )

        vm.loadVideoForHome(HomePlaybackRequest(videoId = "local_http_1"))
        drainCoroutinesAndLooper()

        vm.downloadActiveStreamToGallery()
        drainCoroutinesAndLooper()

        val dl = vm.uiState.value.downloadState
        assertEquals(StreamDownloadStatus.COMPLETED, dl.status)
        assertEquals(100, dl.progressPercent)
        assertEquals(Uri.fromFile(fakeSavedFile).toString(), dl.savedUri)
        assertTrue(repo.importedUris.isNotEmpty())

        vm.dismissDownloadFeedback()
        assertNull(vm.uiState.value.downloadState.statusMessage)
        fakeSavedFile.delete()
      } finally {
        runCatching { server.close() }
        runCatching { serverThread.interrupt() }
      }
      Unit
    }

  @Test
  fun `HomeScreen lists channel videos vertically and plays clicked video inline like YouTube`() {
    com.example.player.NetworkStreamResolver.resolverOverrideForTest = { url ->
      ResolvedNetworkStream(
        originalUrl = url,
        resolvedUrl = url,
        media3MimeType = "video/mp4",
        containerMimeType = "video/mp4",
        resolvedTitle = if (url.contains("ep1")) "Episode 1 Cinema" else "Episode 2 Deep Dive",
      )
    }
    try {
      val channelStore = ChannelFeedStore()
      channelStore.setChannelFeed(
        ChannelFeed(
          channelId = "ch_ui_1",
          channelUrl = "https://example.com/@studio",
          channelTitle = "Aura Studio Channel",
          sourceHost = "example.com",
          sourceBadge = "Web Channel",
          videos =
            listOf(
              ChannelVideoItem(
                id = "ep1",
                title = "Episode 1 Cinema",
                streamOrPageUrl = "https://cdn.example.com/ep1.mp4",
                durationText = "05:10",
                channelName = "Aura Studio Channel",
                metaText = "HD",
              ),
              ChannelVideoItem(
                id = "ep2",
                title = "Episode 2 Deep Dive",
                streamOrPageUrl = "https://cdn.example.com/ep2.mp4",
                durationText = "09:42",
                channelName = "Aura Studio Channel",
                metaText = "4K",
              ),
            ),
        )
      )

      val vm =
        HomeViewModel(
          playerManager = playerManager,
          videoRepository = videoRepository,
          playlistRepository = playlistRepository,
          settingsRepository = settingsRepository,
          mediaLibrarySyncManager = syncManager,
          externalSubtitleDiscovery =
            ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
          savePlaybackProgressUseCase = SavePlaybackProgressUseCase(videoRepository),
          toggleFavoriteUseCase = ToggleFavoriteUseCase(videoRepository),
          videoFrameSampler = VideoFrameSampler(context),
          videoAiAssistant = fakeAiAssistant,
          aiProviderConfigRepository = FakeAiProviderConfigRepository(),
          streamGalleryDownloader = StreamGalleryDownloader(context, videoRepository),
          channelFeedStore = channelStore,
        )

      composeTestRule.setContent {
        MaterialTheme {
          HomeScreen(
            playbackRequest = null,
            playerManager = playerManager,
            onClearPlaybackRequest = {},
            onOpenFolders = {},
            onOpenFullscreen = { _, _ -> },
            onMediaPermissionGranted = {},
            viewModel = vm,
          )
        }
      }

      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onAllNodesWithTag("home_channel_browser_list").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("home_channel_header").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_channel_video_ep1").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_channel_video_ep2").assertIsDisplayed()

      val ep1Bounds =
        composeTestRule.onNodeWithTag("home_channel_video_ep1").fetchSemanticsNode().boundsInRoot
      val ep2Bounds =
        composeTestRule.onNodeWithTag("home_channel_video_ep2").fetchSemanticsNode().boundsInRoot
      assertTrue(
        "Channel videos must be stacked vertically (ep1 bottom ${ep1Bounds.bottom} <= ep2 top ${ep2Bounds.top})",
        ep1Bounds.bottom <= ep2Bounds.top,
      )

      composeTestRule.onNodeWithTag("home_channel_video_ep1").performClick()

      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onAllNodesWithTag("home_video_container").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("home_video_container").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_active_video_title").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_gemini_button").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_download_button").assertIsDisplayed()
      assertTrue(playerManager.isPreferringSoftwareDecoder())

      composeTestRule
        .onNodeWithTag("home_inline_channel_list")
        .performScrollToNode(hasTestTag("home_channel_video_ep2"))
      composeTestRule.onNodeWithTag("home_channel_video_ep2").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_channel_video_ep2").performClick()
      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        vm.uiState.value.activeVideo?.title == "Episode 2 Deep Dive"
      }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("home_video_container").assertIsDisplayed()
    } finally {
      com.example.player.NetworkStreamResolver.resolverOverrideForTest = null
    }
  }

  @Test
  fun `HomeScreen auto-plays first channel video and stacks remaining channel videos underneath`() {
    com.example.player.NetworkStreamResolver.resolverOverrideForTest = { url ->
      ResolvedNetworkStream(
        originalUrl = url,
        resolvedUrl = url,
        media3MimeType = "video/mp4",
        containerMimeType = "video/mp4",
        resolvedTitle =
          when {
            url.contains("ep1") -> "Episode 1 Cinema"
            url.contains("ep2") -> "Episode 2 Deep Dive"
            else -> "Episode 3 Finale"
          },
      )
    }
    try {
      val firstStream =
        VideoItem(
          id = "ch_first_1",
          uri = "https://cdn.example.com/ep1.mp4",
          title = "Episode 1 Cinema",
          folderName = "URL Stream",
          durationMs = 310_000L,
          width = 1280,
          height = 720,
          sizeBytes = 0L,
          mimeType = "video/mp4",
          sourceType = VideoSourceType.NETWORK_STREAM,
          dateAddedMs = 1_700_000_400_000L,
        )
      val repo = FakeVideoRepository(sampleVideos + firstStream)
      val channelStore = ChannelFeedStore()
      channelStore.setChannelFeed(
        ChannelFeed(
          channelId = "ch_auto_1",
          channelUrl = "https://example.com/@worldstudio",
          channelTitle = "World Studio",
          sourceHost = "example.com",
          sourceBadge = "example.com Channel",
          videos =
            listOf(
              ChannelVideoItem(
                id = "ep1",
                title = "Episode 1 Cinema",
                streamOrPageUrl = "https://cdn.example.com/ep1.mp4",
                durationText = "05:10",
                channelName = "World Studio",
              ),
              ChannelVideoItem(
                id = "ep2",
                title = "Episode 2 Deep Dive",
                streamOrPageUrl = "https://cdn.example.com/ep2.mp4",
                durationText = "09:42",
                channelName = "World Studio",
              ),
              ChannelVideoItem(
                id = "ep3",
                title = "Episode 3 Finale",
                streamOrPageUrl = "https://cdn.example.com/ep3.mp4",
                durationText = "12:15",
                channelName = "World Studio",
              ),
            ),
        )
      )

      val vm =
        HomeViewModel(
          playerManager = playerManager,
          videoRepository = repo,
          playlistRepository = playlistRepository,
          settingsRepository = settingsRepository,
          mediaLibrarySyncManager = syncManager,
          externalSubtitleDiscovery =
            ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
          savePlaybackProgressUseCase = SavePlaybackProgressUseCase(repo),
          toggleFavoriteUseCase = ToggleFavoriteUseCase(repo),
          videoFrameSampler = VideoFrameSampler(context),
          videoAiAssistant = fakeAiAssistant,
          aiProviderConfigRepository = FakeAiProviderConfigRepository(),
          streamGalleryDownloader = StreamGalleryDownloader(context, repo),
          channelFeedStore = channelStore,
        )

      composeTestRule.setContent {
        MaterialTheme {
          HomeScreen(
            playbackRequest = HomePlaybackRequest(videoId = "ch_first_1"),
            playerManager = playerManager,
            onClearPlaybackRequest = {},
            onOpenFolders = {},
            onOpenFullscreen = { _, _ -> },
            onMediaPermissionGranted = {},
            viewModel = vm,
          )
        }
      }

      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onAllNodesWithTag("home_video_container").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("home_video_container").assertIsDisplayed()
      composeTestRule.onNodeWithText("Episode 1 Cinema").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_gemini_button").assertIsDisplayed()
      composeTestRule.onNodeWithTag("home_download_button").assertIsDisplayed()
      assertTrue(playerManager.isPreferringSoftwareDecoder())

      // ep1 is currently playing so only remaining videos (ep2, ep3) are listed below
      composeTestRule.onNodeWithTag("home_channel_video_ep1").assertDoesNotExist()

      composeTestRule
        .onNodeWithTag("home_inline_channel_list")
        .performScrollToNode(hasTestTag("home_channel_video_ep2"))
      composeTestRule
        .onNodeWithTag("home_inline_channel_list")
        .performScrollToNode(hasTestTag("home_channel_video_ep3"))
      val ep2Bounds =
        composeTestRule.onNodeWithTag("home_channel_video_ep2").fetchSemanticsNode().boundsInRoot
      val ep3Bounds =
        composeTestRule.onNodeWithTag("home_channel_video_ep3").fetchSemanticsNode().boundsInRoot
      assertTrue(
        "Remaining channel videos must stack vertically (ep2 bottom ${ep2Bounds.bottom} <= ep3 top ${ep3Bounds.top})",
        ep2Bounds.bottom <= ep3Bounds.top,
      )

      composeTestRule
        .onNodeWithTag("home_inline_channel_list")
        .performScrollToNode(hasTestTag("home_channel_video_ep2"))
      composeTestRule.onNodeWithTag("home_channel_video_ep2").performClick()

      composeTestRule.waitUntil(timeoutMillis = 5_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        vm.uiState.value.activeVideo?.title == "Episode 2 Deep Dive"
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("home_channel_video_ep2").assertDoesNotExist()
      composeTestRule
        .onNodeWithTag("home_inline_channel_list")
        .performScrollToNode(hasTestTag("home_channel_video_ep1"))
      composeTestRule.onNodeWithTag("home_channel_video_ep1").assertIsDisplayed()
    } finally {
      com.example.player.NetworkStreamResolver.resolverOverrideForTest = null
    }
  }
}

private class FakeVideoAiAssistant : VideoAiAssistant {
  var eventsToEmit: List<GeminiStreamEvent> =
    listOf(GeminiStreamEvent.Completed("Streamed reply"))
  var lastQuestion: String? = null
  var lastVideoContext: GeminiVideoContext? = null
  var resetCount: Int = 0

  override fun resetSession() {
    resetCount += 1
  }

  override fun askQuestionStream(
    question: String,
    videoContext: GeminiVideoContext?,
  ): Flow<GeminiStreamEvent> = flow {
    lastQuestion = question
    lastVideoContext = videoContext
    eventsToEmit.forEach { emit(it) }
  }
}

private class FakeAiProviderConfigRepository : AiProviderConfigRepository {
  private val stateFlow = MutableStateFlow(AiProviderSettingsState())
  override val state: Flow<AiProviderSettingsState> = stateFlow

  override suspend fun setActiveProvider(provider: AiProvider) {
    stateFlow.value = stateFlow.value.copy(activeProvider = provider)
  }

  override suspend fun saveProviderConfig(
    provider: AiProvider,
    apiKey: String,
    modelName: String,
    baseUrl: String,
    activateProvider: Boolean,
  ) {
    val updated = stateFlow.value.entries.toMutableMap()
    updated[provider] = ProviderCredentialEntry(provider, apiKey, modelName, baseUrl)
    stateFlow.value =
      stateFlow.value.copy(
        activeProvider = if (activateProvider) provider else stateFlow.value.activeProvider,
        entries = updated,
      )
  }

  override suspend fun clearProviderKey(provider: AiProvider) {
    val updated = stateFlow.value.entries.toMutableMap()
    updated[provider] = updated[provider]?.copy(apiKey = "") ?: ProviderCredentialEntry(provider)
    stateFlow.value = stateFlow.value.copy(entries = updated)
  }

  override suspend fun resetAllAiConfig() {
    stateFlow.value = AiProviderSettingsState()
  }
}

private class FakeVideoRepository(initial: List<VideoItem>) : VideoRepository {
  private val items = MutableStateFlow(initial)
  val importedUris = mutableListOf<Uri>()

  override fun observeAllVideos(): Flow<List<VideoItem>> = items

  override fun observeVideoById(videoId: String): Flow<VideoItem?> =
    items.map { list -> list.firstOrNull { it.id == videoId } }

  override suspend fun getVideoById(videoId: String): VideoItem? =
    items.value.firstOrNull { it.id == videoId }

  override suspend fun syncMediaStoreLibrary(): AppResult<Int> = AppResult.Success(items.value.size)

  override suspend fun importLocalVideos(
    uris: List<Uri>,
    persistPermission: Boolean,
  ): AppResult<List<VideoItem>> {
    importedUris.addAll(uris)
    return AppResult.Success(emptyList())
  }

  override suspend fun addNetworkStream(url: String, title: String?): AppResult<VideoItem> {
    val existing = items.value.firstOrNull { it.uri == url }
    if (existing != null) return AppResult.Success(existing)
    val item =
      VideoItem(
        id = "net_${url.hashCode()}",
        uri = url,
        title = title?.takeIf { it.isNotBlank() } ?: url,
        folderName = "URL Stream",
        durationMs = 0L,
        width = 1280,
        height = 720,
        sizeBytes = 0L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.NETWORK_STREAM,
        dateAddedMs = System.currentTimeMillis(),
      )
    items.value = items.value + item
    return AppResult.Success(item)
  }

  override suspend fun toggleFavorite(videoId: String, isFavorite: Boolean): AppResult<Unit> {
    items.value = items.value.map { if (it.id == videoId) it.copy(isFavorite = isFavorite) else it }
    return AppResult.Success(Unit)
  }

  override suspend fun updatePlaybackProgress(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
  ): AppResult<Unit> = AppResult.Success(Unit)

  override suspend fun renameVideo(videoId: String, newTitle: String): AppResult<Unit> =
    AppResult.Success(Unit)

  override suspend fun removeVideo(videoId: String): AppResult<Unit> = AppResult.Success(Unit)

  override suspend fun clearVideoHistory(videoId: String): AppResult<Unit> = AppResult.Success(Unit)

  override suspend fun clearWatchHistory(): AppResult<Unit> = AppResult.Success(Unit)
}

private class FakePlaylistRepository : PlaylistRepository {
  private val playlists = MutableStateFlow<List<VideoPlaylist>>(emptyList())

  override fun observePlaylists(): Flow<List<VideoPlaylist>> = playlists

  override fun observePlaylistById(playlistId: Long): Flow<VideoPlaylist?> =
    playlists.map { list -> list.firstOrNull { it.id == playlistId } }

  override suspend fun createPlaylist(name: String, description: String): AppResult<Long> =
    AppResult.Success(1L)

  override suspend fun renamePlaylist(
    playlistId: Long,
    name: String,
    description: String,
  ): AppResult<Unit> = AppResult.Success(Unit)

  override suspend fun deletePlaylist(playlistId: Long): AppResult<Unit> = AppResult.Success(Unit)

  override suspend fun addVideoToPlaylist(playlistId: Long, videoId: String): AppResult<Unit> =
    AppResult.Success(Unit)

  override suspend fun removeVideoFromPlaylist(playlistId: Long, videoId: String): AppResult<Unit> =
    AppResult.Success(Unit)
}

private class FakeSettingsRepository : SettingsRepository {
  private val state = MutableStateFlow(PlaybackSettings())
  override val settings: Flow<PlaybackSettings> = state

  override suspend fun setThemeMode(mode: ThemeMode) {
    state.value = state.value.copy(themeMode = mode)
  }

  override suspend fun setDynamicColor(enabled: Boolean) {
    state.value = state.value.copy(dynamicColor = enabled)
  }

  override suspend fun setDefaultPlaybackSpeed(speed: Float) {
    state.value = state.value.copy(defaultPlaybackSpeed = speed)
  }

  override suspend fun setResumePlayback(enabled: Boolean) {
    state.value = state.value.copy(resumePlayback = enabled)
  }

  override suspend fun setAutoPlayNext(enabled: Boolean) {
    state.value = state.value.copy(autoPlayNext = enabled)
  }

  override suspend fun setBackgroundAudioPlayback(enabled: Boolean) {
    state.value = state.value.copy(backgroundAudioPlayback = enabled)
  }

  override suspend fun setAutoEnterPipOnHome(enabled: Boolean) {
    state.value = state.value.copy(autoEnterPipOnHome = enabled)
  }

  override suspend fun setDefaultAspectMode(mode: AspectResizeMode) {
    state.value = state.value.copy(defaultAspectMode = mode)
  }

  override suspend fun setDoubleTapSeekSeconds(seconds: Int) {
    state.value = state.value.copy(doubleTapSeekSeconds = seconds)
  }

  override suspend fun setControlsAutoHideSeconds(seconds: Int) {
    state.value = state.value.copy(controlsAutoHideSeconds = seconds)
  }

  override suspend fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
    state.value = state.value.copy(libraryLayoutMode = mode)
  }

  override suspend fun setDefaultSortOption(option: VideoSortOption) {
    state.value = state.value.copy(defaultSortOption = option)
  }

  override suspend fun setGestureControlsEnabled(enabled: Boolean) {
    state.value = state.value.copy(gestureControlsEnabled = enabled)
  }

  override suspend fun setGestureSensitivity(sensitivity: GestureSensitivity) {
    state.value = state.value.copy(gestureSensitivity = sensitivity)
  }

  override suspend fun setLongPressSpeed(speed: Float) {
    state.value = state.value.copy(longPressSpeed = speed)
  }

  override suspend fun setRememberBrightness(enabled: Boolean) {
    state.value = state.value.copy(rememberBrightness = enabled)
  }

  override suspend fun setPreferredBrightness(brightness: Float) {
    state.value = state.value.copy(preferredBrightness = brightness)
  }

  override suspend fun setSubtitlesEnabled(enabled: Boolean) {
    state.value = state.value.copy(subtitlesEnabled = enabled)
  }

  override suspend fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
    state.value = state.value.copy(subtitleFontSize = fontSize)
  }

  override suspend fun setSubtitleTextColor(textColor: SubtitleTextColor) {
    state.value = state.value.copy(subtitleTextColor = textColor)
  }

  override suspend fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
    state.value = state.value.copy(subtitleBackgroundStyle = style)
  }

  override suspend fun setPreferredAudioLanguage(languageCode: String?) {
    state.value = state.value.copy(preferredAudioLanguage = languageCode)
  }

  override suspend fun setPreferSoftwareDecoder(enabled: Boolean) {
    state.value = state.value.copy(preferSoftwareDecoder = enabled)
  }

  override suspend fun resetToDefaults() {
    state.value = PlaybackSettings()
  }
}
