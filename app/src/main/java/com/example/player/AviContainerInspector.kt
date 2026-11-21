package com.example.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class AviCodecSupportCategory {
  ANDROID_STANDARD,
  PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
  UNKNOWN,
}

data class AviVideoCodecDescriptor(
  val fourCc: String,
  val sampleMimeType: String,
  val displayLabel: String,
  val category: AviCodecSupportCategory,
)

data class AviAudioCodecDescriptor(
  val formatTag: Int,
  val sampleMimeType: String,
  val displayLabel: String,
  val channels: Int,
  val sampleRateHz: Int,
  val averageBytesPerSec: Int,
  val blockAlign: Int,
  val bitsPerSample: Int,
  val pcmEncoding: Int,
  val initializationData: List<ByteArray>,
)

data class AviStreamInfo(
  val streamIndex: Int,
  val trackType: Int,
  val durationUs: Long,
  val suggestedBufferSize: Int,
  val sampleSize: Int,
  val frameRate: Float,
  val totalFramesOrChunks: Int,
  val width: Int = 0,
  val height: Int = 0,
  val label: String? = null,
  val videoCodec: AviVideoCodecDescriptor? = null,
  val videoInitializationData: List<ByteArray> = emptyList(),
  val audioCodec: AviAudioCodecDescriptor? = null,
)

data class AviInspectionResult(
  val durationUs: Long,
  val streams: List<AviStreamInfo>,
) {
  val primaryVideoStream: AviStreamInfo?
    get() = streams.firstOrNull { it.trackType == C.TRACK_TYPE_VIDEO }

  val primaryAudioStream: AviStreamInfo?
    get() = streams.firstOrNull { it.trackType == C.TRACK_TYPE_AUDIO }
}

@androidx.annotation.OptIn(UnstableApi::class)
object AviContainerInspector {

  const val FOURCC_RIFF = 0x46464952 // "RIFF"
  const val FOURCC_AVI_ = 0x20495641 // "AVI "
  const val FOURCC_AVIX = 0x58495641 // "AVIX"
  const val FOURCC_LIST = 0x5453494C // "LIST"
  const val FOURCC_hdrl = 0x6C726468 // "hdrl"
  const val FOURCC_avih = 0x68697661 // "avih"
  const val FOURCC_strl = 0x6C727473 // "strl"
  const val FOURCC_strh = 0x68727473 // "strh"
  const val FOURCC_strf = 0x66727473 // "strf"
  const val FOURCC_strn = 0x6E727473 // "strn"
  const val FOURCC_movi = 0x69766F6D // "movi"
  const val FOURCC_idx1 = 0x31786469 // "idx1"
  const val FOURCC_rec_ = 0x20636572 // "rec "
  const val FOURCC_JUNK = 0x4B4E554A // "JUNK"
  const val FOURCC_vids = 0x73646976 // "vids"
  const val FOURCC_auds = 0x73647561 // "auds"
  const val FOURCC_txts = 0x73747874 // "txts"

  private const val MAX_URI_HEADER_READ_BYTES = 256 * 1024

  fun isAviUriOrMime(uri: String?, mimeType: String?): Boolean {
    val normalizedMime = mimeType?.trim()?.lowercase()
    if (
      normalizedMime == MimeTypes.VIDEO_AVI ||
        normalizedMime == "video/avi" ||
        normalizedMime == "video/msvideo"
    ) {
      return true
    }
    val lowerUri = uri?.lowercase().orEmpty()
    val pathPart = lowerUri.substringBefore('?').substringBefore('#')
    return pathPart.endsWith(".avi")
  }

  fun isContainerMimeType(mimeType: String?): Boolean {
    return when (mimeType?.trim()?.lowercase()) {
      MimeTypes.VIDEO_AVI,
      "video/avi",
      "video/msvideo",
      MimeTypes.VIDEO_MATROSKA,
      MimeTypes.VIDEO_MP4,
      MimeTypes.VIDEO_WEBM,
      "video/quicktime",
      MimeTypes.VIDEO_MP2T,
      MimeTypes.VIDEO_FLV -> true
      else -> false
    }
  }

