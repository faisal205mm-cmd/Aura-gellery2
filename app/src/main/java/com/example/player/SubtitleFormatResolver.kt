package com.example.player

import androidx.media3.common.MimeTypes
import java.util.Locale

sealed interface SubtitleFormatResolution {
  data class Supported(
    val mimeType: String,
    val formatLabel: String,
    val supportsCueParsing: Boolean,
  ) : SubtitleFormatResolution

  data class Unsupported(
    val formatLabel: String,
    val reason: String,
  ) : SubtitleFormatResolution
}

object SubtitleFormatResolver {

  private val languageHintRegex =
    Regex("[._-]([a-zA-Z]{2,3})$")

  fun resolve(
    displayName: String?,
    reportedMimeType: String? = null,
  ): SubtitleFormatResolution {
    val ext = displayName?.substringAfterLast('.', missingDelimiterValue = "")
      ?.trim()
      ?.lowercase()
      .orEmpty()

    if (ext.isNotEmpty()) {
      resolveByExtension(ext)?.let { return it }
    }

    val normalizedMime = reportedMimeType?.trim()?.lowercase().orEmpty()
    if (normalizedMime.isNotEmpty() && normalizedMime != "application/octet-stream") {
      resolveByMime(normalizedMime)?.let { return it }
    }

    val unknownLabel =
      when {
        ext.isNotEmpty() -> ".${ext.uppercase()}"
        normalizedMime.isNotEmpty() -> normalizedMime
        else -> "Unknown"
      }
    return SubtitleFormatResolution.Unsupported(
      formatLabel = unknownLabel,
      reason = "Unsupported subtitle format ($unknownLabel). Supported formats: SRT, WebVTT (.vtt), ASS/SSA, and TTML.",
    )
  }

  private fun resolveByExtension(ext: String): SubtitleFormatResolution? =
    when (ext) {
      "srt" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.APPLICATION_SUBRIP,
          formatLabel = "SRT",
          supportsCueParsing = true,
        )
      "vtt", "webvtt" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.TEXT_VTT,
          formatLabel = "WebVTT",
          supportsCueParsing = true,
        )
      "ass", "ssa" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.TEXT_SSA,
          formatLabel = ext.uppercase(),
          supportsCueParsing = false,
        )
      "ttml", "dfxp" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.APPLICATION_TTML,
          formatLabel = "TTML",
          supportsCueParsing = false,
        )
      "idx", "sub" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = ext.uppercase(),
          reason = "Image/legacy subtitle format (.$ext) is not supported. Use SRT, WebVTT, ASS/SSA, or TTML.",
        )
      "sup" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = "PGS",
          reason = "Blu-ray bitmap PGS (.sup) subtitles are not supported as text tracks.",
        )
      "sbv" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = "SBV",
          reason = "YouTube SBV (.sbv) subtitles are not supported by Media3. Convert to SRT or WebVTT.",
        )
      "smi", "sami" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = "SAMI",
          reason = "SAMI (.$ext) subtitles are not supported. Use SRT, WebVTT, ASS/SSA, or TTML.",
        )
      "txt", "pdf", "doc", "docx" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = ext.uppercase(),
          reason = "'.$ext' is not a supported subtitle format. Choose SRT, WebVTT, ASS/SSA, or TTML.",
        )
      else -> null
    }

  private fun resolveByMime(mime: String): SubtitleFormatResolution? =
    when (mime) {
      MimeTypes.APPLICATION_SUBRIP,
      "text/srt",
      "text/x-srt",
      "application/srt" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.APPLICATION_SUBRIP,
          formatLabel = "SRT",
          supportsCueParsing = true,
        )
      MimeTypes.TEXT_VTT ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.TEXT_VTT,
          formatLabel = "WebVTT",
          supportsCueParsing = true,
        )
      MimeTypes.TEXT_SSA,
      "text/x-ass",
      "application/x-ass" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.TEXT_SSA,
          formatLabel = "ASS/SSA",
          supportsCueParsing = false,
        )
      MimeTypes.APPLICATION_TTML,
      "text/ttml" ->
        SubtitleFormatResolution.Supported(
          mimeType = MimeTypes.APPLICATION_TTML,
          formatLabel = "TTML",
          supportsCueParsing = false,
        )
      "text/x-microdvd",
      "application/x-subviewer" ->
        SubtitleFormatResolution.Unsupported(
          formatLabel = mime,
          reason = "Subtitle format ($mime) is not supported.",
        )
      else -> null
    }

  fun inferLanguageCode(displayName: String?): String? {
    if (displayName.isNullOrBlank()) return null
    val baseName = displayName.substringBeforeLast('.')
    val match = languageHintRegex.find(baseName) ?: return null
    val candidate = match.groupValues[1].lowercase()
    return when (candidate) {
      "en", "eng" -> "en"
      "es", "spa" -> "es"
      "fr", "fra", "fre" -> "fr"
      "de", "deu", "ger" -> "de"
      "ja", "jpn" -> "ja"
      "ko", "kor" -> "ko"
      "zh", "zho", "chi" -> "zh"
      "hi", "hin" -> "hi"
      "ar", "ara" -> "ar"
      "bn", "ben" -> "bn"
      "pt", "por" -> "pt"
      "it", "ita" -> "it"
      "ru", "rus" -> "ru"
      else -> {
        val locale = Locale.forLanguageTag(candidate)
        if (locale.displayLanguage.isNotBlank() && !locale.displayLanguage.equals(candidate, true)) {
          candidate
        } else {
          null
        }
      }
    }
  }
}
