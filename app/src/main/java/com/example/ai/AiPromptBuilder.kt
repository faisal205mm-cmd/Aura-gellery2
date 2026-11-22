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
    - When the user asks about the currently playing video (summary, scenes, visual details, on-screen text, title, subtitles, topic, translation), analyze all attached video keyframes along with the supplied metadata and active captions.
    - If keyframes are attached from different timestamps, synthesize them into a clear, helpful video summary or answer.
    - If no frame image could be captured for a visual-only question, clearly explain what is available from the video title, metadata, and subtitles without inventing unseen visuals.
    - Also answer any general question the user asks (definitions, explanations, coding, study help, trivia, translations) accurately and helpfully.
    - Match the user's language naturally (English, Bengali, or Banglish) and keep answers concise, structured, and easy to read inside a compact chat bar.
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
    val frames = ctx.allFrames()
    val frameLine =
      if (frames.isNotEmpty()) {
        val timestamps = frames.joinToString(", ") { Formatters.formatDuration(it.timestampMs) }
        "\nAttached Video Keyframes (${frames.size}): $timestamps (current playback @ $posLabel)"
      } else {
        ""
      }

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
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
      }
    }
      .getOrNull()
  }

  fun encodeFramesJpegBase64(frames: List<SampledVideoFrame>): List<String> =
    frames.mapNotNull { encodeBitmapJpegBase64(it.bitmap) }
}
