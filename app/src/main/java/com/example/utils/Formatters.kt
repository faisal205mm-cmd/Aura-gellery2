package com.example.utils

import java.text.DecimalFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

object Formatters {

  fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(durationMs)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
      String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
      String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
  }

  fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "Stream"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
      value /= 1024.0
      unitIndex++
    }
    val df = DecimalFormat("#.#")
    return "${df.format(value)} ${units[unitIndex]}"
  }

  fun formatResolutionBadge(width: Int, height: Int): String? {
    val maxDim = maxOf(width, height)
    val minDim = minOf(width, height)
    return when {
      maxDim <= 0 || minDim <= 0 -> null
      maxDim >= 3840 || minDim >= 2160 -> "4K"
      maxDim >= 2560 || minDim >= 1440 -> "QHD"
      maxDim >= 1920 || minDim >= 1080 -> "1080p"
      maxDim >= 1280 || minDim >= 720 -> "720p"
      else -> "${minDim}p"
    }
  }

  fun formatResolutionDetail(width: Int, height: Int): String {
    return if (width > 0 && height > 0) "${width} × ${height}" else "Adaptive"
  }

  fun formatRelativeTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val diff = (nowMs - timestampMs).coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
    val hours = TimeUnit.MILLISECONDS.toHours(diff)
    val days = TimeUnit.MILLISECONDS.toDays(diff)
    return when {
      minutes < 1 -> "Just now"
      minutes < 60 -> "${minutes}m ago"
      hours < 24 -> "${hours}h ago"
      days == 1L -> "Yesterday"
      days < 7 -> "${days}d ago"
      else -> "${days / 7}w ago"
    }
  }
}
