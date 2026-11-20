package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.example.player.AviContainerInspector.FOURCC_AVIX
import com.example.player.AviContainerInspector.FOURCC_AVI_
import com.example.player.AviContainerInspector.FOURCC_LIST
import com.example.player.AviContainerInspector.FOURCC_RIFF
import com.example.player.AviContainerInspector.FOURCC_hdrl
import com.example.player.AviContainerInspector.FOURCC_idx1
import com.example.player.AviContainerInspector.FOURCC_movi
import com.example.player.AviContainerInspector.FOURCC_rec_
import java.io.EOFException

/**
 * Enhanced RIFF/AVI Extractor for Media3.
 *
 * Addresses Media3 1.9.2 AviExtractor gaps:
 * 1. Recognizes missing FourCC aliases (h264/x264/X264/DAVC, HEVC/H265/hvc1/hev1,
 *    MP4V/mp4v/fmp4/dx50/3IVX/3IV2/RMP4, H263/h263, VP80/VP90/AV01, MP2/ALAW/MLAW/AAC tags).
 * 2. Attaches containerMimeType (video/x-msvideo), original FourCC in Format.codecs, and
 *    stream frameRate so TrackInspector & PlaybackErrorClassifier always know the exact codec
 *    and never confuse "AVI" with a video codec.
 * 3. Emits legacy/proprietary tracks (e.g. DIV3, WMV3) cleanly to TrackOutput instead of silently
 *    dropping them so decoder probing and user diagnostics report exact codec incompatibility.
 * 4. Bounds header & index allocations cleanly for 2 GB RAM devices (Samsung Galaxy Tab T295).
 */
@OptIn(UnstableApi::class)
class AuraAviExtractor : Extractor {

  private val scratch = ParsableByteArray(12)
  private var state = STATE_SKIPPING_TO_HDRL
  private lateinit var extractorOutput: ExtractorOutput
  private var durationUs: Long = C.TIME_UNSET
  private var streamReaders: Array<AviChunkReader> = emptyArray()
  private var pendingReposition: Long = C.POSITION_UNSET.toLong()
  private var currentChunkReader: AviChunkReader? = null
  private var hdrlChunkBodySize: Int = 0
  private var hdrlBodyOddPad: Boolean = false
  private var moviStart: Long = C.POSITION_UNSET.toLong()
  private var moviEnd: Long = C.POSITION_UNSET.toLong()
  private var idx1BodySize: Int = 0
  private var idx1HasOddPad: Boolean = false
  private var seekMapHasBeenOutput: Boolean = false

  override fun sniff(input: ExtractorInput): Boolean {
    scratch.reset(12)
    if (!input.peekFully(scratch.data, 0, 12, true)) return false
    scratch.position = 0
    val riff = scratch.readLittleEndianInt()
    if (riff != FOURCC_RIFF) return false
    scratch.skipBytes(4)
    val avi = scratch.readLittleEndianInt()
    return avi == FOURCC_AVI_
  }

  override fun init(output: ExtractorOutput) {
    extractorOutput = output
  }

  override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
    if (resolvePendingReposition(input, seekPosition)) {
      return Extractor.RESULT_SEEK
    }

