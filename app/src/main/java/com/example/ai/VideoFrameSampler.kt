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

@Singleton
class VideoFrameSampler
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
) {
  companion object {
    private const val TAG = "VideoFrameSampler"
    private const val MAX_FRAME_EDGE_PX = 720
    private const val FRAME_TIMEOUT_MS = 2_500L
  }

  suspend fun captureFrame(video: VideoItem?, positionMs: Long): Bitmap? {
    if (video == null || video.sourceType == VideoSourceType.NETWORK_STREAM) return null
    val uriString = video.uri.trim()
    if (uriString.isEmpty() || uriString.startsWith("http", ignoreCase = true)) return null

    return withTimeoutOrNull(FRAME_TIMEOUT_MS) {
      withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
          val parsedUri = Uri.parse(uriString)
          retriever.setDataSource(context, parsedUri)
          val timeUs = positionMs.coerceAtLeast(1_000L) * 1_000L
          val raw =
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
              ?: retriever.frameAtTime
              ?: return@withContext null
          downscaleIfNeeded(raw)
        } catch (e: Exception) {
          Log.d(TAG, "Frame sampling unavailable for ${video.title}: ${e.message}")
          null
        } finally {
          runCatching { retriever.release() }
        }
      }
    }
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