  fun formatContainerLabel(containerMimeType: String?, uri: String? = null): String? {
    val mime = containerMimeType?.trim()?.lowercase()
    val lowerUri = uri?.substringBefore('?')?.substringBefore('#')?.lowercase().orEmpty()
    return when {
      mime == MimeTypes.VIDEO_AVI ||
        mime == "video/avi" ||
        mime == "video/msvideo" ||
        lowerUri.endsWith(".avi") -> "AVI (RIFF)"
      mime == MimeTypes.VIDEO_MATROSKA || lowerUri.endsWith(".mkv") -> "Matroska (MKV)"
      mime == MimeTypes.VIDEO_WEBM || lowerUri.endsWith(".webm") -> "WebM"
      mime == "video/quicktime" || lowerUri.endsWith(".mov") -> "QuickTime (MOV)"
      mime == MimeTypes.VIDEO_MP4 || lowerUri.endsWith(".mp4") || lowerUri.endsWith(".m4v") ->
        "MP4"
      mime == MimeTypes.VIDEO_MP2T || lowerUri.endsWith(".ts") -> "MPEG-TS"
      mime == MimeTypes.APPLICATION_M3U8 || lowerUri.endsWith(".m3u8") -> "HLS (.m3u8)"
      mime == MimeTypes.APPLICATION_MPD || lowerUri.endsWith(".mpd") -> "DASH (.mpd)"
      else -> null
    }
  }

