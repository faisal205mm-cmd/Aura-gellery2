package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi

data class TimedTextCue(
  val startMs: Long,
  val endMs: Long,
  val text: String,
)

/**
 * Parses standard SRT and WebVTT text files into timed cue windows and resolves shifted
 * cues in real time for negative and positive subtitle delay synchronization.
 */
object SrtVttSynchronizer {

  private val srtTimestampRegex =
    Regex("(\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{3})\\s*-->\\s*(\\d{1,2}:\\d{2}:\\d{2}[,.]\\d{3})")
  private val vttTimestampRegex =
    Regex("(?:(\\d{1,2}:)?\\d{2}:\\d{2}[.]\\d{3})\\s*-->\\s*(?:(\\d{1,2}:)?\\d{2}:\\d{2}[.]\\d{3})")
  private val simpleTagRegex = Regex("</?(?:i|b|u|c|font|v|lang)[^>]*>", RegexOption.IGNORE_CASE)

  fun parseSrt(content: String): List<TimedTextCue> {
    val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val blocks = normalized.split(Regex("\n\\s*\n"))
    val cues = ArrayList<TimedTextCue>(blocks.size)

    for (block in blocks) {
      val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
      if (lines.isEmpty()) continue
      val timingLineIdx = lines.indexOfFirst { srtTimestampRegex.containsMatchIn(it) }
      if (timingLineIdx < 0) continue
      val match = srtTimestampRegex.find(lines[timingLineIdx]) ?: continue
      val startMs = parseTimestampMs(match.groupValues[1]) ?: continue
      val endMs = parseTimestampMs(match.groupValues[2]) ?: continue
      if (endMs <= startMs) continue
      val text =
        lines
          .drop(timingLineIdx + 1)
          .joinToString("\n")
          .let { simpleTagRegex.replace(it, "").trim() }
      if (text.isNotEmpty()) {
        cues.add(TimedTextCue(startMs = startMs, endMs = endMs, text = text))
      }
    }
    return cues.sortedBy { it.startMs }
  }

  fun parseVtt(content: String): List<TimedTextCue> {
    val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val blocks = normalized.split(Regex("\n\\s*\n"))
    val cues = ArrayList<TimedTextCue>(blocks.size)

    for (block in blocks) {
      val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
      if (lines.isEmpty()) continue
      if (lines.first().startsWith("WEBVTT") || lines.first().startsWith("NOTE")) continue
      val timingLineIdx = lines.indexOfFirst { "-->" in it && vttTimestampRegex.containsMatchIn(it) }
      if (timingLineIdx < 0) continue
      val line = lines[timingLineIdx]
      val parts = line.split("-->")
      if (parts.size < 2) continue
      val startToken = parts[0].trim().split(" ").lastOrNull() ?: continue
      val endToken = parts[1].trim().split(" ").firstOrNull() ?: continue
      val startMs = parseTimestampMs(startToken) ?: continue
      val endMs = parseTimestampMs(endToken) ?: continue
      if (endMs <= startMs) continue
      val text =
        lines
          .drop(timingLineIdx + 1)
          .joinToString("\n")
          .let { simpleTagRegex.replace(it, "").trim() }
      if (text.isNotEmpty()) {
        cues.add(TimedTextCue(startMs = startMs, endMs = endMs, text = text))
      }
    }
    return cues.sortedBy { it.startMs }
  }

  fun parse(content: String, isVtt: Boolean): List<TimedTextCue> =
    if (isVtt) parseVtt(content) else parseSrt(content)

  /**
   * Resolves cues active at [videoPositionMs] after shifting by [delayMs].
   * Positive [delayMs] shows subtitles later; negative [delayMs] shows subtitles earlier.
   */
  @OptIn(UnstableApi::class)
  fun lookupCues(
    cues: List<TimedTextCue>,
    videoPositionMs: Long,
    delayMs: Long,
  ): List<Cue> {
    if (cues.isEmpty()) return emptyList()
    val effectiveTimeMs = videoPositionMs - delayMs
    if (effectiveTimeMs < 0L) return emptyList()

    return cues
      .filter { effectiveTimeMs in it.startMs..it.endMs }
      .map { Cue.Builder().setText(it.text).build() }
  }

  private fun parseTimestampMs(token: String): Long? {
    val clean = token.trim().replace(',', '.')
    val colonParts = clean.split(':')
    return try {
      when (colonParts.size) {
        3 -> {
          val hours = colonParts[0].toLong()
          val minutes = colonParts[1].toLong()
          val secParts = colonParts[2].split('.')
          val seconds = secParts[0].toLong()
          val millis = secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0L
          ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis
        }
        2 -> {
          val minutes = colonParts[0].toLong()
          val secParts = colonParts[1].split('.')
          val seconds = secParts[0].toLong()
          val millis = secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLong() ?: 0L
          ((minutes * 60L) + seconds) * 1000L + millis
        }
        else -> null
      }
    } catch (_: NumberFormatException) {
      null
    }
  }
}

/**
 * Playback-position-keyed delay buffer for embedded subtitle streams (or non-SRT/VTT formats)
 * when positive delay [delayMs] > 0 is active.
 */
class DelayedCueQueue {
  private data class ScheduledCueGroup(
    val releaseAtPositionMs: Long,
    val cues: List<Cue>,
  )

  private val queue = ArrayDeque<ScheduledCueGroup>()
  private var lastDeliveredCues: List<Cue> = emptyList()

  fun enqueue(cues: List<Cue>, currentPositionMs: Long, delayMs: Long) {
    val triggerAt = (currentPositionMs + delayMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    if (queue.isNotEmpty() && queue.last().releaseAtPositionMs > triggerAt) {
      // User sought backward; drop stale future items
      clear()
    }
    queue.addLast(ScheduledCueGroup(releaseAtPositionMs = triggerAt, cues = cues))
  }

  fun poll(currentPositionMs: Long): List<Cue> {
    while (queue.isNotEmpty() && queue.first().releaseAtPositionMs <= currentPositionMs) {
      lastDeliveredCues = queue.removeFirst().cues
    }
    return lastDeliveredCues
  }

  fun clear() {
    queue.clear()
    lastDeliveredCues = emptyList()
  }
}
