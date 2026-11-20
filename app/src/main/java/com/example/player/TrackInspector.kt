package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.example.domain.model.AudioTrackOption
import com.example.domain.model.ExternalSubtitleAttachment
import com.example.domain.model.SubtitleTrackOption
import com.example.domain.model.SubtitleTrackOrigin
import com.example.domain.model.VideoQualityOption
import java.util.Locale

@OptIn(UnstableApi::class)
object TrackInspector {

  fun extractAudioTracks(tracks: Tracks): List<AudioTrackOption> {
    val result = mutableListOf<AudioTrackOption>()
    var counter = 1
    tracks.groups.forEachIndexed { groupIndex, group ->
      if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
      for (trackIndex in 0 until group.length) {
        val format = group.getTrackFormat(trackIndex)
        val languageCode = normalizeLanguage(format.language)
        val languageDisplay = formatLanguageDisplay(languageCode)
        val channelCount = format.channelCount.takeIf { it > 0 } ?: 0
        val channelLabel = formatChannels(channelCount)
        val codecLabel = formatAudioCodec(format.sampleMimeType)
        val title =
          format.label?.takeIf { it.isNotBlank() }
            ?: if (languageDisplay != "Unknown") "$languageDisplay ($codecLabel)"
            else "Audio Track $counter"

        result.add(
          AudioTrackOption(
            id = "audio_${groupIndex}_$trackIndex",
            groupIndex = groupIndex,
            trackIndex = trackIndex,
            title = title,
            languageCode = languageCode,
            languageDisplay = languageDisplay,
            mimeType = format.sampleMimeType,
            codecLabel = codecLabel,
            channelCount = channelCount,
            channelLabel = channelLabel,
            bitrateBps = format.bitrate.takeIf { it > 0 } ?: 0,
            isSupported = group.isTrackSupported(trackIndex),
            isSelected = group.isTrackSelected(trackIndex),
          )
        )
        counter++
      }
    }
    return result
  }

  fun extractSubtitleTracks(
    tracks: Tracks,
    externalAttachments: List<ExternalSubtitleAttachment>,
  ): List<SubtitleTrackOption> {
    val result = mutableListOf<SubtitleTrackOption>()
    var embeddedCounter = 1
    val matchedExternalUris = mutableSetOf<String>()

    tracks.groups.forEachIndexed { groupIndex, group ->
      if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
      for (trackIndex in 0 until group.length) {
        val format = group.getTrackFormat(trackIndex)
        val matchedExternal =
          externalAttachments.firstOrNull { attachment ->
            (format.id != null && format.id == attachment.subtitleUri) ||
              (format.label != null && format.label == attachment.displayName)
          }
        if (matchedExternal != null) {
          matchedExternalUris.add(matchedExternal.subtitleUri)
        }

        val origin =
          when {
            matchedExternal == null -> SubtitleTrackOrigin.EMBEDDED
            matchedExternal.isAutoDiscovered -> SubtitleTrackOrigin.EXTERNAL_AUTO
            else -> SubtitleTrackOrigin.EXTERNAL_SAF
          }
        val languageCode = normalizeLanguage(format.language ?: matchedExternal?.language)
        val languageDisplay = formatLanguageDisplay(languageCode)
        val mime = format.sampleMimeType ?: matchedExternal?.mimeType
        val formatLabel = formatSubtitleMime(mime)
        val title =
          matchedExternal?.displayName
            ?: format.label?.takeIf { it.isNotBlank() }
            ?: if (languageDisplay != "Unknown") "$languageDisplay Subtitle"
            else "Subtitle Track $embeddedCounter"

        val supportsNegativeDelay =
          matchedExternal != null &&
            (mime == MimeTypes.APPLICATION_SUBRIP || mime == MimeTypes.TEXT_VTT)

        result.add(
          SubtitleTrackOption(
            id = matchedExternal?.subtitleUri ?: "text_${groupIndex}_$trackIndex",
            groupIndex = groupIndex,
            trackIndex = trackIndex,
            externalUri = matchedExternal?.subtitleUri,
            title = title,
            languageCode = languageCode,
            languageDisplay = languageDisplay,
            mimeType = mime,
            formatLabel = formatLabel,
            origin = origin,
            isSupported = group.isTrackSupported(trackIndex),
            isSelected = group.isTrackSelected(trackIndex),
            supportsNegativeDelay = supportsNegativeDelay,
          )
        )
        if (matchedExternal == null) {
          embeddedCounter++
        }
      }
    }

    // Also include external attachments registered on the video that aren't yet reflected in Tracks
    externalAttachments.forEach { attachment ->
      if (attachment.subtitleUri !in matchedExternalUris) {
        val resolution = SubtitleFormatResolver.resolve(attachment.displayName, attachment.mimeType)
        val isSupported = resolution is SubtitleFormatResolution.Supported
        result.add(
          SubtitleTrackOption(
            id = attachment.subtitleUri,
            groupIndex = null,
            trackIndex = null,
            externalUri = attachment.subtitleUri,
            title = attachment.displayName,
            languageCode = normalizeLanguage(attachment.language),
            languageDisplay = formatLanguageDisplay(attachment.language),
            mimeType = attachment.mimeType,
            formatLabel =
              when (resolution) {
                is SubtitleFormatResolution.Supported -> resolution.formatLabel
                is SubtitleFormatResolution.Unsupported -> resolution.formatLabel
              },
            origin =
              if (attachment.isAutoDiscovered) SubtitleTrackOrigin.EXTERNAL_AUTO
              else SubtitleTrackOrigin.EXTERNAL_SAF,
            isSupported = isSupported,
            isSelected = false,
            supportsNegativeDelay =
              attachment.mimeType == MimeTypes.APPLICATION_SUBRIP ||
                attachment.mimeType == MimeTypes.TEXT_VTT,
          )
        )
      }
    }

    return result
  }

