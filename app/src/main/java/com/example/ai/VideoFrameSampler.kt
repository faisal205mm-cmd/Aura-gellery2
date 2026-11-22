package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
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

@Singleton
class VideoFrameSampler
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
) {
  companion object {
    private const val TAG = "VideoFrameSampler"
    private const val MAX_FRAME_EDGE_PX = 512
    private const val FRAME_TIMEOUT_MS = 4_000L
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
  ): List<SampledVideoFrame> {
    if (video == null || video.sourceType == VideoSourceType.NETWORK_STREAM || maxFrames <= 0) {
      return emptyList()
    }
    val uriString = video.uri.trim()
    if (uriString.isEmpty() || uriString.startsWith("http", ignoreCase = true)) {
      return emptyList()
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
          frames
        } catch (e: Exception) {
          Log.d(TAG, "Frame sampling unavailable for ${video.title}: ${e.message}")
          emptyList()
        } finally {
          runCatching { retriever.release() }
        }
      }
    }
      ?: emptyList()
  }

  private fun buildTargetTimestamps(
    positionMs: Long,
    durationMs: Long,
    maxFrames: Int,
  ): List<Long> {
    val current = positionMs.coerceAtLeast(500L)
    if (maxFrames == 1 || durationMs <= 2_500L) {
      return listOf(current)
    }

    val candidates = mutableListOf(current)
    val ratios = listOf(0.10, 0.42, 0.72, 0.90)
    ratios.forEach { ratio ->
      val sample = (durationMs * ratio).toLong().coerceIn(400L, (durationMs - 300L).coerceAtLeast(400L))
      if (candidates.none { kotlin.math.abs(it - sample) < 1_500L }) {
        candidates.add(sample)
      }
    }
    return candidates.take(maxFrames).sorted()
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
