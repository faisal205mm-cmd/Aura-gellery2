package com.example.media

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.utils.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Singleton
class MediaMetadataExtractor
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

  suspend fun extractFromLocalUri(uri: Uri, persistPermission: Boolean): VideoItem =
    withContext(ioDispatcher) {
      val contentResolver = context.contentResolver
      if (persistPermission) {
        runCatching {
          contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
          )
        }
      }

      var displayName: String? = null
      var sizeBytes = 0L
      runCatching {
        contentResolver.query(
          uri,
          arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
          null,
          null,
          null,
        )?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
          }
        }
      }

      val mimeType = contentResolver.getType(uri) ?: "video/*"
      var durationMs = 0L
      var width = 0
      var height = 0
      var embeddedTitle: String? = null

      val retriever = MediaMetadataRetriever()
      try {
        retriever.setDataSource(context, uri)
        durationMs =
          retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ?: 0L
        val rawWidth =
          retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            ?: 0
        val rawHeight =
          retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            ?: 0
        val rotation =
          retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) {
          width = rawHeight
          height = rawWidth
        } else {
          width = rawWidth
          height = rawHeight
        }
        embeddedTitle =
          retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf {
            it.isNotBlank()
          }
      } catch (_: Exception) {
        // Fallback to basic ContentResolver attributes when retriever cannot parse container.
      } finally {
        runCatching { retriever.release() }
      }

      val cleanedTitle =
        (displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
          ?: embeddedTitle
          ?: uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
          ?: "Imported Video")

      val folderName = resolveFolderLabel(uri, contentResolver)

      VideoItem(
        id = UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString(),
        uri = uri.toString(),
        title = cleanedTitle,
        folderName = folderName,
        durationMs = durationMs,
        width = width,
        height = height,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        sourceType = VideoSourceType.LOCAL_URI,
        dateAddedMs = System.currentTimeMillis(),
      )
    }

  fun createNetworkStreamItem(url: String, customTitle: String?): VideoItem {
    val trimmed = url.trim()
    val validated =
      com.example.player.NetworkStreamUrlValidator.validate(trimmed)
        as? com.example.player.StreamUrlValidationResult.Valid
    val effectiveUrl = validated?.normalizedUrl ?: trimmed
    val ytRef = com.example.player.YouTubeUrlParser.parse(effectiveUrl)
    val isFb = ytRef == null && com.example.player.FacebookStreamResolver.isFacebookUrl(effectiveUrl)
    val parsed = Uri.parse(effectiveUrl)
    val fallbackTitle =
      validated?.suggestedTitle
        ?: ytRef?.let { "YouTube (${it.videoId})" }
        ?: parsed.lastPathSegment?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
        ?: parsed.host
        ?: "Network Stream"
    val finalTitle = customTitle?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
    val mime =
      validated?.inferredContainerMime
        ?: when {
          ytRef != null -> "video/youtube"
          trimmed.contains(".m3u8", ignoreCase = true) -> "application/x-mpegURL"
          trimmed.contains(".mpd", ignoreCase = true) -> "application/dash+xml"
          else -> "video/mp4"
        }
    return VideoItem(
      id = UUID.nameUUIDFromBytes(effectiveUrl.toByteArray()).toString(),
      uri = effectiveUrl,
      title = finalTitle,
      folderName =
        when {
          ytRef != null -> "YouTube"
          isFb -> "Facebook"
          else -> validated?.host ?: parsed.host ?: "Network Stream"
        },
      durationMs = 0L,
      width = 0,
      height = 0,
      sizeBytes = 0L,
      mimeType = mime,
      sourceType = VideoSourceType.NETWORK_STREAM,
      dateAddedMs = System.currentTimeMillis(),
    )
  }

  private fun resolveFolderLabel(uri: Uri, contentResolver: ContentResolver): String {
    if (uri.scheme == ContentResolver.SCHEME_FILE) {
      return uri.path?.substringBeforeLast('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "Device Storage"
    }
    val authority = uri.authority.orEmpty()
    return when {
      authority.contains("photopicker", ignoreCase = true) -> "Device Gallery"
      authority.contains("downloads", ignoreCase = true) -> "Downloads"
      authority.contains("externalstorage", ignoreCase = true) -> {
        uri.lastPathSegment
          ?.substringAfter(':', "")
          ?.substringBeforeLast('/', "")
          ?.substringAfterLast('/')
          ?.takeIf { it.isNotBlank() } ?: "Device Folders"
      }
      else -> "Local Media"
    }
  }
}
