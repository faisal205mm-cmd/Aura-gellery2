package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import com.example.player.PlaybackErrorClassifier
import com.example.utils.Formatters
import java.io.ByteArrayOutputStream
import java.util.Locale

data class AiChatTurn(
  val role: String,
  val text: String,
)

object AiPromptBuilder {

  val SYSTEM_INSTRUCTION: String =
    """
    You are a powerful multimodal video analyst & AI assistant inside Aura Gallery, positioned directly below the video player.
    - When analyzing the currently playing video, carefully inspect EVERY visual input provided (the timestamped Storyboard Grid showing scenes across the whole timeline [#1 0:04, #2 ...], plus individual keyframes), together with the video title, resolution, audio/subtitle tracks, active captions, and full/sampled subtitle transcript.
    - When the user asks to summarize the video, explain it in detail, or describe what happens ("summary", "summarize", "details", "explain", "সারমর্ম", "সামারি", "বিস্তারিত", "somporke"):
      1. Give a clear Overview (core topic/story of the entire video).
      2. Walk through the Chronological Timeline & Scene Breakdown from start to finish referencing timestamps (#1..#N / mm:ss).
      3. Detail visual elements, people/characters, actions, mood/setting, and any visible on-screen text/watermarks/labels.
      4. Summarize spoken dialogue or captions/transcript points and relevant media/technical details (duration, resolution, audio/subtitle tracks).
      5. Finish with concise Key Takeaways.
    - If no frame image or transcript is available for a visual/audio-only question, be transparent about what is known from metadata/file info without inventing unseen scenes or dialogue.
    - For general non-video questions (coding, concepts, writing, translation, Q&A), answer accurately, deeply, and clearly.
    - Naturally match the user's language (English, Bengali script, or Banglish) with clean headings and bullet points suitable for a mobile chat panel.
    """.trimIndent()

  private val SUMMARY_DETAIL_KEYWORDS =
    listOf(
      "summarize",
      "summarise",
      "summary",
      "overview",
      "recap",
      "detail",
      "details",
      "detailed",
      "explain",
      "breakdown",
      "describe",
      "everything",
      "full video",
      "entire video",
      "whole video",
      "about this video",
      "what is this video",
      "সারমর্ম",
      "সামারি",
      "বিস্তারিত",
      "সম্পূর্ণ",
      "পুরো ভিডিও",
      "ভিডিও সম্পর্কে",
      "somporke",
      "bistarito",
      "puro video",
    )

  fun isSummaryOrDetailQuery(question: String): Boolean {
    val lower = question.trim().lowercase(Locale.ROOT)
    return SUMMARY_DETAIL_KEYWORDS.any { lower.contains(it) }
  }

  fun buildContextPromptText(
    question: String,
    ctx: GeminiVideoContext?,
  ): String {
    if (ctx == null) return question
    val posLabel = Formatters.formatDuration(ctx.positionMs)
    val durLabel =
      if (ctx.durationMs > 0L) Formatters.formatDuration(ctx.durationMs) else "Unknown"
    val qualityBadge = Formatters.formatResolutionBadge(ctx.videoWidth, ctx.videoHeight)
    val resLabel =
      when {
        ctx.videoWidth > 0 && ctx.videoHeight > 0 && qualityBadge != null ->
          "${ctx.videoWidth}x${ctx.videoHeight} ($qualityBadge)"
        ctx.videoWidth > 0 && ctx.videoHeight > 0 ->
          "${ctx.videoWidth}x${ctx.videoHeight}"
        else -> "Unknown"
      }
    val codecLabel =
      ctx.codecMime?.let { PlaybackErrorClassifier.formatCodecLabel(it, ctx.codecFourCc) }
        ?: ctx.video.mimeType
    val sizeLabel = Formatters.formatFileSize(ctx.video.sizeBytes)
    val bitratePart =
      if (ctx.activeBitrateKbps > 0) " • Bitrate: ${ctx.activeBitrateKbps} kbps" else ""
    val fpsPart =
      ctx.frameRateFps?.takeIf { it > 0f }?.let { String.format(Locale.US, " • %.1f fps", it) }.orEmpty()

    val audioLine =
      ctx.audioTracksSummary?.takeIf { it.isNotBlank() }?.let { "\nAudio Tracks: $it" }.orEmpty()
    val subTracksLine =
      ctx.subtitleTracksSummary?.takeIf { it.isNotBlank() }?.let { "\nSubtitle Tracks: $it" }.orEmpty()
    val captionLine =
      ctx.activeSubtitles?.takeIf { it.isNotBlank() }?.let { "\nActive Captions: $it" }.orEmpty()

    val frames = ctx.allFrames()
    val storyboardLine =
      if (ctx.storyboardSheet != null && frames.isNotEmpty()) {
        val labeled =
          frames.mapIndexed { idx, frame ->
            "#${idx + 1}=${Formatters.formatDuration(frame.timestampMs)}"
          }.joinToString(", ")
        "\nAttached Full-Timeline Storyboard Grid (${frames.size} chronological scenes): $labeled"
      } else {
        ""
      }
    val frameLine =
      if (frames.isNotEmpty()) {
        val timestamps = frames.joinToString(", ") { Formatters.formatDuration(it.timestampMs) }
        "\nAttached Video Keyframes (${frames.size}): $timestamps (current playback @ $posLabel)"
      } else {
        ""
      }
    val transcriptBlock =
      ctx.transcriptSummary?.takeIf { it.isNotBlank() }?.let {
        "\n\n[Video Transcript / Subtitles]\n$it"
      }.orEmpty()
    val detailDirective =
      if (isSummaryOrDetailQuery(question)) {
        "\nAnalysis Depth: Provide a thorough, well-structured full summary & detailed breakdown (overview, chronological timeline with timestamps, visual details/on-screen text, audio/transcript context, and key takeaways)."
      } else {
        ""
      }

    return """
      [Current Video Context]
      Title: ${ctx.video.title}
      Folder: ${ctx.video.folderName} • Source: ${ctx.video.sourceType.name}
      Timestamp: $posLabel / $durLabel
      Resolution: $resLabel • Format: $codecLabel • Size: $sizeLabel$bitratePart$fpsPart$audioLine$subTracksLine$captionLine$storyboardLine$frameLine$transcriptBlock$detailDirective

      User Question: $question
    """.trimIndent()
  }

  fun encodeBitmapJpegBase64(bitmap: Bitmap?, quality: Int = 78): String? {
    if (bitmap == null || bitmap.isRecycled) return null
    return runCatching {
      ByteArrayOutputStream().use { baos ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 92), baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
      }
    }
      .getOrNull()
  }

  fun encodeFramesJpegBase64(frames: List<SampledVideoFrame>): List<String> =
    frames.mapNotNull { encodeBitmapJpegBase64(it.bitmap) }

  fun encodeBitmapsJpegBase64(bitmaps: List<Bitmap>, quality: Int = 78): List<String> =
    bitmaps.mapNotNull { encodeBitmapJpegBase64(it, quality) }
}
