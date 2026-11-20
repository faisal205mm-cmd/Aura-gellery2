package com.example

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.Mp4Extractor
import com.example.player.AuraAviExtractor
import com.example.player.AuraExtractorsFactory
import com.example.player.AuraMediaCodecSelector
import com.example.player.AviCodecSupportCategory
import com.example.player.AviContainerInspector
import com.example.player.PlaybackErrorClassifier
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@OptIn(UnstableApi::class)
class AviAndContainerCompatibilityTest {

  @Test
  fun `AviContainerInspector separates AVI container from embedded FourCC video and audio codecs`() {
    val h264Avi = buildSyntheticAvi(videoFourCc = "h264", audioFormatTag = 0x0055, width = 1280, height = 720)
    val h264Result = AviContainerInspector.inspectFilePrefixBytes(h264Avi)
    assertNotNull(h264Result)
    assertEquals(MimeTypes.VIDEO_H264, h264Result!!.primaryVideoStream!!.videoCodec!!.sampleMimeType)
    assertEquals("h264", h264Result.primaryVideoStream!!.videoCodec!!.fourCc)
    assertEquals(AviCodecSupportCategory.ANDROID_STANDARD, h264Result.primaryVideoStream!!.videoCodec!!.category)
    assertEquals(MimeTypes.AUDIO_MPEG, h264Result.primaryAudioStream!!.audioCodec!!.sampleMimeType)

    val xvidAvi = buildSyntheticAvi(videoFourCc = "XVID", audioFormatTag = 0x2000, width = 1920, height = 1080)
    val xvidResult = AviContainerInspector.inspectFilePrefixBytes(xvidAvi)!!
    assertEquals(MimeTypes.VIDEO_MP4V, xvidResult.primaryVideoStream!!.videoCodec!!.sampleMimeType)
    assertTrue(xvidResult.primaryVideoStream!!.videoCodec!!.displayLabel.contains("Xvid"))
    assertEquals(MimeTypes.AUDIO_AC3, xvidResult.primaryAudioStream!!.audioCodec!!.sampleMimeType)

    val div3Avi = buildSyntheticAvi(videoFourCc = "DIV3", audioFormatTag = 0x0001, width = 640, height = 480)
    val div3Result = AviContainerInspector.inspectFilePrefixBytes(div3Avi)!!
    assertEquals(MimeTypes.VIDEO_MP43, div3Result.primaryVideoStream!!.videoCodec!!.sampleMimeType)
    assertEquals(
      AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
      div3Result.primaryVideoStream!!.videoCodec!!.category,
    )
    assertEquals(MimeTypes.AUDIO_RAW, div3Result.primaryAudioStream!!.audioCodec!!.sampleMimeType)

    val hevcAvi = buildSyntheticAvi(videoFourCc = "HEVC", audioFormatTag = 0x00FF, width = 1920, height = 1080)
    val hevcResult = AviContainerInspector.inspectFilePrefixBytes(hevcAvi)!!
    assertEquals(MimeTypes.VIDEO_H265, hevcResult.primaryVideoStream!!.videoCodec!!.sampleMimeType)
  }