    while (true) {
      when (state) {
        STATE_SKIPPING_TO_HDRL -> {
          if (!sniff(input)) {
            throw ParserException.createForMalformedContainer(
              "Expected RIFF AVI container header.",
              null,
            )
          }
          input.skipFully(12)
          state = STATE_READING_HDRL_HEADER
        }

        STATE_READING_HDRL_HEADER -> {
          scratch.reset(12)
          if (!input.peekFully(scratch.data, 0, 12, true)) {
            return Extractor.RESULT_END_OF_INPUT
          }
          scratch.position = 0
          val chunkId = scratch.readLittleEndianInt()
          val chunkSize = scratch.readLittleEndianInt()
          val listType = scratch.readLittleEndianInt()
          if (chunkId == FOURCC_LIST && listType == FOURCC_hdrl) {
            val bodySize = chunkSize - 4
            if (bodySize <= 0 || bodySize > MAX_HDRL_BYTES) {
              throw ParserException.createForMalformedContainer(
                "Invalid AVI hdrl header size: $chunkSize",
                null,
              )
            }
            hdrlChunkBodySize = bodySize
            hdrlBodyOddPad = (chunkSize and 1) != 0
            input.skipFully(12)
            state = STATE_READING_HDRL_BODY
          } else {
            val skipTotal = 8L + alignEven(chunkSize.toLong())
            if (skipTotal <= 0L || !skipSafely(input, skipTotal)) {
              return Extractor.RESULT_END_OF_INPUT
            }
          }
        }

        STATE_READING_HDRL_BODY -> {
          val hdrlBuffer = ByteArray(hdrlChunkBodySize)
          input.readFully(hdrlBuffer, 0, hdrlChunkBodySize)
          if (hdrlBodyOddPad) {
            skipSafely(input, 1L)
          }
          val inspection =
            AviContainerInspector.parseHdrlBody(ParsableByteArray(hdrlBuffer))
              ?: throw ParserException.createForMalformedContainer(
                "Unable to parse AVI stream headers.",
                null,
              )
          durationUs = inspection.durationUs
          buildStreamReaders(inspection)
          state = STATE_FINDING_MOVI_HEADER
        }

        STATE_FINDING_MOVI_HEADER -> {
          if (moviStart != C.POSITION_UNSET.toLong() && input.position != moviStart) {
            pendingReposition = moviStart
            if (resolvePendingReposition(input, seekPosition)) {
              return Extractor.RESULT_SEEK
            }
          }
          scratch.reset(12)
          if (!input.peekFully(scratch.data, 0, 12, true)) {
            return Extractor.RESULT_END_OF_INPUT
          }
          scratch.position = 0
          val chunkId = scratch.readLittleEndianInt()
          val chunkSize = scratch.readLittleEndianInt()
          val listType = scratch.readLittleEndianInt()

          when {
            chunkId == FOURCC_RIFF && (listType == FOURCC_AVIX || listType == FOURCC_AVI_) -> {
              input.skipFully(12)
            }
            chunkId == FOURCC_LIST && listType == FOURCC_movi -> {
              moviStart = input.position
              moviEnd = moviStart + 8L + alignEven(chunkSize.toLong())
              if (!seekMapHasBeenOutput && input.length != C.LENGTH_UNSET.toLong() && moviEnd < input.length) {
                pendingReposition = moviEnd
                state = STATE_FINDING_IDX1_HEADER
                if (resolvePendingReposition(input, seekPosition)) {
                  return Extractor.RESULT_SEEK
                }
              } else {
                if (!seekMapHasBeenOutput) {
                  emitUnseekableMap()
                }
                input.skipFully(12)
                state = STATE_READING_SAMPLES
              }
            }
            else -> {
              val skipTotal = 8L + alignEven(chunkSize.toLong())
              if (skipTotal <= 0L || !skipSafely(input, skipTotal)) {
                return Extractor.RESULT_END_OF_INPUT
              }
            }
          }
        }

        STATE_FINDING_IDX1_HEADER -> {
          scratch.reset(8)
          if (!input.peekFully(scratch.data, 0, 8, true)) {
            emitUnseekableAndJumpToMovi(seekPosition, input)
            if (pendingReposition != C.POSITION_UNSET.toLong()) {
              return Extractor.RESULT_SEEK
            }
            continue
          }
          scratch.position = 0
          val chunkId = scratch.readLittleEndianInt()
          val chunkSize = scratch.readLittleEndianInt()
          if (chunkId == FOURCC_idx1) {
            if (chunkSize in 16..MAX_IDX1_BYTES) {
              idx1BodySize = chunkSize
              idx1HasOddPad = (chunkSize and 1) != 0
              input.skipFully(8)
              state = STATE_READING_IDX1_BODY
            } else {
              emitUnseekableAndJumpToMovi(seekPosition, input)
              if (resolvePendingReposition(input, seekPosition)) {
                return Extractor.RESULT_SEEK
              }
            }
          } else {
            val skipTotal = 8L + alignEven(chunkSize.toLong())
            val inputLen = input.length
            val canSkipMore =
              chunkId != FOURCC_RIFF &&
                skipTotal > 0L &&
                (inputLen == C.LENGTH_UNSET.toLong() || input.position + skipTotal < inputLen)
            if (canSkipMore && skipSafely(input, skipTotal)) {
              // Keep scanning until idx1 or EOF/AVIX
            } else {
              emitUnseekableAndJumpToMovi(seekPosition, input)
              if (resolvePendingReposition(input, seekPosition)) {
                return Extractor.RESULT_SEEK
              }
            }
          }
        }

        STATE_READING_IDX1_BODY -> {
          val idxBuffer = ByteArray(idx1BodySize)
          input.readFully(idxBuffer, 0, idx1BodySize)
          if (idx1HasOddPad) {
            skipSafely(input, 1L)
          }
          parseIdx1Body(ParsableByteArray(idxBuffer))
          emitBestSeekMap()
          pendingReposition = moviStart + 12L
          state = STATE_READING_SAMPLES
          if (resolvePendingReposition(input, seekPosition)) {
            return Extractor.RESULT_SEEK
          }
        }

        STATE_READING_SAMPLES -> {
          val active = currentChunkReader
          if (active != null) {
            val more = active.onChunkData(input)
            if (!more) {
              if (active.hasOddPadByte) {
                skipSafely(input, 1L)
              }
              currentChunkReader = null
            }
            return Extractor.RESULT_CONTINUE
          }

          val inputLength = input.length
          if (inputLength != C.LENGTH_UNSET.toLong() && input.position >= inputLength) {
            return Extractor.RESULT_END_OF_INPUT
          }

          scratch.reset(12)
          if (!input.peekFully(scratch.data, 0, 12, true)) {
            if (!input.peekFully(scratch.data, 0, 8, true)) {
              return Extractor.RESULT_END_OF_INPUT
            }
            scratch.position = 0
            val trailingId = scratch.readLittleEndianInt()
            val trailingSize = scratch.readLittleEndianInt()
            if (trailingSize < 0) return Extractor.RESULT_END_OF_INPUT
            val matched = findReaderForChunkId(trailingId)
            if (matched != null && trailingSize > 0) {
              input.skipFully(8)
              matched.onChunkStart(trailingSize)
              currentChunkReader = matched
              return Extractor.RESULT_CONTINUE
            }
            return Extractor.RESULT_END_OF_INPUT
          }

          scratch.position = 0
          val chunkId = scratch.readLittleEndianInt()
          val chunkSize = scratch.readLittleEndianInt()
          val maybeListType = scratch.readLittleEndianInt()

          when {
            chunkId == FOURCC_RIFF && (maybeListType == FOURCC_AVIX || maybeListType == FOURCC_AVI_) -> {
              input.skipFully(12)
            }
            chunkId == FOURCC_LIST && (maybeListType == FOURCC_movi || maybeListType == FOURCC_rec_) -> {
              input.skipFully(12)
            }
            chunkId == FOURCC_idx1 -> {
              val skipTotal = 8L + alignEven(chunkSize.toLong())
              if (skipTotal <= 0L || !skipSafely(input, skipTotal)) {
                return Extractor.RESULT_END_OF_INPUT
              }
            }
            else -> {
              val reader = findReaderForChunkId(chunkId)
              if (reader != null && chunkSize >= 0) {
                input.skipFully(8)
                if (chunkSize == 0) {
                  reader.advanceEmptyChunk()
                } else {
                  reader.onChunkStart(chunkSize)
                  currentChunkReader = reader
                }
                return Extractor.RESULT_CONTINUE
              } else {
                val skipTotal = 8L + alignEven(chunkSize.toLong())
                if (skipTotal <= 0L || !skipSafely(input, skipTotal)) {
                  return Extractor.RESULT_END_OF_INPUT
                }
              }
            }
          }
        }
      }
    }
  }

  override fun seek(position: Long, timeUs: Long) {
    pendingReposition = C.POSITION_UNSET.toLong()
    currentChunkReader = null
    if (position == 0L || moviStart == C.POSITION_UNSET.toLong()) {
      moviStart = C.POSITION_UNSET.toLong()
      if (streamReaders.isEmpty()) {
        state = STATE_SKIPPING_TO_HDRL
      } else {
        state = STATE_FINDING_MOVI_HEADER
      }
    } else {
      state = STATE_READING_SAMPLES
      for (reader in streamReaders) {
        reader.onSeekToPosition(position)
      }
    }
  }

  override fun release() = Unit

  private fun buildStreamReaders(inspection: AviInspectionResult) {
    val list = ArrayList<AviChunkReader>(inspection.streams.size)
    for (stream in inspection.streams) {
      val formatBuilder =
        Format.Builder()
          .setId(stream.streamIndex.toString())
          .setContainerMimeType(MimeTypes.VIDEO_AVI)
      if (!stream.label.isNullOrBlank()) {
        formatBuilder.setLabel(stream.label)
      }
      if (stream.suggestedBufferSize > 0) {
        formatBuilder.setMaxInputSize(stream.suggestedBufferSize)
      }

      if (stream.trackType == C.TRACK_TYPE_VIDEO && stream.videoCodec != null) {
        formatBuilder
          .setSampleMimeType(stream.videoCodec.sampleMimeType)
          .setCodecs(stream.videoCodec.fourCc)
          .setWidth(stream.width)
          .setHeight(stream.height)
        if (stream.frameRate > 0f) {
          formatBuilder.setFrameRate(stream.frameRate)
        }
        if (stream.videoInitializationData.isNotEmpty()) {
          formatBuilder.setInitializationData(stream.videoInitializationData)
        }
      } else if (stream.trackType == C.TRACK_TYPE_AUDIO && stream.audioCodec != null) {
        val ac = stream.audioCodec
        formatBuilder
          .setSampleMimeType(ac.sampleMimeType)
          .setCodecs("0x${ac.formatTag.toString(16)}")
          .setChannelCount(ac.channels)
          .setSampleRate(ac.sampleRateHz)
        if (ac.pcmEncoding != C.ENCODING_INVALID) {
          formatBuilder.setPcmEncoding(ac.pcmEncoding)
        }
        if (ac.averageBytesPerSec > 0) {
          formatBuilder.setAverageBitrate(ac.averageBytesPerSec * 8)
        }
        if (ac.initializationData.isNotEmpty()) {
          formatBuilder.setInitializationData(ac.initializationData)
        }
      } else {
        continue
      }

      val trackOutput = extractorOutput.track(stream.streamIndex, stream.trackType)
      trackOutput.format(formatBuilder.build())
      list.add(
        AviChunkReader(
          streamIndex = stream.streamIndex,
          trackType = stream.trackType,
          durationUs =
            stream.durationUs.takeIf { it > 0L }
              ?: durationUs.takeIf { it > 0L }
              ?: 1_000_000L,
          declaredChunkCount = stream.totalFramesOrChunks,
          sampleSize = stream.sampleSize,
          trackOutput = trackOutput,
        )
      )
    }
    streamReaders = list.toTypedArray()
    extractorOutput.endTracks()
  }

  private fun parseIdx1Body(idx1: ParsableByteArray) {
    if (idx1.bytesLeft() < 16) return
    val baseOffset = resolveIdx1BaseOffset(idx1)
    while (idx1.bytesLeft() >= 16) {
      val chunkId = idx1.readLittleEndianInt()
      val flags = idx1.readLittleEndianInt()
      val relativeOrAbsoluteOffset = idx1.readLittleEndianInt().toLong() and 0xFFFFFFFFL
      val offset = relativeOrAbsoluteOffset + baseOffset
      idx1.skipBytes(4) // size
      val reader = findReaderForChunkId(chunkId) ?: continue
      if (flags and AVIIF_KEYFRAME != 0) {
        reader.appendKeyFrameToIndex(offset)
      }
      reader.incrementIndexChunkCount()
    }
    for (reader in streamReaders) {
      reader.compactIndex()
    }
  }

  private fun resolveIdx1BaseOffset(idx1: ParsableByteArray): Long {
    if (idx1.bytesLeft() < 16) return 0L
    val startPos = idx1.position
    idx1.skipBytes(8)
    val firstOffset = idx1.readLittleEndianInt().toLong() and 0xFFFFFFFFL
    idx1.position = startPos
    return when {
      firstOffset < moviStart -> {
        // Offsets are usually relative to the 'movi' tag (at moviStart + 8 -> chunk at +4).
        // Some muxers use offset 0 relative to movi payload start (moviStart + 12).
        if (firstOffset < 4L) moviStart + 12L else moviStart + 8L
      }
      else -> 0L
    }
  }

  private fun emitUnseekableAndJumpToMovi(seekPosition: PositionHolder, input: ExtractorInput) {
    emitUnseekableMap()
    pendingReposition = moviStart + 12L
    state = STATE_READING_SAMPLES
    resolvePendingReposition(input, seekPosition)
  }

  private fun emitUnseekableMap() {
    if (seekMapHasBeenOutput) return
    extractorOutput.seekMap(SeekMap.Unseekable(durationUs))
    seekMapHasBeenOutput = true
  }

  private fun emitBestSeekMap() {
    if (seekMapHasBeenOutput) return
    val hasSeekableVideo =
      streamReaders.any { it.trackType == C.TRACK_TYPE_VIDEO && it.hasKeyframes() }
    val hasAnySeekable = streamReaders.any { it.hasKeyframes() }
    if (hasSeekableVideo || hasAnySeekable) {
      extractorOutput.seekMap(AviSeekMap(durationUs, streamReaders))
    } else {
      extractorOutput.seekMap(SeekMap.Unseekable(durationUs))
    }
    seekMapHasBeenOutput = true
  }

  private fun findReaderForChunkId(chunkId: Int): AviChunkReader? {
    for (reader in streamReaders) {
      if (reader.handlesChunkId(chunkId)) return reader
    }
    return null
  }

  private fun resolvePendingReposition(
    input: ExtractorInput,
    seekPosition: PositionHolder,
  ): Boolean {
    val target = pendingReposition
    if (target == C.POSITION_UNSET.toLong() || target == input.position) {
      pendingReposition = C.POSITION_UNSET.toLong()
      return false
    }
    seekPosition.position = target
    pendingReposition = C.POSITION_UNSET.toLong()
    return true
  }

  private fun skipSafely(input: ExtractorInput, bytesToSkip: Long): Boolean {
    var remaining = bytesToSkip
    while (remaining > 0L) {
      val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
      try {
        if (!input.skipFully(step, true)) {
          return false
        }
      } catch (_: EOFException) {
        return false
      }
      remaining -= step
    }
    return true
  }

  private fun alignEven(size: Long): Long = if ((size and 1L) != 0L) size + 1L else size

  private class AviSeekMap(
    private val durationUs: Long,
    private val readers: Array<AviChunkReader>,
  ) : SeekMap {
    override fun isSeekable(): Boolean = true

    override fun getDurationUs(): Long = durationUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
      var bestResult: SeekMap.SeekPoints? = null
      for (reader in readers) {
        if (reader.trackType == C.TRACK_TYPE_VIDEO && reader.hasKeyframes()) {
          return reader.getSeekPoints(timeUs)
        }
        if (bestResult == null && reader.hasKeyframes()) {
          bestResult = reader.getSeekPoints(timeUs)
        }
      }
      return bestResult ?: SeekMap.SeekPoints(SeekPoint.START)
    }
  }

  private class AviChunkReader(
    streamIndex: Int,
    val trackType: Int,
    private val durationUs: Long,
    declaredChunkCount: Int,
    sampleSize: Int,
    private val trackOutput: TrackOutput,
  ) {
    private val chunkId: Int =
      getChunkIdFourCc(streamIndex, if (trackType == C.TRACK_TYPE_VIDEO) CHUNK_DC else CHUNK_WB)
    private val altChunkId: Int =
      if (trackType == C.TRACK_TYPE_VIDEO) getChunkIdFourCc(streamIndex, CHUNK_DB) else -1

    private val useSampleCountTiming = sampleSize > 0 && trackType == C.TRACK_TYPE_AUDIO
    private var chunkCount: Int = declaredChunkCount.coerceAtLeast(1)
    private var indexChunkCount: Int = 0
    private var indexSize: Int = 0
    private var keyFrameOffsets = LongArray(INITIAL_INDEX_CAPACITY)
    private var keyFrameIndices = IntArray(INITIAL_INDEX_CAPACITY)
    private var currentChunkIndex: Int = 0
    private var currentChunkSize: Int = 0
    private var bytesRemainingInCurrentChunk: Int = 0
    var hasOddPadByte: Boolean = false
      private set

    fun handlesChunkId(id: Int): Boolean = id == chunkId || id == altChunkId

    fun incrementIndexChunkCount() {
      indexChunkCount++
    }

    fun appendKeyFrameToIndex(offset: Long) {
      if (indexSize == keyFrameIndices.size) {
        val newLen = (keyFrameIndices.size * 3) / 2
        keyFrameOffsets = keyFrameOffsets.copyOf(newLen)
        keyFrameIndices = keyFrameIndices.copyOf(newLen)
      }
      keyFrameOffsets[indexSize] = offset
      keyFrameIndices[indexSize] = indexChunkCount
      indexSize++
    }

    fun compactIndex() {
      if (indexChunkCount > 0 && !useSampleCountTiming) {
        chunkCount = indexChunkCount
      }
      keyFrameOffsets = keyFrameOffsets.copyOf(indexSize)
      keyFrameIndices = keyFrameIndices.copyOf(indexSize)
    }

    fun hasKeyframes(): Boolean = indexSize > 0

    fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
      if (indexSize == 0) return SeekMap.SeekPoints(SeekPoint.START)
      val frameDurationUs = maxOf(1L, durationUs / maxOf(1, chunkCount))
      val targetIndex = (timeUs / frameDurationUs).toInt()
      val idx = Util.binarySearchFloor(keyFrameIndices, targetIndex, true, true)
      val first = getSeekPoint(idx, frameDurationUs)
      return if (idx + 1 < keyFrameOffsets.size && keyFrameIndices[idx] != targetIndex) {
        SeekMap.SeekPoints(first, getSeekPoint(idx + 1, frameDurationUs))
      } else {
        SeekMap.SeekPoints(first)
      }
    }

    private fun getSeekPoint(index: Int, frameDurationUs: Long): SeekPoint {
      return SeekPoint(keyFrameIndices[index].toLong() * frameDurationUs, keyFrameOffsets[index])
    }

    fun onSeekToPosition(position: Long) {
      if (indexSize == 0) {
        currentChunkIndex = 0
        return
      }
      val idx = Util.binarySearchFloor(keyFrameOffsets, position, true, true)
      currentChunkIndex = keyFrameIndices[idx]
    }

    fun onChunkStart(size: Int) {
      currentChunkSize = size
      bytesRemainingInCurrentChunk = size
      hasOddPadByte = (size and 1) != 0
    }

    fun advanceEmptyChunk() {
      currentChunkIndex++
      hasOddPadByte = false
    }

    fun onChunkData(input: ExtractorInput): Boolean {
      val written = trackOutput.sampleData(input, bytesRemainingInCurrentChunk, true)
      if (written == C.RESULT_END_OF_INPUT) {
        bytesRemainingInCurrentChunk = 0
        return false
      }
      bytesRemainingInCurrentChunk -= written
      if (bytesRemainingInCurrentChunk <= 0) {
        if (currentChunkSize > 0) {
          val timestampUs = (durationUs * currentChunkIndex.toLong()) / maxOf(1, chunkCount)
          val flags =
            if (isCurrentChunkKeyframe()) C.BUFFER_FLAG_KEY_FRAME else 0
          trackOutput.sampleMetadata(timestampUs, flags, currentChunkSize, 0, null)
        }
        currentChunkIndex++
        return false
      }
      return true
    }

    private fun isCurrentChunkKeyframe(): Boolean {
      if (trackType == C.TRACK_TYPE_AUDIO) return true
      if (indexSize == 0) return currentChunkIndex == 0
      return Util.binarySearchFloor(keyFrameIndices, currentChunkIndex, true, true).let { idx ->
        idx >= 0 && keyFrameIndices[idx] == currentChunkIndex
      }
    }

    private fun getChunkIdFourCc(streamIndex: Int, chunkTypeSuffix: Int): Int {
      val tens = streamIndex / 10
      val units = streamIndex % 10
      val digitHigh = 48 + units
      val digitLow = 48 + tens
      return (digitHigh shl 8) or digitLow or chunkTypeSuffix
    }
  }

  companion object {
    private const val STATE_SKIPPING_TO_HDRL = 0
    private const val STATE_READING_HDRL_HEADER = 1
    private const val STATE_READING_HDRL_BODY = 2
    private const val STATE_FINDING_MOVI_HEADER = 3
    private const val STATE_FINDING_IDX1_HEADER = 4
    private const val STATE_READING_IDX1_BODY = 5
    private const val STATE_READING_SAMPLES = 6

    private const val CHUNK_DC = 0x63640000 // "\0\0dc"
    private const val CHUNK_DB = 0x62640000 // "\0\0db"
    private const val CHUNK_WB = 0x62770000 // "\0\0wb"

    private const val AVIIF_KEYFRAME = 0x10
    private const val INITIAL_INDEX_CAPACITY = 512
    private const val MAX_HDRL_BYTES = 8 * 1024 * 1024
    private const val MAX_IDX1_BYTES = 16 * 1024 * 1024
  }
}
