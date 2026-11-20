package com.example

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.AuraDatabase
import com.example.domain.model.AspectResizeMode
import com.example.domain.model.ExternalSubtitleAttachment
import com.example.domain.model.SubtitleTrackOrigin
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.AuraMediaCodecSelector
import com.example.player.AuraPlayerManager
import com.example.player.DelayedCueQueue
import com.example.player.ExternalSubtitleDiscovery
import com.example.player.PlayerModule
import com.example.player.SrtVttSynchronizer
import com.example.player.SubtitleFormatResolution
import com.example.player.SubtitleFormatResolver
import com.example.player.TrackInspector
import com.example.utils.ErrorHandler
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubtitleAndAudioTracksTest {

  private lateinit var context: Context
  private lateinit var database: AuraDatabase
  private lateinit var playerManager: AuraPlayerManager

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
  }

  @After
  fun tearDown() {
    playerManager.releasePlayer()
    database.close()
  }

  @Test
  fun `SubtitleFormatResolver supports SRT VTT ASS TTML and rejects unsupported formats`() {
    val srt = SubtitleFormatResolver.resolve("movie.en.srt")
    assertTrue(srt is SubtitleFormatResolution.Supported)
    assertEquals(MimeTypes.APPLICATION_SUBRIP, (srt as SubtitleFormatResolution.Supported).mimeType)
    assertTrue(srt.supportsCueParsing)

    val vtt = SubtitleFormatResolver.resolve("captions.vtt")
    assertTrue(vtt is SubtitleFormatResolution.Supported)
    assertEquals(MimeTypes.TEXT_VTT, (vtt as SubtitleFormatResolution.Supported).mimeType)
    assertTrue(vtt.supportsCueParsing)

    val ass = SubtitleFormatResolver.resolve("anime.ass")
    assertTrue(ass is SubtitleFormatResolution.Supported)
    assertEquals(MimeTypes.TEXT_SSA, (ass as SubtitleFormatResolution.Supported).mimeType)
    assertFalse(ass.supportsCueParsing)

    val ttml = SubtitleFormatResolver.resolve("timed.ttml")
    assertTrue(ttml is SubtitleFormatResolution.Supported)
    assertEquals(MimeTypes.APPLICATION_TTML, (ttml as SubtitleFormatResolution.Supported).mimeType)

    assertTrue(SubtitleFormatResolver.resolve("bitmap.sup") is SubtitleFormatResolution.Unsupported)
    assertTrue(SubtitleFormatResolver.resolve("vobsub.idx") is SubtitleFormatResolution.Unsupported)
    assertTrue(SubtitleFormatResolver.resolve("youtube.sbv") is SubtitleFormatResolution.Unsupported)
    assertTrue(SubtitleFormatResolver.resolve("notes.txt") is SubtitleFormatResolution.Unsupported)

    assertEquals("en", SubtitleFormatResolver.inferLanguageCode("Blade_Runner.en.srt"))
    assertEquals("ja", SubtitleFormatResolver.inferLanguageCode("Spirited_Away_jpn.ass"))
  }

  @Test
  fun `SrtVttSynchronizer parses cues and handles positive and negative timing delays`() {
    val srtContent =
      "\uFEFF1\r\n00:00:02,000 --> 00:00:04,500\r\n<i>Hello Aura</i>\r\nSecond line\r\n\r\n2\r\n00:00:06,000 --> 00:00:08,000\r\nNext caption\r\n"
    val srtCues = SrtVttSynchronizer.parseSrt(srtContent)
    assertEquals(2, srtCues.size)
    assertEquals("Hello Aura\nSecond line", srtCues[0].text)

    // No delay: cue 1 visible at 3000ms
    assertEquals(
      "Hello Aura\nSecond line",
      SrtVttSynchronizer.lookupCues(srtCues, videoPositionMs = 3_000L, delayMs = 0L).first().text.toString(),
    )

    // Positive delay (+1500ms -> shown later): at video 3000ms effective lookup is 1500ms -> nothing yet
    assertTrue(SrtVttSynchronizer.lookupCues(srtCues, videoPositionMs = 3_000L, delayMs = 1_500L).isEmpty())
    assertEquals(
      "Hello Aura\nSecond line",
      SrtVttSynchronizer.lookupCues(srtCues, videoPositionMs = 4_000L, delayMs = 1_500L).first().text.toString(),
    )

    // Negative advance (-1500ms -> shown earlier): at video 1000ms effective lookup is 2500ms -> cue 1 appears early
    assertEquals(
      "Hello Aura\nSecond line",
      SrtVttSynchronizer.lookupCues(srtCues, videoPositionMs = 1_000L, delayMs = -1_500L).first().text.toString(),
    )

    val vttContent = "WEBVTT\n\n00:05.000 --> 00:07.500\n<b>WebVTT line</b>\n"
    val vttCues = SrtVttSynchronizer.parseVtt(vttContent)
    assertEquals(1, vttCues.size)
    assertEquals(5_000L, vttCues[0].startMs)
    assertEquals("WebVTT line", vttCues[0].text)
  }

  @Test
  fun `DelayedCueQueue delays embedded cues by playback position and clears on seek`() {
    val queue = DelayedCueQueue()
    val cue1 = listOf(Cue.Builder().setText("Delayed embedded caption").build())
    queue.enqueue(cue1, currentPositionMs = 1_000L, delayMs = 1_500L)

    assertTrue(queue.poll(2_000L).isEmpty())
    val released = queue.poll(2_500L)
    assertEquals(1, released.size)
    assertEquals("Delayed embedded caption", released[0].text.toString())

    queue.clear()
    assertTrue(queue.poll(3_000L).isEmpty())
  }

  @Test
  fun `TrackInspector maps real audio and subtitle groups accurately and keeps unsupported state`() {
    val engAac =
      Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setLanguage("en")
        .setChannelCount(2)
        .setAverageBitrate(192_000)
        .setLabel("English Stereo")
        .build()
    val spaEac3 =
      Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_E_AC3)
        .setLanguage("es")
        .setChannelCount(6)
        .setAverageBitrate(384_000)
        .build()

    val embeddedSrt =
      Format.Builder()
        .setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
        .setLanguage("fr")
        .setLabel("French Embedded")
        .build()
    val externalSubUri = "content://downloads/public_downloads/99"
    val externalVtt =
      Format.Builder()
        .setId(externalSubUri)
        .setSampleMimeType(MimeTypes.TEXT_VTT)
        .setLanguage("en")
        .setLabel("movie.en.vtt")
        .build()
    val unsupportedPgs =
      Format.Builder()
        .setSampleMimeType(MimeTypes.APPLICATION_PGS)
        .setLanguage("ja")
        .build()

    val audioGroup1 =
      Tracks.Group(
        TrackGroup(engAac),
        false,
        intArrayOf(C.FORMAT_HANDLED),
        booleanArrayOf(true),
      )
    val audioGroup2 =
      Tracks.Group(
        TrackGroup(spaEac3),
        false,
        intArrayOf(C.FORMAT_HANDLED),
        booleanArrayOf(false),
      )
    val subGroup1 =
      Tracks.Group(
        TrackGroup(embeddedSrt),
        false,
        intArrayOf(C.FORMAT_HANDLED),
        booleanArrayOf(false),
      )
    val subGroup2 =
      Tracks.Group(
        TrackGroup(externalVtt),
        false,
        intArrayOf(C.FORMAT_HANDLED),
        booleanArrayOf(true),
      )
    val subGroup3 =
      Tracks.Group(
        TrackGroup(unsupportedPgs),
        false,
        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
        booleanArrayOf(false),
      )

    val tracks = Tracks(listOf(audioGroup1, audioGroup2, subGroup1, subGroup2, subGroup3))

    val audioOptions = TrackInspector.extractAudioTracks(tracks)
    assertEquals(2, audioOptions.size)
    assertEquals("English Stereo", audioOptions[0].title)
    assertEquals("AAC", audioOptions[0].codecLabel)
    assertEquals("Stereo", audioOptions[0].channelLabel)
    assertTrue(audioOptions[0].isSelected)
    assertEquals("Spanish", audioOptions[1].languageDisplay)
    assertEquals("E-AC-3", audioOptions[1].codecLabel)
    assertEquals("5.1 Surround", audioOptions[1].channelLabel)
    assertFalse(audioOptions[1].isSelected)

    val externalAttachment =
      ExternalSubtitleAttachment(
        videoId = "v1",
        subtitleUri = externalSubUri,
        displayName = "movie.en.vtt",
        mimeType = MimeTypes.TEXT_VTT,
        language = "en",
      )
    val subOptions = TrackInspector.extractSubtitleTracks(tracks, listOf(externalAttachment))
    assertEquals(3, subOptions.size)
    assertEquals(SubtitleTrackOrigin.EMBEDDED, subOptions[0].origin)
    assertTrue(subOptions[0].isSupported)
    assertFalse(subOptions[0].supportsNegativeDelay)

    assertEquals(SubtitleTrackOrigin.EXTERNAL_SAF, subOptions[1].origin)
    assertTrue(subOptions[1].isSelected)
    assertTrue(subOptions[1].supportsNegativeDelay)

    assertFalse(subOptions[2].isSupported)
    assertEquals("PGS", subOptions[2].formatLabel)
  }

  @Test
  fun `ExternalSubtitleDiscovery detects sibling SRT and persists SAF attachment with delay`() =
    runBlocking {
      val tempDir = File(context.cacheDir, "sub_discovery_test").apply { mkdirs() }
      val videoFile = File(tempDir, "CinemaClip.mkv").apply { writeText("video") }
      val matchingSrt =
        File(tempDir, "CinemaClip.en.srt").apply {
          writeText("1\n00:00:01,000 --> 00:00:03,000\nDetected caption\n")
        }
      File(tempDir, "CinemaClip.idx").apply { writeText("unsupported") }
      File(tempDir, "OtherMovie.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nOther\n") }

      val safSrtFile =
        File(tempDir, "Imported.es.srt").apply {
          writeText("1\n00:00:01,000 --> 00:00:02,000\nHola\n")
        }
      val safUri = Uri.fromFile(safSrtFile)

      val discovery = ExternalSubtitleDiscovery(context, database.externalSubtitleDao())

      // Persist an external SAF subtitle + verify unsupported SAF rejection
      val badResult =
        discovery.registerSafSubtitle("vid_1", Uri.fromFile(File(tempDir, "CinemaClip.idx")))
      assertTrue(badResult is com.example.player.SubtitleImportResult.UnsupportedFormat)

      val okResult = discovery.registerSafSubtitle("vid_1", safUri)
      assertTrue(okResult is com.example.player.SubtitleImportResult.Success)
      discovery.saveSubtitleDelay("vid_1", safUri.toString(), -500L)

      val video =
        VideoItem(
          id = "vid_1",
          uri = Uri.fromFile(videoFile).toString(),
          title = "CinemaClip.mkv",
          folderName = "Test",
          durationMs = 60_000L,
          width = 1920,
          height = 1080,
          sizeBytes = 1024L,
          mimeType = "video/x-matroska",
          sourceType = VideoSourceType.LOCAL_URI,
          dateAddedMs = 1_000L,
        )

      val loaded = discovery.loadSubtitlesForVideo(video)
      assertEquals(2, loaded.size)
      assertEquals(safUri.toString(), loaded[0].subtitleUri)
      assertEquals(-500L, loaded[0].delayMs)
      assertFalse(loaded[0].isAutoDiscovered)
      assertEquals(Uri.fromFile(matchingSrt).toString(), loaded[1].subtitleUri)
      assertTrue(loaded[1].isAutoDiscovered)
      assertEquals("en", loaded[1].language)
    }

  @Test
  fun `AuraPlayerManager configures Media3 subtitle disable and preferred audio language parameters`() {
    val video =
      VideoItem(
        id = "v1",
        uri = "content://media/external/video/media/10",
        title = "Sample",
        folderName = "Movies",
        durationMs = 60_000L,
        width = 1920,
        height = 1080,
        sizeBytes = 5_000_000L,
        mimeType = "video/mp4",
        sourceType = VideoSourceType.MEDIASTORE,
        dateAddedMs = 1_000L,
      )

    playerManager.playQueue(
      videos = listOf(video),
      startIndex = 0,
      resumeSavedPosition = false,
      initialSpeed = 1.0f,
      aspectMode = AspectResizeMode.FIT,
      subtitlesEnabled = false,
      preferredAudioLanguage = "es",
    )

    val player = playerManager.currentPlayer!!
    assertTrue(player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
    assertEquals(listOf("es"), player.trackSelectionParameters.preferredAudioLanguages)
    assertFalse(playerManager.state.value.subtitlesEnabled)

    playerManager.setSubtitlesEnabled(true)
    assertFalse(player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
    assertTrue(playerManager.state.value.subtitlesEnabled)

    playerManager.setPreferredAudioLanguage("ja")
    assertEquals(listOf("ja"), player.trackSelectionParameters.preferredAudioLanguages)
  }
}
