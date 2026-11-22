package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import com.example.player.PlaybackErrorClassifier
import com.example.utils.Formatters
import java.io.ByteArrayOutputStream

data class AiChatTurn(
  val role: String,
  val text: String,
)

object AiPromptBuilder {

  val SYSTEM_INSTRUCTION: String =
    """
    You are an integrated video AI assistant inside Aura Gellery, located directly below the video player.
    - When the user asks about the currently playing video (scene, visual details, title, subtitles, topic, translation, summary), use the attached video frame image (if provided) together with the supplied video metadata and active captions.
    - If no frame image could be captured for a visual-only question, clearly explain what is available from the video title, metadata, and subtitles without inventing unseen visuals.
    - Also answer any general question the user asks (definitions, explanations, coding, study help, trivia, translations) accurately and helpfully.
    - Match the user's language naturally (English, Bengali, or Banglish) and keep answers scannable for a compact mini chat bar.
    """.trimIndent()

  fun buildContextPromptText(
    question: String,
    ctx: GeminiVideoContext?,
  ): String {
    if (ctx == null) return question
    val posLabel = Formatters.formatDuration(ctx.positionMs)
    val durLabel =
      if (ctx.durationMs > 0L) Formatters.formatDuration(ctx.durationMs) else "Unknown"
    val resLabel =
      if (ctx.videoWidth > 0 && ctx.videoHeight > 0) "${ctx.videoWidth}x${ctx.videoHeight}"
      else "Unknown"
    val codecLabel =
      ctx.codecMime?.let { PlaybackErrorClassifier.formatCodecLabel(it, ctx.codecFourCc) }
        ?: ctx.video.mimeType
    val captionLine =
      ctx.activeSubtitles?.takeIf { it.isNotBlank() }?.let { "\nActive Captions: $it" }.orEmpty()
    val frameLine =
      if (ctx.capturedFrame != null) "\nAttached: Current video frame at $posLabel." else ""

    return """
      [Current Video Context]
      Title: ${ctx.video.title}
      Folder: ${ctx.video.folderName}
      Timestamp: $posLabel / $durLabel
      Resolution: $resLabel • Format: $codecLabel$captionLine$frameLine

      User Question: $question
    """.trimIndent()
  }

  fun encodeBitmapJpegBase64(bitmap: Bitmap?): String? {
    if (bitmap == null || bitmap.isRecycled) return null
    return runCatching {
      ByteArrayOutputStream().use { baos ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
      }
    }
      .getOrNull()
  }
}
