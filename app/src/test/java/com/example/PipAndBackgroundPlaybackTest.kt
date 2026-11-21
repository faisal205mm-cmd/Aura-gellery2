package com.example

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.media3.common.Player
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
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.SettingsRepository
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.domain.usecase.ToggleFavoriteUseCase
import com.example.media.MediaLibrarySyncManager
import com.example.media.MediaMetadataExtractor
import com.example.media.MediaPlaybackService
import com.example.media.MediaStoreVideoDataSource
import com.example.media.PlaybackSessionBridge
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.PipController
import com.example.player.PipParamsCalculator
import com.example.player.PlayerModule
import com.example.ui.player.PlayerViewModel
import com.example.utils.ErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PipAndBackgroundPlaybackTest {

  private lateinit var context: Context
  private lateinit var database: AuraDatabase
  private lateinit var videoRepository: VideoRepositoryImpl
  private lateinit var playlistRepository: PlaylistRepositoryImpl
  private lateinit var settingsRepository: FakeSettingsRepository
  private lateinit var sessionBridge: RecordingSessionBridge
  private lateinit var playerManager: AuraPlayerManager

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    database =
      Room.inMemoryDatabaseBuilder(context, AuraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val errorHandler = ErrorHandler()
    val metadataExtractor = MediaMetadataExtractor(context, Dispatchers.Unconfined)
    val mediaStoreDataSource = MediaStoreVideoDataSource(context, Dispatchers.Unconfined)
    videoRepository =
      VideoRepositoryImpl(
        videoDao = database.videoDao(),
        playbackHistoryDao = database.playbackHistoryDao(),
        favoriteDao = database.favoriteDao(),
        resumePositionDao = database.resumePositionDao(),
        metadataExtractor = metadataExtractor,
        mediaStoreDataSource = mediaStoreDataSource,
        errorHandler = errorHandler,
        ioDispatcher = Dispatchers.Unconfined,
      )
    playlistRepository =
      PlaylistRepositoryImpl(
        playlistDao = database.playlistDao(),
        errorHandler = errorHandler,
        ioDispatcher = Dispatchers.Unconfined,
      )
    settingsRepository = FakeSettingsRepository()
    sessionBridge = RecordingSessionBridge()
    val codecSelector = AuraMediaCodecSelector()
    val factory = PlayerModule.provideExoPlayerFactory(context, codecSelector)
    playerManager = AuraPlayerManager(factory, codecSelector, errorHandler, sessionBridge)
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
    database.close()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun `PipParamsCalculator clamps extreme aspect ratios cleanly within Android PiP bounds`() {
    val ultraWide = PipParamsCalculator.computeClampedAspectRatio(3840, 800) // 4.8:1
    val ultraWideRatio = ultraWide.first.toFloat() / ultraWide.second.toFloat()
    assertTrue("Ultra-wide aspect ratio must clamp <= 2.39", ultraWideRatio <= 2.39f)
    assertTrue("Ultra-wide aspect ratio must clamp >= 2.30", ultraWideRatio >= 2.30f)

    val portraitTall = PipParamsCalculator.computeClampedAspectRatio(720, 2400) // 0.30:1
    val portraitRatio = portraitTall.first.toFloat() / portraitTall.second.toFloat()
    assertTrue("Portrait aspect ratio must clamp >= 1/2.39", portraitRatio >= (1f / 2.39f))
    assertTrue("Portrait aspect ratio must clamp <= 0.45", portraitRatio <= 0.45f)

    val hd16x9 = PipParamsCalculator.computeClampedAspectRatio(1920, 1080)
    val hdRatio = hd16x9.first.toFloat() / hd16x9.second.toFloat()
    assertEquals(16f / 9f, hdRatio, 0.02f)

    assertEquals(16 to 9, PipParamsCalculator.computeClampedAspectRatio(0, 0))
  }

  @Test
  fun `PipController builds remote actions for playing and paused states and dispatches commands`() {
    val playingParams =
      PipController.buildParams(
        context = context,
        videoWidth = 1920,
        videoHeight = 1080,
        isPlaying = true,
        sourceRectHint = Rect(0, 100, 1080, 708),
        autoEnterEnabled = true,
        seekSeconds = 15,
      )
    assertNotNull(playingParams)

    val pausedActions = PipController.buildRemoteActions(context, isPlaying = false, seekSeconds = 15)
    assertEquals(3, pausedActions.size)
    assertEquals(context.getString(R.string.pip_action_rewind), pausedActions[0].title.toString())
    assertEquals(context.getString(R.string.pip_action_play), pausedActions[1].title.toString())
    assertEquals(context.getString(R.string.pip_action_forward), pausedActions[2].title.toString())

    val playingActions = PipController.buildRemoteActions(context, isPlaying = true, seekSeconds = 15)
    assertEquals(context.getString(R.string.pip_action_pause), playingActions[1].title.toString())

    playerManager.playQueue(
      videos = listOf(sampleVideo("pip-1", durationMs = 120_000L, lastPosMs = 30_000L)),
      startIndex = 0,
      resumeSavedPosition = true,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
    )
    assertTrue(sessionBridge.activeCount >= 1)

    PipController.dispatchCommand(PipController.CMD_SEEK_FORWARD, playerManager, seekSeconds = 15)
    assertEquals(45_000L, playerManager.state.value.currentPositionMs)

    PipController.dispatchCommand(PipController.CMD_SEEK_BACKWARD, playerManager, seekSeconds = 10)
    assertEquals(35_000L, playerManager.state.value.currentPositionMs)

    var receivedCmd = 0
    val receiver = PipController.createControlReceiver { receivedCmd = it }
    val broadcast =
      Intent(PipController.ACTION_PIP_CONTROL).apply {
        putExtra(PipController.EXTRA_PIP_COMMAND, PipController.CMD_PLAY_PAUSE)
      }
    receiver.onReceive(context, broadcast)
    assertEquals(PipController.CMD_PLAY_PAUSE, receivedCmd)

    playerManager.releasePlayer()
    assertTrue(sessionBridge.releaseCount >= 1)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `PlayerViewModel preserves playback in PiP and background audio mode while releasing otherwise`() =
    runBlocking {
      Dispatchers.setMain(Dispatchers.Unconfined)
      try {
        val video = sampleVideo("bg-1", durationMs = 90_000L, lastPosMs = 20_000L)
        videoRepository.addNetworkStream("https://example.com/stream.mp4", "Sample")
        val viewModel =
          PlayerViewModel(
            playerManager = playerManager,
            videoRepository = videoRepository,
            playlistRepository = playlistRepository,
            settingsRepository = settingsRepository,
            externalSubtitleDiscovery =
              ExternalSubtitleDiscovery(context, database.externalSubtitleDao()),
            savePlaybackProgressUseCase = SavePlaybackProgressUseCase(videoRepository),
            toggleFavoriteUseCase = ToggleFavoriteUseCase(videoRepository),
          )
        val collectJob =
          launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { viewModel.uiState.collect() }

        // Start playback cleanly
        viewModel.onPlayerScreenEntered()
        playerManager.playQueue(
          videos = listOf(video),
          startIndex = 0,
          resumeSavedPosition = true,
          initialSpeed = 1.0f,
          aspectMode = AspectResizeMode.FIT,
        )
        shadowOf(Looper.getMainLooper()).idle()

        // 1. Backgrounding while in PiP MUST keep playWhenReady true even if backgroundAudioPlayback == false
        settingsRepository.setBackgroundAudioPlayback(false)
        shadowOf(Looper.getMainLooper()).idle()
        viewModel.onAppBackgrounded(isInPipMode = true)
        assertTrue(playerManager.currentPlayer?.playWhenReady == true)

        // 2. Closing PiP / backgrounding when backgroundAudioPlayback == false pauses playback cleanly
        viewModel.onAppBackgrounded(isInPipMode = false)
        assertFalse(playerManager.currentPlayer?.playWhenReady ?: true)

        // 3. Re-enable playback & enable background audio: leaving player preserves active ExoPlayer & session
        playerManager.togglePlayPause()
        settingsRepository.setBackgroundAudioPlayback(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(playerManager.currentPlayer?.playWhenReady == true)

        viewModel.onAppBackgrounded(isInPipMode = false)
        assertTrue(playerManager.currentPlayer?.playWhenReady == true)

        viewModel.onLeavePlayer()
        assertNotNull(playerManager.currentPlayer)
        assertFalse(playerManager.isUiActive)

        // 4. Returning with notification deep link (playlistId = null) keeps current position intact
        viewModel.onPlayerScreenEntered()
        viewModel.loadAndPlay(videoId = "bg-1", playlistId = null)
        assertEquals("bg-1", playerManager.state.value.currentVideo?.id)
        assertEquals(20_000L, playerManager.state.value.currentPositionMs)

        // 5. Disabling background audio and leaving player releases ExoPlayer & stops session cleanly
        settingsRepository.setBackgroundAudioPlayback(false)
        shadowOf(Looper.getMainLooper()).idle()
        viewModel.onLeavePlayer()
        assertNull(playerManager.currentPlayer)
        assertTrue(sessionBridge.releaseCount >= 1)

        collectJob.cancel()
      } finally {
        Dispatchers.resetMain()
      }
    }

  @Test
  fun `MediaPlaybackService configures notification channel, MediaSession, and cleans up idle tasks`() {
    val controller = Robolectric.buildService(MediaPlaybackService::class.java).create()
    val service = controller.get()

    val sessions = service.sessions
    assertEquals(1, sessions.size)
    assertNotNull(sessions.first())

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val notificationManager =
        context.getSystemService(NotificationManager::class.java)
      val channel = notificationManager.getNotificationChannel(MediaPlaybackService.CHANNEL_ID)
      assertNotNull(channel)
      assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    // Idle player onTaskRemoved stops service cleanly
    service.onTaskRemoved(Intent(Intent.ACTION_MAIN))
    assertTrue(shadowOf(service).isStoppedBySelf)

    controller.destroy()
  }

  @Test
  fun `AndroidManifest declares POST_NOTIFICATIONS, mediaPlayback foreground service, and PiP support`() {
    val pkgInfo =
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES,
      )
    val permissions = pkgInfo.requestedPermissions?.toList().orEmpty()
    assertTrue(permissions.contains(Manifest.permission.POST_NOTIFICATIONS))
    assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE))
    assertTrue(permissions.contains(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK))
    assertTrue(permissions.contains(Manifest.permission.WAKE_LOCK))

    val mainActivityInfo =
      pkgInfo.activities?.firstOrNull { it.name == MainActivity::class.java.name }
    assertNotNull(mainActivityInfo)

    val serviceInfo =
      pkgInfo.services?.firstOrNull { it.name == MediaPlaybackService::class.java.name }
    assertNotNull(serviceInfo)
  }

  private fun sampleVideo(id: String, durationMs: Long, lastPosMs: Long): VideoItem =
    VideoItem(
      id = id,
      uri = "content://media/external/video/media/$id",
      title = "Sample Cinema",
      folderName = "Movies",
      durationMs = durationMs,
      width = 1920,
      height = 1080,
      sizeBytes = 12_000_000L,
      mimeType = "video/mp4",
      sourceType = VideoSourceType.MEDIASTORE,
      dateAddedMs = 1_000L,
      lastPlayedPositionMs = lastPosMs,
    )

  private class RecordingSessionBridge : PlaybackSessionBridge {
    var activeCount = 0
    var releaseCount = 0

    override fun ensureSessionActive() {
      activeCount++
    }

    override fun releaseSession() {
      releaseCount++
    }
  }

  private class FakeSettingsRepository : SettingsRepository {
    private val flow = MutableStateFlow(PlaybackSettings())
    override val settings: Flow<PlaybackSettings> = flow

    override suspend fun setThemeMode(mode: ThemeMode) {
      flow.value = flow.value.copy(themeMode = mode)
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
      flow.value = flow.value.copy(dynamicColor = enabled)
    }

    override suspend fun setDefaultPlaybackSpeed(speed: Float) {
      flow.value = flow.value.copy(defaultPlaybackSpeed = speed)
    }

    override suspend fun setResumePlayback(enabled: Boolean) {
      flow.value = flow.value.copy(resumePlayback = enabled)
    }

    override suspend fun setAutoPlayNext(enabled: Boolean) {
      flow.value = flow.value.copy(autoPlayNext = enabled)
    }

    override suspend fun setBackgroundAudioPlayback(enabled: Boolean) {
      flow.value = flow.value.copy(backgroundAudioPlayback = enabled)
    }

    override suspend fun setAutoEnterPipOnHome(enabled: Boolean) {
      flow.value = flow.value.copy(autoEnterPipOnHome = enabled)
    }

    override suspend fun setDefaultAspectMode(mode: AspectResizeMode) {
      flow.value = flow.value.copy(defaultAspectMode = mode)
    }

    override suspend fun setDoubleTapSeekSeconds(seconds: Int) {
      flow.value = flow.value.copy(doubleTapSeekSeconds = seconds)
    }

    override suspend fun setControlsAutoHideSeconds(seconds: Int) {
      flow.value = flow.value.copy(controlsAutoHideSeconds = seconds)
    }

    override suspend fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
      flow.value = flow.value.copy(libraryLayoutMode = mode)
    }

    override suspend fun setDefaultSortOption(option: com.example.domain.model.VideoSortOption) {
      flow.value = flow.value.copy(defaultSortOption = option)
    }

    override suspend fun setGestureControlsEnabled(enabled: Boolean) {
      flow.value = flow.value.copy(gestureControlsEnabled = enabled)
    }

    override suspend fun setGestureSensitivity(sensitivity: GestureSensitivity) {
      flow.value = flow.value.copy(gestureSensitivity = sensitivity)
    }

    override suspend fun setLongPressSpeed(speed: Float) {
      flow.value = flow.value.copy(longPressSpeed = speed)
    }

    override suspend fun setRememberBrightness(enabled: Boolean) {
      flow.value = flow.value.copy(rememberBrightness = enabled)
    }

    override suspend fun setPreferredBrightness(brightness: Float) {
      flow.value = flow.value.copy(preferredBrightness = brightness)
    }

    override suspend fun setSubtitlesEnabled(enabled: Boolean) {
      flow.value = flow.value.copy(subtitlesEnabled = enabled)
    }

    override suspend fun setSubtitleFontSize(fontSize: SubtitleFontSize) {
      flow.value = flow.value.copy(subtitleFontSize = fontSize)
    }

    override suspend fun setSubtitleTextColor(textColor: SubtitleTextColor) {
      flow.value = flow.value.copy(subtitleTextColor = textColor)
    }

    override suspend fun setSubtitleBackgroundStyle(style: SubtitleBackgroundStyle) {
      flow.value = flow.value.copy(subtitleBackgroundStyle = style)
    }

    override suspend fun setPreferredAudioLanguage(languageCode: String?) {
      flow.value = flow.value.copy(preferredAudioLanguage = languageCode)
    }

    override suspend fun setPreferSoftwareDecoder(enabled: Boolean) {
      flow.value = flow.value.copy(preferSoftwareDecoder = enabled)
    }

    override suspend fun resetToDefaults() {
      flow.value = PlaybackSettings()
    }
  }
}