  fun extractVideoQualities(tracks: Tracks): List<VideoQualityOption> {
    val result = mutableListOf<VideoQualityOption>()
    tracks.groups.forEachIndexed { groupIndex, group ->
      if (group.type != C.TRACK_TYPE_VIDEO) return@forEachIndexed
      for (trackIndex in 0 until group.length) {
        val format = group.getTrackFormat(trackIndex)
        val w = format.width.takeIf { it > 0 } ?: 0
        val h = format.height.takeIf { it > 0 } ?: 0
        val bitrate = format.bitrate.takeIf { it > 0 } ?: 0
        val fps = format.frameRate.takeIf { it > 0f } ?: 0f
        val codec =
          PlaybackErrorClassifier.formatCodecLabel(format.sampleMimeType, format.codecs)
        val resName =
          when {
            h >= 2160 -> "2160p 4K"
            h >= 1440 -> "1440p QHD"
            h >= 1080 -> "1080p HD"
            h >= 720 -> "720p HD"
            h > 0 -> "${h}p"
            bitrate > 0 -> formatBitrate(bitrate)
            else -> "Stream Track ${trackIndex + 1}"
          }
        val detailParts =
          buildList {
            if (w > 0 && h > 0) add("${w}×${h}")
            if (bitrate > 0) add(formatBitrate(bitrate))
            if (fps >= 45f) add("${fps.toInt()}fps")
            if (!format.sampleMimeType.isNullOrBlank()) add(codec)
          }
        result.add(
          VideoQualityOption(
            id = "video_${groupIndex}_$trackIndex",
            groupIndex = groupIndex,
            trackIndex = trackIndex,
            width = w,
            height = h,
            bitrateBps = bitrate,
            frameRate = fps,
            codecLabel = codec,
            qualityLabel =
              if (detailParts.isEmpty()) resName
              else "$resName (${detailParts.joinToString(" • ")})",
            isSupported = group.isTrackSupported(trackIndex),
            isSelected = group.isTrackSelected(trackIndex),
          )
        )
      }
    }
    return result.sortedWith(
      compareByDescending<VideoQualityOption> { it.height }
        .thenByDescending { it.bitrateBps }
    )
  }

  fun formatBitrate(bitrateBps: Int): String =
    when {
      bitrateBps >= 1_000_000 ->
        String.format(Locale.US, "%.1f Mbps", bitrateBps / 1_000_000.0)
      bitrateBps > 0 -> "${bitrateBps / 1000} kbps"
      else -> ""
    }

  fun findPreferredAudioLabel(languageCode: String?): String {
    if (languageCode.isNullOrBlank()) return "Device Default"
    return formatLanguageDisplay(languageCode)
  }

  fun formatAudioCodec(mimeType: String?): String =
    when (mimeType?.lowercase()) {
      MimeTypes.AUDIO_AAC -> "AAC"
      MimeTypes.AUDIO_AC3 -> "AC-3"
      MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
      MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3 JOC"
      MimeTypes.AUDIO_AC4 -> "AC-4"
      MimeTypes.AUDIO_DTS -> "DTS"
      MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
      MimeTypes.AUDIO_TRUEHD -> "TrueHD"
      MimeTypes.AUDIO_OPUS -> "Opus"
      MimeTypes.AUDIO_VORBIS -> "Vorbis"
      MimeTypes.AUDIO_FLAC -> "FLAC"
      MimeTypes.AUDIO_MPEG -> "MP3"
      MimeTypes.AUDIO_RAW -> "PCM"
      MimeTypes.AUDIO_ALAC -> "ALAC"
      MimeTypes.AUDIO_AMR_NB,
      MimeTypes.AUDIO_AMR_WB -> "AMR"
      null -> "Audio"
      else -> mimeType.substringAfter('/').uppercase()
    }

  fun formatSubtitleMime(mimeType: String?): String =
    when (mimeType?.lowercase()) {
      MimeTypes.APPLICATION_SUBRIP -> "SRT"
      MimeTypes.TEXT_VTT -> "WebVTT"
      MimeTypes.TEXT_SSA -> "ASS/SSA"
      MimeTypes.APPLICATION_TTML -> "TTML"
      MimeTypes.APPLICATION_CEA608 -> "CEA-608"
      MimeTypes.APPLICATION_CEA708 -> "CEA-708"
      MimeTypes.APPLICATION_TX3G -> "TX3G"
      MimeTypes.APPLICATION_PGS -> "PGS"
      MimeTypes.APPLICATION_VOBSUB -> "VobSub"
      MimeTypes.APPLICATION_DVBSUBS -> "DVB"
      null -> "Text"
      else -> mimeType.substringAfter('/').uppercase()
    }

  fun formatChannels(channelCount: Int): String =
    when (channelCount) {
      1 -> "Mono"
      2 -> "Stereo"
      6 -> "5.1 Surround"
      8 -> "7.1 Surround"
      in 3..16 -> "${channelCount}ch"
      else -> ""
    }

  fun formatLanguageDisplay(languageCode: String?): String {
    val clean = normalizeLanguage(languageCode) ?: return "Unknown"
    val locale = Locale.forLanguageTag(clean)
    val display = locale.getDisplayLanguage(Locale.ENGLISH)
    return display.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
      ?.replaceFirstChar { it.titlecase(Locale.ENGLISH) }
      ?: clean.uppercase()
  }

  private fun normalizeLanguage(languageCode: String?): String? {
    val trimmed = languageCode?.trim()?.lowercase()
    return if (trimmed.isNullOrBlank() || trimmed == C.LANGUAGE_UNDETERMINED || trimmed == "und") {
      null
    } else {
      trimmed
    }
  }
}
