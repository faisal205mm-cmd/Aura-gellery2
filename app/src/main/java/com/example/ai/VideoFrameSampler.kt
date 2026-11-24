package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.utils.Formatters
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SampledVideoFrame(
  val timestampMs: Long,
  val bitmap: Bitmap,
)

data class VideoVisualSample(
  val frames: List<SampledVideoFrame> = emptyList(),
  val storyboardBitmap: Bitmap? = null,
  val currentFrameBitmap: Bitmap? = null,
  val extractedBitrateKbps: Int = 0,
  val frameRateFps: Float? = null,
)

@Singleton
class VideoFrameSampler
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
) {
  companion object {
    private const val TAG = "VideoFrameSampler"
    private const val MAX_FRAME_EDGE_PX = 512
    private const val FRAME_TIMEOUT_MS = 5_500L
  }

  suspend fun captureFrame(video: VideoItem?, positionMs: Long): Bitmap? =
    captureKeyFrames(
      video = video,
      positionMs = positionMs,
      durationMs = video?.durationMs ?: 0L,
      maxFrames = 1,
    )
      .firstOrNull()
      ?.bitmap

  suspend fun captureKeyFrames(
    video: VideoItem?,
    positionMs: Long,
    durationMs: Long,
    maxFrames: Int = 4,
  ): List<SampledVideoFrame> =
    captureVisualSample(
      video = video,
      positionMs = positionMs,
      durationMs = durationMs,
      maxFrames = maxFrames,
      includeStoryboard = false,
    )
      .frames

  suspend fun captureVisualSample(
    video: VideoItem?,
    positionMs: Long,
    durationMs: Long,
    maxFrames: Int = 6,
    includeStoryboard: Boolean = true,
  ): VideoVisualSample {
    if (video == null || video.sourceType == VideoSourceType.NETWORK_STREAM || maxFrames <= 0) {
      return VideoVisualSample()
    }
    val uriString = video.uri.trim()
    if (uriString.isEmpty() || uriString.startsWith("http", ignoreCase = true)) {
      return VideoVisualSample()
    }

    return withTimeoutOrNull(FRAME_TIMEOUT_MS) {
      withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
          val parsedUri = Uri.parse(uriString)
          if (parsedUri.scheme.isNullOrBlank()) {
            retriever.setDataSource(uriString)
          } else {
            retriever.setDataSource(context, parsedUri)
          }

          val metadataDurationMs =
            retriever
              .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
              ?.toLongOrNull()
              ?.coerceAtLeast(0L)
              ?: 0L
          val effectiveDurationMs =
            durationMs.takeIf { it > 0L } ?: metadataDurationMs.takeIf { it > 0L } ?: video.durationMs
          val bitrateKbps =
            retriever
              .extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
              ?.toLongOrNull()
              ?.let { (it / 1_000L).toInt() }
              ?: 0
          val fps =
            retriever
              .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
              ?.toFloatOrNull()

          val timestampsMs =
            buildTargetTimestamps(
              positionMs = positionMs,
              durationMs = effectiveDurationMs,
              maxFrames = maxFrames,
            )

          val frames = ArrayList<SampledVideoFrame>(timestampsMs.size)
          timestampsMs.forEach { targetMs ->
            val timeUs = targetMs.coerceAtLeast(300L) * 1_000L
            val raw =
              retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: if (frames.isEmpty()) retriever.frameAtTime else null
            if (raw != null) {
              frames.add(SampledVideoFrame(timestampMs = targetMs, bitmap = downscaleIfNeeded(raw)))
            }
          }

          val currentClosest =
            frames.minByOrNull { kotlin.math.abs(it.timestampMs - positionMs.coerceAtLeast(0L)) }?.bitmap
          val storyboard =
            if (includeStoryboard && frames.size >= 2) {
              createStoryboardSheet(frames)
            } else {
              null
            }

          VideoVisualSample(
            frames = frames,
            storyboardBitmap = storyboard,
            currentFrameBitmap = currentClosest,
            extractedBitrateKbps = bitrateKbps,
            frameRateFps = fps,
          )
        } catch (e: Exception) {
          Log.d(TAG, "Frame sampling unavailable for ${video.title}: ${e.message}")
          VideoVisualSample()
        } finally {
          runCatching { retriever.release() }
        }
      }
    }
      ?: VideoVisualSample()
  }

  fun createStoryboardSheet(
    frames: List<SampledVideoFrame>,
    tileWidthPx: Int = 320,
    tileHeightPx: Int = 180,
  ): Bitmap? {
    val validFrames = frames.filter { !it.bitmap.isRecycled && it.bitmap.width > 0 && it.bitmap.height > 0 }
    if (validFrames.size < 2) return null

    val columns = if (validFrames.size <= 4) 2 else 3
    val rows = (validFrames.size + columns - 1) / columns
    val sheetWidth = (columns * tileWidthPx).coerceAtLeast(1)
    val sheetHeight = (rows * tileHeightPx).coerceAtLeast(1)
    val sheet = Bitmap.createBitmap(sheetWidth, sheetHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(sheet)
    canvas.drawColor(Color.rgb(16, 18, 24))

    val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 12, 14, 20) }
    val badgeBorderPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
      }
    val textPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 18f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      }

    val padding = 4f
    validFrames.forEachIndexed { index, frame ->
      val col = index % columns
      val row = index / columns
      val cellLeft = col * tileWidthPx + padding
      val cellTop = row * tileHeightPx + padding
      val cellRight = (col + 1) * tileWidthPx - padding
      val cellBottom = (row + 1) * tileHeightPx - padding
      val cellW = (cellRight - cellLeft).coerceAtLeast(1f)
      val cellH = (cellBottom - cellTop).coerceAtLeast(1f)

      val bmp = frame.bitmap
      val bmpAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
      val cellAspect = cellW / cellH
      val destRect =
        if (bmpAspect > cellAspect) {
          val drawH = cellW / bmpAspect
          val topOffset = (cellH - drawH) / 2f
          RectF(cellLeft, cellTop + topOffset, cellRight, cellTop + topOffset + drawH)
        } else {
          val drawW = cellH * bmpAspect
          val leftOffset = (cellW - drawW) / 2f
          RectF(cellLeft + leftOffset, cellTop, cellLeft + leftOffset + drawW, cellBottom)
        }

      canvas.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), destRect, imagePaint)

      val label = "#${index + 1} ${Formatters.formatDuration(frame.timestampMs)}"
      val textW = textPaint.measureText(label)
      val pillRect = RectF(cellLeft + 6f, cellTop + 6f, cellLeft + 6f + textW + 16f, cellTop + 32f)
      canvas.drawRoundRect(pillRect, 8f, 8f, badgeBgPaint)
      canvas.drawRoundRect(pillRect, 8f, 8f, badgeBorderPaint)
      canvas.drawText(label, pillRect.left + 8f, pillRect.bottom - 7f, textPaint)
    }

    return sheet
  }

  internal fun buildTargetTimestamps(
    positionMs: Long,
    durationMs: Long,
    maxFrames: Int,
  ): List<Long> {
    val current = positionMs.coerceAtLeast(500L)
    if (maxFrames <= 1 || durationMs <= 2_500L) {
      return listOf(current)
    }

    val targetCount = maxFrames.coerceIn(2, 8)
    val minSpacingMs = if (durationMs < 10_000L) 700L else 1_500L
    val ratios =
      when {
        targetCount >= 6 -> listOf(0.05, 0.23, 0.41, 0.59, 0.77, 0.93)
        targetCount == 5 -> listOf(0.06, 0.28, 0.50, 0.72, 0.92)
        else -> listOf(0.10, 0.42, 0.72, 0.90)
      }

    val candidates = mutableListOf(current)
    val upperBound = (durationMs - 300L).coerceAtLeast(400L)
    ratios.forEach { ratio ->
      val sample = (durationMs * ratio).toLong().coerceIn(400L, upperBound)
      if (candidates.none { kotlin.math.abs(it - sample) < minSpacingMs }) {
        candidates.add(sample)
      }
    }
    return candidates.take(targetCount).sorted()
  }

  fun downscaleIfNeeded(source: Bitmap): Bitmap {
    val maxDim = maxOf(source.width, source.height)
    if (maxDim <= MAX_FRAME_EDGE_PX || source.width <= 0 || source.height <= 0) {
      return source
    }
    val scale = MAX_FRAME_EDGE_PX.toFloat() / maxDim.toFloat()
    val targetW = (source.width * scale).toInt().coerceAtLeast(1)
    val targetH = (source.height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, targetW, targetH, true).also { scaled ->
      if (scaled !== source) {
        source.recycle()
      }
    }
  }
}