  fun inspectUri(context: Context, uri: Uri): AviInspectionResult? {
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
          inspectStream(stream)
        }
      }
      .getOrNull()
  }

  fun inspectStream(inputStream: InputStream): AviInspectionResult? {
    val buffer = readUpTo(inputStream, MAX_URI_HEADER_READ_BYTES)
    return inspectFilePrefixBytes(buffer)
  }

  fun inspectFilePrefixBytes(bytes: ByteArray): AviInspectionResult? {
    if (bytes.size < 24) return null
    val data = ParsableByteArray(bytes)
    if (data.readLittleEndianInt() != FOURCC_RIFF) return null
    data.skipBytes(4) // RIFF file size
    if (data.readLittleEndianInt() != FOURCC_AVI_) return null

    while (data.bytesLeft() >= 8) {
      val chunkId = data.readLittleEndianInt()
      val chunkSize = data.readLittleEndianInt()
      if (chunkSize < 0) return null
      if (chunkId == FOURCC_LIST && data.bytesLeft() >= 4) {
        val listType = data.readLittleEndianInt()
        val bodySize = (chunkSize - 4).coerceAtLeast(0)
        if (listType == FOURCC_hdrl) {
          val available = minOf(bodySize, data.bytesLeft())
          val hdrlSlice = ParsableByteArray(bytes, data.position + available)
          hdrlSlice.position = data.position
          return parseHdrlBody(hdrlSlice)
        }
        val toSkip = alignEven(chunkSize - 4)
        if (toSkip > data.bytesLeft()) return null
        data.skipBytes(toSkip)
      } else {
        val toSkip = alignEven(chunkSize)
        if (toSkip > data.bytesLeft()) return null
        data.skipBytes(toSkip)
      }
    }
    return null
  }

  fun parseHdrlBody(hdrlBody: ParsableByteArray): AviInspectionResult? {
    val limit = hdrlBody.limit()
    var durationUs = C.TIME_UNSET
    val streams = mutableListOf<AviStreamInfo>()
    var streamIndex = 0

    while (hdrlBody.position + 8 <= limit) {
      val chunkId = hdrlBody.readLittleEndianInt()
      val rawSize = hdrlBody.readLittleEndianInt()
      if (rawSize < 0) break
      val payloadStart = hdrlBody.position
      val payloadEnd = minOf(limit, payloadStart + rawSize)

      if (chunkId == FOURCC_avih && payloadEnd - payloadStart >= 24) {
        val frameDurationUs = hdrlBody.readLittleEndianInt().toLong() and 0xFFFFFFFFL
        hdrlBody.skipBytes(12) // maxBytesPerSec, paddingGranularity, flags
        val totalFrames = hdrlBody.readLittleEndianInt().toLong() and 0xFFFFFFFFL
        if (frameDurationUs > 0L && totalFrames > 0L) {
          durationUs = frameDurationUs * totalFrames
        }
      } else if (chunkId == FOURCC_LIST && payloadEnd - payloadStart >= 4) {
        val listType = hdrlBody.readLittleEndianInt()
        if (listType == FOURCC_strl) {
          val strlEnd = payloadEnd
          parseStreamList(hdrlBody, strlEnd, streamIndex)?.let { stream ->
            streams.add(stream)
          }
          streamIndex++
        }
      }

      val paddedAdvance = payloadStart + alignEven(rawSize)
      hdrlBody.position = minOf(limit, paddedAdvance)
    }

    if (durationUs == C.TIME_UNSET) {
      durationUs =
        streams.maxOfOrNull { it.durationUs }?.takeIf { it > 0L } ?: C.TIME_UNSET
    }

    return AviInspectionResult(durationUs = durationUs, streams = streams)
  }

  private fun parseStreamList(
    data: ParsableByteArray,
    listEnd: Int,
    streamIndex: Int,
  ): AviStreamInfo? {
    var trackType = C.TRACK_TYPE_NONE
    var fccHandler = 0
    var scale = 0
    var rate = 0
    var length = 0
    var suggestedBufferSize = 0
    var sampleSize = 0
    var strhDurationUs = 0L

    var width = 0
    var height = 0
    var videoCodec: AviVideoCodecDescriptor? = null
    var videoInitData: List<ByteArray> = emptyList()
    var audioCodec: AviAudioCodecDescriptor? = null
    var streamName: String? = null

    while (data.position + 8 <= listEnd) {
      val subId = data.readLittleEndianInt()
      val subSize = data.readLittleEndianInt()
      if (subSize < 0) break
      val payloadStart = data.position
      val payloadEnd = minOf(listEnd, payloadStart + subSize)

      when (subId) {
        FOURCC_strh -> {
          if (payloadEnd - payloadStart >= 48) {
            val fccType = data.readLittleEndianInt()
            fccHandler = data.readLittleEndianInt()
            data.skipBytes(12) // flags(4), priority/lang(4), initialFrames(4)
            scale = data.readLittleEndianInt()
            rate = data.readLittleEndianInt()
            data.skipBytes(4) // start
            length = data.readLittleEndianInt()
            suggestedBufferSize = data.readLittleEndianInt()
            data.skipBytes(4) // quality
            sampleSize = data.readLittleEndianInt()

            trackType =
              when (fccType) {
                FOURCC_vids -> C.TRACK_TYPE_VIDEO
                FOURCC_auds -> C.TRACK_TYPE_AUDIO
                FOURCC_txts -> C.TRACK_TYPE_TEXT
                else -> C.TRACK_TYPE_NONE
              }
            if (rate > 0 && scale > 0 && length > 0) {
              strhDurationUs =
                Util.scaleLargeTimestamp(length.toLong(), scale.toLong() * C.MICROS_PER_SECOND, rate.toLong())
            }
          }
        }

        FOURCC_strf -> {
          val chunkLen = payloadEnd - payloadStart
          if (trackType == C.TRACK_TYPE_VIDEO && chunkLen >= 40) {
            val biSize = data.readLittleEndianInt()
            val biWidth = kotlin.math.abs(data.readLittleEndianInt())
            val biHeight = kotlin.math.abs(data.readLittleEndianInt())
            data.skipBytes(4) // biPlanes(2) + biBitCount(2)
            val biCompression = data.readLittleEndianInt()
            data.skipBytes(20) // remaining BITMAPINFOHEADER fields

            width = biWidth
            height = biHeight
            val effectiveCompression =
              if (biCompression != 0 && biCompression != 1) biCompression else fccHandler
            videoCodec = describeVideoCompression(effectiveCompression)

            val extraBytes = chunkLen - 40
            if (extraBytes in 4..4096 && biSize >= 40) {
              val extra = ByteArray(extraBytes)
              data.readBytes(extra, 0, extraBytes)
              videoInitData = extractSafeVideoInitData(videoCodec.sampleMimeType, extra)
            }
          } else if (trackType == C.TRACK_TYPE_AUDIO && chunkLen >= 14) {
            audioCodec = parseWaveFormatEx(data, payloadEnd)
          }
        }

        FOURCC_strn -> {
          val chunkLen = payloadEnd - payloadStart
          if (chunkLen in 1..256) {
            val raw = ByteArray(chunkLen)
            data.readBytes(raw, 0, chunkLen)
            streamName = String(raw, Charsets.UTF_8).trimEnd('\u0000').trim().takeIf { it.isNotEmpty() }
          }
        }
      }

      data.position = minOf(listEnd, payloadStart + alignEven(subSize))
    }

    if (trackType != C.TRACK_TYPE_VIDEO && trackType != C.TRACK_TYPE_AUDIO) {
      return null
    }
    if (trackType == C.TRACK_TYPE_VIDEO && videoCodec == null) {
      videoCodec = describeVideoCompression(fccHandler)
    }

    val fps = if (scale > 0 && rate > 0) rate.toFloat() / scale.toFloat() else 0f
    return AviStreamInfo(
      streamIndex = streamIndex,
      trackType = trackType,
      durationUs = strhDurationUs,
      suggestedBufferSize = suggestedBufferSize.coerceAtLeast(0),
      sampleSize = sampleSize.coerceAtLeast(0),
      frameRate = fps,
      totalFramesOrChunks = length.coerceAtLeast(0),
      width = width,
      height = height,
      label = streamName,
      videoCodec = videoCodec,
      videoInitializationData = videoInitData,
      audioCodec = audioCodec,
    )
  }

  private fun parseWaveFormatEx(
    data: ParsableByteArray,
    chunkEnd: Int,
  ): AviAudioCodecDescriptor? {
    val startPos = data.position
    if (chunkEnd - startPos < 14) return null

    var formatTag = data.readLittleEndianUnsignedShort()
    val channels = data.readLittleEndianUnsignedShort()
    val sampleRate = data.readLittleEndianInt()
    val avgBytesPerSec = data.readLittleEndianInt()
    val blockAlign = data.readLittleEndianUnsignedShort()
    val bitsPerSample =
      if (chunkEnd - data.position >= 2) data.readLittleEndianUnsignedShort() else 0
    val cbSize =
      if (chunkEnd - data.position >= 2) data.readLittleEndianUnsignedShort() else 0

    // Handle WAVE_FORMAT_EXTENSIBLE (0xFFFE) SubFormat GUID when present
    if (formatTag == 0xFFFE && chunkEnd - data.position >= 22) {
      data.skipBytes(6) // validBitsPerSample(2) + channelMask(4)
      val subFormatTag = data.readLittleEndianInt()
      formatTag = subFormatTag and 0xFFFF
      if (chunkEnd - data.position >= 12) {
        data.skipBytes(12)
      }
    }

    val (mime, label) = mapAudioFormatTag(formatTag) ?: return null
    val pcmEncoding =
      if (mime == MimeTypes.AUDIO_RAW) {
        if (formatTag == 0x0003 && bitsPerSample == 32) C.ENCODING_PCM_FLOAT
        else Util.getPcmEncoding(bitsPerSample)
      } else {
        C.ENCODING_INVALID
      }

    val initData =
      if (mime == MimeTypes.AUDIO_AAC && cbSize in 1..256 && chunkEnd - data.position >= cbSize) {
        val extra = ByteArray(cbSize)
        data.readBytes(extra, 0, cbSize)
        listOf(extra)
      } else {
        emptyList()
      }

    return AviAudioCodecDescriptor(
      formatTag = formatTag,
      sampleMimeType = mime,
      displayLabel = label,
      channels = channels.coerceAtLeast(1),
      sampleRateHz = sampleRate.coerceAtLeast(8000),
      averageBytesPerSec = avgBytesPerSec.coerceAtLeast(0),
      blockAlign = blockAlign.coerceAtLeast(0),
      bitsPerSample = bitsPerSample.coerceAtLeast(0),
      pcmEncoding = pcmEncoding,
      initializationData = initData,
    )
  }

  private fun extractSafeVideoInitData(mimeType: String, extra: ByteArray): List<ByteArray> {
    if (extra.size < 4) return emptyList()
    return when (mimeType) {
      MimeTypes.VIDEO_MP4V -> {
        // Accept valid MPEG-4 Visual VideoObjectSequence start code (00 00 01 B0)
        if (
          extra[0] == 0.toByte() &&
            extra[1] == 0.toByte() &&
            extra[2] == 1.toByte() &&
            (extra[3].toInt() and 0xFF) == 0xB0
        ) {
          listOf(extra)
        } else {
          emptyList()
        }
      }
      MimeTypes.VIDEO_H264 -> {
        // Accept Annex-B SPS/PPS if explicitly stored after BITMAPINFOHEADER
        val hasStartCode =
          (extra[0] == 0.toByte() &&
            extra[1] == 0.toByte() &&
            (extra[2] == 1.toByte() || (extra[2] == 0.toByte() && extra[3] == 1.toByte())))
        if (hasStartCode) listOf(extra) else emptyList()
      }
      else -> emptyList()
    }
  }

  fun mapAudioFormatTag(formatTag: Int): Pair<String, String>? {
    return when (formatTag) {
      0x0001 -> MimeTypes.AUDIO_RAW to "PCM"
      0x0003 -> MimeTypes.AUDIO_RAW to "PCM Float"
      0x0006 -> MimeTypes.AUDIO_ALAW to "PCM A-law"
      0x0007 -> MimeTypes.AUDIO_MLAW to "PCM μ-law"
      0x0050 -> MimeTypes.AUDIO_MPEG_L2 to "MP2"
      0x0055 -> MimeTypes.AUDIO_MPEG to "MP3"
      0x00FF, 0x1600, 0x1601, 0x706D -> MimeTypes.AUDIO_AAC to "AAC"
      0x2000 -> MimeTypes.AUDIO_AC3 to "AC-3"
      0x2001 -> MimeTypes.AUDIO_DTS to "DTS"
      0x0160, 0x0161, 0x0162, 0x0163 -> "audio/x-ms-wma" to "Windows Media Audio (WMA)"
      else -> null
    }
  }

  fun describeVideoCompression(compressionFourCcInt: Int): AviVideoCodecDescriptor {
    if (compressionFourCcInt == 0) {
      return AviVideoCodecDescriptor(
        fourCc = "DIB",
        sampleMimeType = MimeTypes.VIDEO_RAW,
        displayLabel = "Uncompressed RGB (DIB)",
        category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
      )
    }
    return describeVideoFourCc(fourCcToString(compressionFourCcInt))
  }

  fun describeVideoFourCc(rawFourCc: String): AviVideoCodecDescriptor {
    val clean = rawFourCc.trim()
    val upper = clean.uppercase()
    return when (upper) {
      "H264", "AVC1", "X264", "DAVC", "VSSH" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_H264,
          displayLabel = "H.264 / AVC ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "HEVC", "H265", "HVC1", "HEV1" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_H265,
          displayLabel = "H.265 / HEVC ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "XVID" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MP4V,
          displayLabel = "Xvid / MPEG-4 Part 2 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "DIVX", "DX50", "DIV5", "DIV6" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MP4V,
          displayLabel = "DivX / MPEG-4 Part 2 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "FMP4", "MP4V", "3VID", "3IVX", "3IV2", "RMP4", "UMP4", "SEDG", "BLZ0", "WV1F", "DM4V" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MP4V,
          displayLabel = "MPEG-4 Visual ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "MJPG", "JPEG", "DMB1" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MJPEG,
          displayLabel = "Motion JPEG ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "H263", "S263", "U263", "M263" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_H263,
          displayLabel = "H.263 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "VP80" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_VP8,
          displayLabel = "VP8 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "VP90" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_VP9,
          displayLabel = "VP9 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "AV01", "AV1" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_AV1,
          displayLabel = "AV1 ($clean)",
          category = AviCodecSupportCategory.ANDROID_STANDARD,
        )

      "DIV3", "DIV4", "MP43", "MPG3" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MP43,
          displayLabel = "DivX 3 / MS-MPEG4 v3 ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      "MP42" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MP42,
          displayLabel = "MS-MPEG4 v2 ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      "MP41", "MPG4" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = "video/mp4v-ms",
          displayLabel = "MS-MPEG4 v1 ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      "WMV1", "WMV2", "WMV3", "WVC1" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = "video/x-ms-wmv",
          displayLabel = "Windows Media Video ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      "MPEG", "MPG1", "MPG2" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_MPEG2,
          displayLabel = "MPEG-1/2 Video ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      "YUY2", "YV12", "I420", "UYVY", "IYUV" ->
        AviVideoCodecDescriptor(
          fourCc = clean,
          sampleMimeType = MimeTypes.VIDEO_RAW,
          displayLabel = "Uncompressed YUV ($clean)",
          category = AviCodecSupportCategory.PROPRIETARY_UNSUPPORTED_WITHOUT_EXTERNAL_SW,
        )

      else ->
        AviVideoCodecDescriptor(
          fourCc = clean.ifBlank { "UNKNOWN" },
          sampleMimeType = "video/x-avi-codec",
          displayLabel =
            if (clean.isNotBlank()) "Legacy AVI Codec ($clean)" else "Unknown AVI Video Codec",
          category = AviCodecSupportCategory.UNKNOWN,
        )
    }
  }

  fun fourCcToString(fourCc: Int): String {
    val bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(fourCc).array()
    return buildString(4) {
      for (b in bytes) {
        val ch = b.toInt() and 0xFF
        append(if (ch in 0x20..0x7E) ch.toChar() else '?')
      }
    }.trim()
  }

  private fun alignEven(size: Int): Int = if ((size and 1) != 0) size + 1 else size

  private fun readUpTo(stream: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArray(maxBytes)
    var total = 0
    while (total < maxBytes) {
      val read = stream.read(out, total, maxBytes - total)
      if (read <= 0) break
      total += read
    }
    return if (total == out.size) out else out.copyOf(total)
  }
}
