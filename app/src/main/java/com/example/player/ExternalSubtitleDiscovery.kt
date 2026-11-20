package com.example.player

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.database.dao.ExternalSubtitleDao
import com.example.database.entity.ExternalSubtitleEntity
import com.example.domain.model.ExternalSubtitleAttachment
import com.example.domain.model.VideoItem
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface SubtitleImportResult {
  data class Success(val attachment: ExternalSubtitleAttachment) : SubtitleImportResult

  data class UnsupportedFormat(val formatLabel: String, val message: String) : SubtitleImportResult

  data class Error(val message: String) : SubtitleImportResult
}

@Singleton
class ExternalSubtitleDiscovery
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val externalSubtitleDao: ExternalSubtitleDao,
) {

  suspend fun loadSubtitlesForVideo(video: VideoItem): List<ExternalSubtitleAttachment> =
    withContext(Dispatchers.IO) {
      val savedEntities = externalSubtitleDao.getForVideo(video.id)
      val savedValid =
        savedEntities
          .filter { isUriReadable(Uri.parse(it.subtitleUri)) }
          .map { it.toDomain() }

      val discovered = discoverSiblingSubtitles(video)
      val merged = LinkedHashMap<String, ExternalSubtitleAttachment>()
      savedValid.forEach { merged[it.subtitleUri] = it }
      discovered.forEach { item ->
        if (!merged.containsKey(item.subtitleUri)) {
          merged[item.subtitleUri] = item
        }
      }
      merged.values.toList()
    }

  suspend fun registerSafSubtitle(
    videoId: String,
    uri: Uri,
  ): SubtitleImportResult =
    withContext(Dispatchers.IO) {
      val contentResolver = context.contentResolver
      runCatching {
        contentResolver.takePersistableUriPermission(
          uri,
          android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      }

      val displayName = queryDisplayName(contentResolver, uri)
      val reportedMime = runCatching { contentResolver.getType(uri) }.getOrNull()
      when (val resolved = SubtitleFormatResolver.resolve(displayName, reportedMime)) {
        is SubtitleFormatResolution.Unsupported ->
          SubtitleImportResult.UnsupportedFormat(resolved.formatLabel, resolved.reason)
        is SubtitleFormatResolution.Supported -> {
          if (!isUriReadable(uri)) {
            return@withContext SubtitleImportResult.Error(
              "Unable to open the selected subtitle file."
            )
          }
          val inferredLang = SubtitleFormatResolver.inferLanguageCode(displayName)
          val entity =
            ExternalSubtitleEntity(
              videoId = videoId,
              subtitleUri = uri.toString(),
              displayName = displayName,
              mimeType = resolved.mimeType,
              language = inferredLang,
              delayMs = 0L,
              isAutoDiscovered = false,
            )
          externalSubtitleDao.upsert(entity)
          SubtitleImportResult.Success(entity.toDomain())
        }
      }
    }

  suspend fun saveSubtitleDelay(
    videoId: String,
    subtitleUri: String,
    delayMs: Long,
  ) {
    withContext(Dispatchers.IO) {
      externalSubtitleDao.updateDelay(videoId = videoId, subtitleUri = subtitleUri, delayMs = delayMs)
    }
  }

  suspend fun readParsedSrtOrVttCues(
    uriString: String,
    mimeType: String?,
  ): List<TimedTextCue> =
    withContext(Dispatchers.IO) {
      val uri = Uri.parse(uriString)
      val isVtt = mimeType == androidx.media3.common.MimeTypes.TEXT_VTT ||
        uriString.lowercase().endsWith(".vtt")
      runCatching {
        val text =
          if (uri.scheme == "file") {
            uri.path?.let { File(it).readText(Charsets.UTF_8) }.orEmpty()
          } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
              stream.bufferedReader(Charsets.UTF_8).readText()
            }.orEmpty()
          }
        SrtVttSynchronizer.parse(text, isVtt = isVtt)
      }.getOrDefault(emptyList())
    }

  private fun discoverSiblingSubtitles(video: VideoItem): List<ExternalSubtitleAttachment> {
    val results = mutableListOf<ExternalSubtitleAttachment>()
    val videoUri = Uri.parse(video.uri)
    val baseTitle = video.title.substringBeforeLast('.').trim()
    if (baseTitle.isBlank()) return emptyList()

    // 1. Direct File sibling scan when playing file:// URI (e.g. app-scoped or user-chosen paths)
    if (videoUri.scheme == "file" && !videoUri.path.isNullOrBlank()) {
      val videoFile = File(videoUri.path!!)
      val parentDir = videoFile.parentFile
      val videoStem = videoFile.nameWithoutExtension
      if (parentDir != null && parentDir.isDirectory) {
        parentDir.listFiles()?.forEach { candidate ->
          if (
            candidate.isFile &&
              candidate.nameWithoutExtension.startsWith(videoStem, ignoreCase = true)
          ) {
            val res = SubtitleFormatResolver.resolve(candidate.name)
            if (res is SubtitleFormatResolution.Supported) {
              results.add(
                ExternalSubtitleAttachment(
                  videoId = video.id,
                  subtitleUri = Uri.fromFile(candidate).toString(),
                  displayName = candidate.name,
                  mimeType = res.mimeType,
                  language = SubtitleFormatResolver.inferLanguageCode(candidate.name),
                  delayMs = 0L,
                  isAutoDiscovered = true,
                )
              )
            }
          }
        }
      }
      return results
    }

    // 2. Best-effort MediaStore.Files sibling scan for shared sidecar subtitles with matching base name
    if (videoUri.scheme == "content") {
      runCatching {
        val collection = MediaStore.Files.getContentUri("external")
        val projection =
          buildList {
            add(MediaStore.Files.FileColumns._ID)
            add(MediaStore.Files.FileColumns.DISPLAY_NAME)
            add(MediaStore.Files.FileColumns.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
              add(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME)
            }
          }.toTypedArray()

        val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("$baseTitle%")

        context.contentResolver.query(collection, projection, selection, selectionArgs, null)
          ?.use { cursor ->
            val idIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
            val bucketIdx =
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME)
              } else -1

            while (cursor.moveToNext()) {
              val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
              val name = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
              val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
              val bucket = if (bucketIdx >= 0) cursor.getString(bucketIdx) else null
              if (
                bucket != null &&
                  video.folderName.isNotBlank() &&
                  !bucket.equals(video.folderName, ignoreCase = true)
              ) {
                continue
              }
              val resolution = SubtitleFormatResolver.resolve(name, mime)
              if (resolution is SubtitleFormatResolution.Supported) {
                val contentUri = ContentUris.withAppendedId(collection, id)
                if (isUriReadable(contentUri)) {
                  results.add(
                    ExternalSubtitleAttachment(
                      videoId = video.id,
                      subtitleUri = contentUri.toString(),
                      displayName = name,
                      mimeType = resolution.mimeType,
                      language = SubtitleFormatResolver.inferLanguageCode(name),
                      delayMs = 0L,
                      isAutoDiscovered = true,
                    )
                  )
                }
              }
            }
          }
      }
    }

    return results
  }

  private fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String {
    if (uri.scheme == "content") {
      runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
          ?.use { cursor ->
            if (cursor.moveToFirst()) {
              val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
              if (idx >= 0) {
                val name = cursor.getString(idx)
                if (!name.isNullOrBlank()) return name
              }
            }
          }
      }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
      ?: "external_subtitle.srt"
  }

  private fun isUriReadable(uri: Uri): Boolean {
    return runCatching {
      if (uri.scheme == "file") {
        uri.path?.let { File(it).canRead() } ?: false
      } else {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
      }
    }.getOrDefault(false)
  }

  private fun ExternalSubtitleEntity.toDomain() =
    ExternalSubtitleAttachment(
      videoId = videoId,
      subtitleUri = subtitleUri,
      displayName = displayName,
      mimeType = mimeType,
      language = language,
      delayMs = delayMs,
      isAutoDiscovered = isAutoDiscovered,
    )
}
