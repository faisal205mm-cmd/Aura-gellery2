package com.example.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.utils.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

@Singleton
class MediaStoreVideoDataSource
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

  companion object {
    const val DEFAULT_SCAN_PAGE_SIZE = 100
  }

  fun observeMediaStoreChanges(): Flow<Unit> = callbackFlow {
    val handler = Handler(Looper.getMainLooper())
    val observer =
      object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
          trySend(Unit)
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
          trySend(Unit)
        }
      }

    val resolver = context.contentResolver
    resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      runCatching {
        resolver.registerContentObserver(
          MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
          true,
          observer,
        )
      }
    }

    awaitClose { resolver.unregisterContentObserver(observer) }
  }

  /**
   * Scans all accessible internal & removable MediaStore video volumes in bounded pages
   * so large libraries never load everything in a single cursor window.
   */
  suspend fun scanAllAccessibleVideos(
    pageSize: Int = DEFAULT_SCAN_PAGE_SIZE,
    onPageDiscovered: suspend (List<VideoItem>) -> Unit = {},
  ): List<VideoItem> =
    withContext(ioDispatcher) {
      if (!MediaPermissionHelper.hasAnyMediaAccess(context)) {
        return@withContext emptyList()
      }

      val discoveredByUri = LinkedHashMap<String, VideoItem>()
      val volumeTargets = resolveAccessibleVolumes()

      for ((volumeName, collectionUri) in volumeTargets) {
        var offset = 0
        while (true) {
          val page = queryVideoPage(collectionUri, volumeName, limit = pageSize, offset = offset)
          if (page.isEmpty()) break

          val uniquePageItems = ArrayList<VideoItem>(page.size)
          for (item in page) {
            if (!discoveredByUri.containsKey(item.uri)) {
              discoveredByUri[item.uri] = item
              uniquePageItems.add(item)
            }
          }
          if (uniquePageItems.isNotEmpty()) {
            onPageDiscovered(uniquePageItems)
          }

          if (page.size < pageSize) break
          offset += page.size
        }
      }

      discoveredByUri.values.toList()
    }

  private fun resolveAccessibleVolumes(): List<Pair<String, Uri>> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val volumeNames =
        runCatching { MediaStore.getExternalVolumeNames(context) }.getOrNull().orEmpty()
      if (volumeNames.isNotEmpty()) {
        return volumeNames.map { vol -> vol to MediaStore.Video.Media.getContentUri(vol) }
      }
    }
    return listOf("external" to MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
  }

  private fun queryVideoPage(
    collectionUri: Uri,
    volumeName: String,
    limit: Int,
    offset: Int,
  ): List<VideoItem> {
    val projection = buildProjection()
    val items = ArrayList<VideoItem>()

    val cursor: Cursor? =
      try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          val queryArgs =
            Bundle().apply {
              putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
              putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
              putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Video.Media.DATE_ADDED),
              )
              putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
              )
            }
          context.contentResolver.query(collectionUri, projection, queryArgs, null)
        } else {
          val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"
          context.contentResolver.query(collectionUri, projection, null, null, sortOrder)
        }
      } catch (_: SecurityException) {
        null
      } catch (_: IllegalArgumentException) {
        null
      }

    cursor?.use { c ->
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        if (!c.moveToPosition(offset)) return emptyList()
      } else {
        if (!c.moveToFirst()) return emptyList()
      }

      val idCol = c.getColumnIndex(MediaStore.Video.Media._ID)
      val displayNameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
      val titleCol = c.getColumnIndex(MediaStore.Video.Media.TITLE)
      val durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
      val sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE)
      val widthCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
      val heightCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
      val resolutionCol = c.getColumnIndex(MediaStore.Video.Media.RESOLUTION)
      val mimeCol = c.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
      val dateAddedCol = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
      val bucketCol = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
      val relativePathCol =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
          c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
        else -1

      var count = 0
      do {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && count >= limit) break
        if (idCol < 0) continue

        val mediaId = c.getLong(idCol)
        val contentUri = ContentUris.withAppendedId(collectionUri, mediaId)
        val uriString = contentUri.toString()

        val displayName = if (displayNameCol >= 0) c.getString(displayNameCol) else null
        val mediaTitle = if (titleCol >= 0) c.getString(titleCol) else null
        val cleanTitle =
          displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
            ?: mediaTitle?.takeIf { it.isNotBlank() }
            ?: "Video $mediaId"

        val durationMs = if (durationCol >= 0) c.getLong(durationCol).coerceAtLeast(0L) else 0L
        val sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol).coerceAtLeast(0L) else 0L

        var width = if (widthCol >= 0) c.getInt(widthCol).coerceAtLeast(0) else 0
        var height = if (heightCol >= 0) c.getInt(heightCol).coerceAtLeast(0) else 0
        if ((width == 0 || height == 0) && resolutionCol >= 0) {
          val parsed = parseResolutionString(c.getString(resolutionCol))
          if (parsed != null) {
            width = parsed.first
            height = parsed.second
          }
        }

        val mimeType =
          (if (mimeCol >= 0) c.getString(mimeCol) else null)?.takeIf { it.isNotBlank() }
            ?: "video/mp4"

        val rawDateSec = if (dateAddedCol >= 0) c.getLong(dateAddedCol) else 0L
        val dateAddedMs =
          if (rawDateSec > 0L) rawDateSec * 1_000L else System.currentTimeMillis()

        val bucketName = if (bucketCol >= 0) c.getString(bucketCol) else null
        val relativePath = if (relativePathCol >= 0) c.getString(relativePathCol) else null
        val folderLabel = formatFolderLabel(bucketName, relativePath, volumeName)

        items.add(
          VideoItem(
            id = UUID.nameUUIDFromBytes(uriString.toByteArray()).toString(),
            uri = uriString,
            title = cleanTitle,
            folderName = folderLabel,
            durationMs = durationMs,
            width = width,
            height = height,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            sourceType = VideoSourceType.MEDIASTORE,
            dateAddedMs = dateAddedMs,
            mediaStoreId = mediaId,
            volumeName = volumeName,
          )
        )
        count++
      } while (c.moveToNext())
    }

    return items
  }

  private fun buildProjection(): Array<String> {
    val cols =
      mutableListOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.TITLE,
        MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.WIDTH,
        MediaStore.Video.Media.HEIGHT,
        MediaStore.Video.Media.RESOLUTION,
        MediaStore.Video.Media.MIME_TYPE,
        MediaStore.Video.Media.DATE_ADDED,
        MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
      )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      cols.add(MediaStore.Video.Media.RELATIVE_PATH)
    }
    return cols.toTypedArray()
  }

  private fun formatFolderLabel(
    bucketName: String?,
    relativePath: String?,
    volumeName: String,
  ): String {
    val folderFromPath =
      relativePath
        ?.trim('/')
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
    val baseName =
      bucketName?.takeIf { it.isNotBlank() } ?: folderFromPath ?: "Internal Storage"
    val isPrimary =
      volumeName == "external" ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
          volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY)
    return if (isPrimary) baseName else "SD • $baseName"
  }

  private fun parseResolutionString(raw: String?): Pair<Int, Int>? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.lowercase().split("x", "×")
    if (parts.size != 2) return null
    val w = parts[0].trim().toIntOrNull() ?: return null
    val h = parts[1].trim().toIntOrNull() ?: return null
    return if (w > 0 && h > 0) w to h else null
  }
}