  @Test
  fun `AuraAviExtractor extracts lowercase h264 AVI with odd chunk padding and idx1 keyframes`() {
    val videoFrame1 = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x11, 0x22) // 7 bytes (odd)
    val audioFrame1 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
    val videoFrame2 = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x33) // 6 bytes (even)

    val aviBytes =
      buildSyntheticAvi(
        videoFourCc = "h264",
        audioFormatTag = 0x0055,
        width = 1280,
        height = 720,
        videoPayload1 = videoFrame1,
        audioPayload1 = audioFrame1,
        videoPayload2 = videoFrame2,
      )

    val extractor = AuraAviExtractor()
    val probeInput = ByteArrayExtractorInput(aviBytes)
    assertTrue(extractor.sniff(probeInput))

    // Must not falsely sniff WAV or MP4 or MKV
    assertFalse(extractor.sniff(ByteArrayExtractorInput("RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray())))
    assertFalse(extractor.sniff(ByteArrayExtractorInput(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()))))

    val output = RecordingExtractorOutput()
    extractor.init(output)

    val readInput = ByteArrayExtractorInput(aviBytes)
    val positionHolder = PositionHolder()
    var iterations = 0
    while (iterations++ < 200) {
      val result = extractor.read(readInput, positionHolder)
      when (result) {
        Extractor.RESULT_END_OF_INPUT -> break
        Extractor.RESULT_SEEK -> readInput.setPosition(positionHolder.position)
      }
    }

    assertTrue(output.tracksEnded)
    assertNotNull(output.seekMap)
    assertTrue(output.seekMap!!.isSeekable)

    val videoTrack = output.tracks[0]
    val audioTrack = output.tracks[1]
    assertNotNull(videoTrack)
    assertNotNull(audioTrack)
    assertEquals(MimeTypes.VIDEO_H264, videoTrack!!.lastFormat?.sampleMimeType)
    assertEquals("h264", videoTrack.lastFormat?.codecs)
    assertEquals(MimeTypes.VIDEO_AVI, videoTrack.lastFormat?.containerMimeType)
    assertEquals(1280, videoTrack.lastFormat?.width)
    assertEquals(720, videoTrack.lastFormat?.height)

    assertEquals(MimeTypes.AUDIO_MPEG, audioTrack!!.lastFormat?.sampleMimeType)
    assertEquals(2, videoTrack.samples.size)
    assertEquals(1, audioTrack.samples.size)
    assertArrayEquals(videoFrame1, videoTrack.samples[0].data)
    assertTrue((videoTrack.samples[0].flags and C.BUFFER_FLAG_KEY_FRAME) != 0)
    assertArrayEquals(videoFrame2, videoTrack.samples[1].data)
    assertEquals(0, videoTrack.samples[1].flags and C.BUFFER_FLAG_KEY_FRAME)
    assertArrayEquals(audioFrame1, audioTrack.samples[0].data)
  }

  @Test
  fun `AuraAviExtractor emits DIV3 track format cleanly for honest unsupported codec diagnosis`() {
    val div3Bytes = buildSyntheticAvi(videoFourCc = "DIV3", audioFormatTag = 0x0055, width = 640, height = 360)
    val extractor = AuraAviExtractor()
    val output = RecordingExtractorOutput()
    extractor.init(output)

    val input = ByteArrayExtractorInput(div3Bytes)
    val holder = PositionHolder()
    var steps = 0
    while (steps++ < 100) {
      val res = extractor.read(input, holder)
      if (res == Extractor.RESULT_END_OF_INPUT) break
      if (res == Extractor.RESULT_SEEK) input.setPosition(holder.position)
    }

    val videoFormat = output.tracks[0]?.lastFormat
    assertNotNull(videoFormat)
    assertEquals(MimeTypes.VIDEO_MP43, videoFormat?.sampleMimeType)
    assertEquals("DIV3", videoFormat?.codecs)
    assertEquals(MimeTypes.VIDEO_AVI, videoFormat?.containerMimeType)
  }

  @Test
  fun `AuraExtractorsFactory upgrades AVI while preserving MP4, MKV, WebM, and MOV extractors`() {
    val factory = AuraExtractorsFactory()

    val aviExtractors =
      factory.createExtractors(Uri.parse("file:///movies/sample.avi"), mutableMapOf())
    assertTrue(aviExtractors.first() is AuraAviExtractor)
    assertFalse(aviExtractors.any { it is AviExtractor })
    assertTrue(aviExtractors.any { it is Mp4Extractor })
    assertTrue(aviExtractors.any { it is MatroskaExtractor })

    val mp4Extractors =
      factory.createExtractors(Uri.parse("file:///movies/clip.mp4"), mutableMapOf())
    assertTrue(mp4Extractors.any { it is Mp4Extractor })
    assertTrue(mp4Extractors.any { it is AuraAviExtractor })

    val mkvExtractors =
      factory.createExtractors(Uri.parse("file:///movies/cinema.mkv"), mutableMapOf())
    assertTrue(mkvExtractors.any { it is MatroskaExtractor })

    val webmExtractors =
      factory.createExtractors(Uri.parse("file:///movies/trailer.webm"), mutableMapOf())
    assertTrue(webmExtractors.any { it is MatroskaExtractor })

    val movExtractors =
      factory.createExtractors(Uri.parse("file:///movies/camera.mov"), mutableMapOf())
    assertTrue(movExtractors.any { it is Mp4Extractor })
  }

  @Test
  fun `PlaybackErrorClassifier never reports AVI as a video codec and formats container vs codec accurately`() {
    // 1. Format label never returns bare "AVI" as codec
    val genericAviLabel = PlaybackErrorClassifier.formatCodecLabel(MimeTypes.VIDEO_AVI)
    assertFalse(genericAviLabel.equals("AVI", ignoreCase = true))

    val div3Label = PlaybackErrorClassifier.formatCodecLabel(MimeTypes.VIDEO_AVI, "DIV3")
    assertTrue(div3Label.contains("DivX 3"))

    // 2. Track unsupported banner for AVI + DIV3 shows true codec, never "Video codec (AVI)"
    val unsupportedAviTrack =
      Format.Builder()
        .setContainerMimeType(MimeTypes.VIDEO_AVI)
        .setSampleMimeType(MimeTypes.VIDEO_MP43)
        .setCodecs("DIV3")
        .build()
    val tracks =
      Tracks(
        listOf(
          Tracks.Group(
            TrackGroup(unsupportedAviTrack),
            false,
            intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
            booleanArrayOf(false),
          )
        )
      )
    val trackWarning = PlaybackErrorClassifier.findUnsupportedVideoTrackMessage(tracks)
    assertNotNull(trackWarning)
    assertFalse(trackWarning!!.contains("Video codec (AVI)"))
    assertTrue(trackWarning.contains("DivX 3") || trackWarning.contains("MS-MPEG4 v3"))
    assertTrue(trackWarning.contains("AVI"))

    // 3. Container parse error says container, not streaming URL error
    val containerErr =
      PlaybackException(
        "Malformed RIFF",
        null,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
      )
    val containerDiag =
      PlaybackErrorClassifier.classify(
        error = containerErr,
        videoMimeType = MimeTypes.VIDEO_H264,
        usingSoftwareFallback = false,
        softwareDecoderAvailable = true,
        videoCodecs = "H264",
        containerMimeType = MimeTypes.VIDEO_AVI,
      )
    assertEquals("Unsupported or Corrupted Container", containerDiag.title)
    assertTrue(containerDiag.appError.message.contains("AVI"))

    // 4. Hardware decoder format failure with available SW decoder enables SW fallback retry
    val formatUnsupported =
      PlaybackException(
        "HW rejected ASP",
        null,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
      )
    val swFallbackDiag =
      PlaybackErrorClassifier.classify(
        error = formatUnsupported,
        videoMimeType = MimeTypes.VIDEO_MP4V,
        usingSoftwareFallback = false,
        softwareDecoderAvailable = true,
        videoCodecs = "XVID",
        containerMimeType = MimeTypes.VIDEO_AVI,
      )
    assertTrue(swFallbackDiag.canRetryWithSoftwareDecoder)
    assertTrue(swFallbackDiag.appError.message.contains("Xvid"))
  }

  @Test
  fun `AuraMediaCodecSelector expands alias MIMEs cleanly and avoids raw container lookup`() {
    assertTrue(
      AuraMediaCodecSelector.resolveDecoderLookupMimeTypes(MimeTypes.VIDEO_AVI, null).isEmpty()
    )
    assertEquals(
      listOf(MimeTypes.VIDEO_MP4V),
      AuraMediaCodecSelector.resolveDecoderLookupMimeTypes(MimeTypes.VIDEO_AVI, "XVID"),
    )
    assertEquals(
      listOf("video/x-xvid", MimeTypes.VIDEO_MP4V),
      AuraMediaCodecSelector.expandCompatibleMimeTypes("video/x-xvid"),
    )
    assertEquals(
      listOf("video/h264", MimeTypes.VIDEO_H264),
      AuraMediaCodecSelector.expandCompatibleMimeTypes("video/h264"),
    )
    assertNull(AviContainerInspector.formatContainerLabel(null, "file:///test/unknown.bin"))
    assertEquals("WebM", AviContainerInspector.formatContainerLabel(MimeTypes.VIDEO_WEBM))
  }

  // --- Helpers for constructing valid little-endian RIFF/AVI bitstreams in tests ---

  private fun buildSyntheticAvi(
    videoFourCc: String,
    audioFormatTag: Int,
    width: Int,
    height: Int,
    videoPayload1: ByteArray = byteArrayOf(0x01, 0x02, 0x03, 0x04),
    audioPayload1: ByteArray = byteArrayOf(0x0A, 0x0B, 0x0C, 0x0D),
    videoPayload2: ByteArray = byteArrayOf(0x05, 0x06, 0x07, 0x08),
  ): ByteArray {
    // Build strl video (stream 0)
    val strhVideo =
      leBytes(56) {
        putAscii("vids")
        putAscii(videoFourCc.padEnd(4, ' ').take(4))
        putInt(0) // flags
        putInt(0) // priority/lang
        putInt(0) // initialFrames
        putInt(1) // scale
        putInt(25) // rate (25 fps)
        putInt(0) // start
        putInt(2) // length = 2 frames
        putInt(65536) // suggestedBufferSize
        putInt(0) // quality
        putInt(0) // sampleSize
        putShort(0); putShort(0); putShort(width.toShort()); putShort(height.toShort())
      }
    val strfVideo =
      leBytes(40) {
        putInt(40) // biSize
        putInt(width)
        putInt(height)
        putShort(1) // planes
        putShort(24) // bitCount
        putAscii(videoFourCc.padEnd(4, ' ').take(4)) // biCompression
        putInt(width * height * 3)
        putInt(0); putInt(0); putInt(0); putInt(0)
      }
    val strlVideoBody =
      ByteArrayOutputStream().apply {
        writeChunk("strh", strhVideo)
        writeChunk("strf", strfVideo)
      }.toByteArray()

    // Build strl audio (stream 1)
    val strhAudio =
      leBytes(56) {
        putAscii("auds")
        putInt(0)
        putInt(0); putInt(0); putInt(0)
        putInt(1) // scale
        putInt(44100) // rate
        putInt(0)
        putInt(1) // length
        putInt(4096)
        putInt(0)
        putInt(1)
        putShort(0); putShort(0); putShort(0); putShort(0)
      }
    val strfAudio =
      leBytes(18) {
        putShort(audioFormatTag.toShort())
        putShort(2) // channels
        putInt(44100) // sampleRate
        putInt(16000) // avgBytesPerSec
        putShort(4) // blockAlign
        putShort(16) // bitsPerSample
        putShort(0) // cbSize
      }
    val strlAudioBody =
      ByteArrayOutputStream().apply {
        writeChunk("strh", strhAudio)
        writeChunk("strf", strfAudio)
      }.toByteArray()

    // avih chunk (56 bytes)
    val avih =
      leBytes(56) {
        putInt(40_000) // microSecPerFrame (25fps -> 40ms)
        putInt(125_000) // maxBytesPerSec
        putInt(0) // padding
        putInt(0x10) // flags (has index)
        putInt(2) // totalFrames
        putInt(0) // initialFrames
        putInt(2) // streams
        putInt(65536) // suggestedBufferSize
        putInt(width)
        putInt(height)
        putInt(0); putInt(0); putInt(0); putInt(0)
      }

    val hdrlBody =
      ByteArrayOutputStream().apply {
        writeChunk("avih", avih)
        writeList("strl", strlVideoBody)
        writeList("strl", strlAudioBody)
      }.toByteArray()

    // movi body & idx1 offsets (relative to 'movi' 4CC tag, standard AVI: first chunk at +4)
    val moviChunks = ByteArrayOutputStream()
    val v1OffsetRel = 4 + moviChunks.size()
    moviChunks.writeChunk("00dc", videoPayload1)
    val a1OffsetRel = 4 + moviChunks.size()
    moviChunks.writeChunk("01wb", audioPayload1)
    val v2OffsetRel = 4 + moviChunks.size()
    moviChunks.writeChunk("00dc", videoPayload2)
    val moviBody = moviChunks.toByteArray()

    val idx1 =
      leBytes(48) {
        // 00dc #1 (keyframe)
        putAscii("00dc"); putInt(0x10); putInt(v1OffsetRel); putInt(videoPayload1.size)
        // 01wb #1 (keyframe audio)
        putAscii("01wb"); putInt(0x10); putInt(a1OffsetRel); putInt(audioPayload1.size)
        // 00dc #2 (delta frame)
        putAscii("00dc"); putInt(0x00); putInt(v2OffsetRel); putInt(videoPayload2.size)
      }

    val riffBody =
      ByteArrayOutputStream().apply {
        write("AVI ".toByteArray(Charsets.US_ASCII))
        writeList("hdrl", hdrlBody)
        writeList("movi", moviBody)
        writeChunk("idx1", idx1)
      }.toByteArray()

    return ByteArrayOutputStream().apply {
      write("RIFF".toByteArray(Charsets.US_ASCII))
      write(leInt(riffBody.size))
      write(riffBody)
    }.toByteArray()
  }

  private fun leBytes(size: Int, fill: ByteBuffer.() -> Unit): ByteArray {
    val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    buf.fill()
    return buf.array()
  }

  private fun ByteBuffer.putAscii(s: String) {
    put(s.toByteArray(Charsets.US_ASCII))
  }

  private fun leInt(value: Int): ByteArray =
    ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

  private fun ByteArrayOutputStream.writeChunk(fourCc: String, payload: ByteArray) {
    write(fourCc.toByteArray(Charsets.US_ASCII))
    write(leInt(payload.size))
    write(payload)
    if ((payload.size and 1) != 0) write(0)
  }

  private fun ByteArrayOutputStream.writeList(listType: String, body: ByteArray) {
    write("LIST".toByteArray(Charsets.US_ASCII))
    write(leInt(body.size + 4))
    write(listType.toByteArray(Charsets.US_ASCII))
    write(body)
    if ((body.size and 1) != 0) write(0)
  }

  private data class RecordedSample(val timeUs: Long, val flags: Int, val data: ByteArray)

  private class RecordingTrackOutput : TrackOutput {
    var lastFormat: Format? = null
    private val currentBuffer = ByteArrayOutputStream()
    val samples = mutableListOf<RecordedSample>()

    override fun format(format: Format) {
      lastFormat = format
    }

    override fun sampleData(
      input: DataReader,
      length: Int,
      allowEndOfInput: Boolean,
      sampleDataPart: Int,
    ): Int {
      val tmp = ByteArray(length)
      val read = input.read(tmp, 0, length)
      if (read == C.RESULT_END_OF_INPUT) {
        return if (allowEndOfInput) C.RESULT_END_OF_INPUT else throw java.io.EOFException()
      }
      currentBuffer.write(tmp, 0, read)
      return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
      val tmp = ByteArray(length)
      data.readBytes(tmp, 0, length)
      currentBuffer.write(tmp, 0, length)
    }

    override fun sampleMetadata(
      timeUs: Long,
      flags: Int,
      size: Int,
      offset: Int,
      cryptoData: TrackOutput.CryptoData?,
    ) {
      val all = currentBuffer.toByteArray()
      currentBuffer.reset()
      val sliceStart = (all.size - size - offset).coerceAtLeast(0)
      val sliceEnd = (sliceStart + size).coerceAtMost(all.size)
      samples.add(RecordedSample(timeUs, flags, all.copyOfRange(sliceStart, sliceEnd)))
    }
  }

  private class RecordingExtractorOutput : ExtractorOutput {
    val tracks = mutableMapOf<Int, RecordingTrackOutput>()
    var tracksEnded = false
    var seekMap: SeekMap? = null

    override fun track(id: Int, type: Int): TrackOutput =
      tracks.getOrPut(id) { RecordingTrackOutput() }

    override fun endTracks() {
      tracksEnded = true
    }

    override fun seekMap(seekMap: SeekMap) {
      this.seekMap = seekMap
    }
  }

  private class ByteArrayExtractorInput(private val data: ByteArray) : ExtractorInput {
    private var readPosition = 0
    private var peekPosition = 0

    fun setPosition(pos: Long) {
      readPosition = pos.toInt()
      peekPosition = readPosition
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      if (readPosition >= data.size) return C.RESULT_END_OF_INPUT
      val count = minOf(length, data.size - readPosition)
      System.arraycopy(data, readPosition, buffer, offset, count)
      readPosition += count
      peekPosition = readPosition
      return count
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
      if (readPosition + length > data.size) {
        if (allowEndOfInput) return false
        throw java.io.EOFException()
      }
      System.arraycopy(data, readPosition, target, offset, length)
      readPosition += length
      peekPosition = readPosition
      return true
    }

    override fun readFully(target: ByteArray, offset: Int, length: Int) {
      readFully(target, offset, length, false)
    }

    override fun skip(length: Int): Int {
      if (readPosition >= data.size) return C.RESULT_END_OF_INPUT
      val count = minOf(length, data.size - readPosition)
      readPosition += count
      peekPosition = readPosition
      return count
    }

    override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
      if (readPosition + length > data.size) {
        if (allowEndOfInput) return false
        throw java.io.EOFException()
      }
      readPosition += length
      peekPosition = readPosition
      return true
    }

    override fun skipFully(length: Int) {
      skipFully(length, false)
    }

    override fun peek(target: ByteArray, offset: Int, length: Int): Int {
      if (peekPosition >= data.size) return C.RESULT_END_OF_INPUT
      val count = minOf(length, data.size - peekPosition)
      System.arraycopy(data, peekPosition, target, offset, count)
      peekPosition += count
      return count
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
      if (peekPosition + length > data.size) {
        if (allowEndOfInput) return false
        throw java.io.EOFException()
      }
      System.arraycopy(data, peekPosition, target, offset, length)
      peekPosition += length
      return true
    }

    override fun peekFully(target: ByteArray, offset: Int, length: Int) {
      peekFully(target, offset, length, false)
    }

    override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
      if (peekPosition + length > data.size) {
        if (allowEndOfInput) return false
        throw java.io.EOFException()
      }
      peekPosition += length
      return true
    }

    override fun advancePeekPosition(length: Int) {
      advancePeekPosition(length, false)
    }

    override fun resetPeekPosition() {
      peekPosition = readPosition
    }

    override fun getPeekPosition(): Long = peekPosition.toLong()

    override fun getPosition(): Long = readPosition.toLong()

    override fun getLength(): Long = data.size.toLong()

    override fun <E : Throwable> setRetryPosition(position: Long, e: E) {
      readPosition = position.toInt()
      peekPosition = readPosition
      throw e
    }
  }
}
