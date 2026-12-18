package com.example.data.repository

import android.net.Uri
import androidx.room.withTransaction
import com.example.data.mapper.toDomain
import com.example.data.mapper.toEntity
import com.example.database.AuraDatabase
import com.example.database.dao.FavoriteDao
import com.example.database.dao.PlaybackHistoryDao
import com.example.database.dao.ResumePositionDao
import com.example.database.dao.VideoDao
import com.example.database.entity.FavoriteEntity
import com.example.database.entity.ResumePositionEntity
import com.example.database.entity.VideoEntity
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.domain.repository.NetworkStreamSeed
import com.example.domain.repository.VideoRepository
import com.example.media.MediaMetadataExtractor
import com.example.media.MediaStoreVideoDataSource
import com.example.utils.AppError
import com.example.utils.AppResult
import com.example.utils.ErrorHandler
import com.example.utils.IoDispatcher
import com.example.utils.safeCall
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class VideoRepositoryImpl
private constructor(
  private val database: AuraDatabase?,
  private val videoDao: VideoDao,
  private val playbackHistoryDao: PlaybackHistoryDao,
  private val favoriteDao: FavoriteDao,
  private val resumePositionDao: ResumePositionDao,
  private val metadataExtractor: MediaMetadataExtractor,
  private val mediaStoreDataSource: MediaStoreVideoDataSource,
  private val errorHandler: ErrorHandler,
  private val ioDispatcher: CoroutineDispatcher,
  @Suppress("UNUSED_PARAMETER") internalMarker: Byte,
) : VideoRepository {

  @Inject
  constructor(
    database: AuraDatabase,
    videoDao: VideoDao,
    playbackHistoryDao: PlaybackHistoryDao,
    favoriteDao: FavoriteDao,
    resumePositionDao: ResumePositionDao,
    metadataExtractor: MediaMetadataExtractor,
    mediaStoreDataSource: MediaStoreVideoDataSource,
    errorHandler: ErrorHandler,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
  ) : this(
    database = database,
    videoDao = videoDao,
    playbackHistoryDao = playbackHistoryDao,
    favoriteDao = favoriteDao,
    resumePositionDao = resumePositionDao,
    metadataExtractor = metadataExtractor,
    mediaStoreDataSource = mediaStoreDataSource,
    errorHandler = errorHandler,
    ioDispatcher = ioDispatcher,
    internalMarker = 0,
  )

  constructor(
    videoDao: VideoDao,
    playbackHistoryDao: PlaybackHistoryDao,
    favoriteDao: FavoriteDao,
    resumePositionDao: ResumePositionDao,
    metadataExtractor: MediaMetadataExtractor,
    mediaStoreDataSource: MediaStoreVideoDataSource,
    errorHandler: ErrorHandler,
    ioDispatcher: CoroutineDispatcher,
  ) : this(
    database = null,
    videoDao = videoDao,
    playbackHistoryDao = playbackHistoryDao,
    favoriteDao = favoriteDao,
    resumePositionDao = resumePositionDao,
    metadataExtractor = metadataExtractor,
    mediaStoreDataSource = mediaStoreDataSource,
    errorHandler = errorHandler,
    ioDispatcher = ioDispatcher,
    internalMarker = 0,
  )

  private val syncMutex = Mutex()

  private suspend inline fun <T> runInTransaction(crossinline block: suspend () -> T): T {
    val db = database
    return if (db != null) {
      db.withTransaction { block() }
    } else {
      block()
    }
  }

  override fun observeAllVideos(): Flow<List<VideoItem>> =
    combine(
      videoDao.observeAllVideos(),
      favoriteDao.observeFavoriteIds(),
      resumePositionDao.observeAll(),
      playbackHistoryDao.observeAll(),
    ) { entities, favoriteIds, resumeList, historyList ->
      val favSet = favoriteIds.toHashSet()
      val resumeMap = resumeList.associateBy { it.videoId }
      val historyMap = historyList.associateBy { it.videoId }
      entities.map { entity ->
        mergeEntityWithNormalizedTables(
          entity = entity,
          isFavoriteOverride = entity.id in favSet || entity.isFavorite,
          resumePos = resumeMap[entity.id]?.positionMs,
          historyPlayedAt = historyMap[entity.id]?.playedAtMs,
        )
      }
    }

  override fun observeVideoById(videoId: String): Flow<VideoItem?> =
    combine(
      videoDao.observeVideoById(videoId),
      favoriteDao.observeFavoriteIds(),
      resumePositionDao.observeAll(),
      playbackHistoryDao.observeAll(),
    ) { entity, favoriteIds, resumeList, historyList ->
      entity?.let {
        mergeEntityWithNormalizedTables(
          entity = it,
          isFavoriteOverride = it.id in favoriteIds || it.isFavorite,
          resumePos = resumeList.firstOrNull { r -> r.videoId == it.id }?.positionMs,
          historyPlayedAt = historyList.firstOrNull { h -> h.videoId == it.id }?.playedAtMs,
        )
      }
    }

  override suspend fun getVideoById(videoId: String): VideoItem? =
    withContext(ioDispatcher) {
      val entity = videoDao.getVideoById(videoId) ?: return@withContext null
      val isFav = entity.isFavorite || favoriteDao.getByVideoId(videoId) != null
      val resumePos = resumePositionDao.getByVideoId(videoId)?.positionMs
      val historyAt = playbackHistoryDao.getByVideoId(videoId)?.playedAtMs
      mergeEntityWithNormalizedTables(entity, isFav, resumePos, historyAt)
    }

  private fun mergeEntityWithNormalizedTables(
    entity: VideoEntity,
    isFavoriteOverride: Boolean,
    resumePos: Long?,
    historyPlayedAt: Long?,
  ): VideoItem {
    val domain = entity.toDomain()
    return domain.copy(
      isFavorite = isFavoriteOverride,
      lastPlayedPositionMs = resumePos ?: domain.lastPlayedPositionMs,
      lastPlayedAtMs = historyPlayedAt ?: domain.lastPlayedAtMs,
    )
  }

  override suspend fun syncMediaStoreLibrary(): AppResult<Int> {
    val result =
      withContext(ioDispatcher) {
        syncMutex.withLock {
          safeCall {
            val existingMediaStoreMap =
              videoDao.getAllMediaStoreVideos().associateBy { it.uri }
            val activeUris = HashSet<String>()

            mediaStoreDataSource.scanAllAccessibleVideos(
              pageSize = MediaStoreVideoDataSource.DEFAULT_SCAN_PAGE_SIZE,
              onPageDiscovered = { pageItems ->
                val mergedEntities =
                  pageItems.map { fresh ->
                    activeUris.add(fresh.uri)
                    val existing =
                      existingMediaStoreMap[fresh.uri] ?: videoDao.getVideoByUri(fresh.uri)
                    if (existing != null) {
                      fresh
                        .copy(
                          id = existing.id,
                          lastPlayedPositionMs = existing.lastPlayedPositionMs,
                          lastPlayedAtMs = existing.lastPlayedAtMs,
                          isFavorite = existing.isFavorite,
                        )
                        .toEntity()
                    } else {
                      fresh.toEntity()
                    }
                  }
                videoDao.upsertVideos(mergedEntities)
              },
            )

            val staleIds =
              existingMediaStoreMap.values
                .filter { it.uri !in activeUris }
                .map { it.id }
            if (staleIds.isNotEmpty()) {
              runInTransaction {
                staleIds.chunked(200).forEach { batch ->
                  videoDao.deleteVideosByIds(batch)
                  playbackHistoryDao.deleteByVideoIds(batch)
                  favoriteDao.deleteByVideoIds(batch)
                  resumePositionDao.deleteByVideoIds(batch)
                }
              }
            }

            activeUris.size
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun importLocalVideos(
    uris: List<Uri>,
    persistPermission: Boolean,
  ): AppResult<List<VideoItem>> {
    if (uris.isEmpty()) return AppResult.Success(emptyList())
    val result =
      withContext(ioDispatcher) {
        syncMutex.withLock {
          safeCall {
            val distinctUris = uris.distinctBy { it.toString() }
            val imported =
              distinctUris.map { uri ->
                val existing = videoDao.getVideoByUri(uri.toString())
                val extracted = metadataExtractor.extractFromLocalUri(uri, persistPermission)
                if (existing != null) {
                  val isFav =
                    existing.isFavorite || favoriteDao.getByVideoId(existing.id) != null
                  val resumePos =
                    resumePositionDao.getByVideoId(existing.id)?.positionMs
                      ?: existing.lastPlayedPositionMs
                  val historyAt =
                    playbackHistoryDao.getByVideoId(existing.id)?.playedAtMs
                      ?: existing.lastPlayedAtMs
                  extracted.copy(
                    id = existing.id,
                    dateAddedMs = existing.dateAddedMs,
                    lastPlayedPositionMs = resumePos,
                    lastPlayedAtMs = historyAt,
                    isFavorite = isFav,
                  )
                } else {
                  extracted
                }
              }
            videoDao.upsertVideos(imported.map { it.toEntity() })
            imported
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun addNetworkStream(url: String, title: String?): AppResult<VideoItem> {
    val validation = com.example.player.NetworkStreamUrlValidator.validate(url)
    if (validation is com.example.player.StreamUrlValidationResult.Invalid) {
      val validationError = AppError.Validation(validation.reason)
      errorHandler.report(validationError)
      return AppResult.Error(validationError)
    }
    val trimmed = (validation as com.example.player.StreamUrlValidationResult.Valid).normalizedUrl
    val ytRef = com.example.player.YouTubeUrlParser.parse(trimmed)

    val result =
      withContext(ioDispatcher) {
        val ytMeta =
          if (ytRef != null && title.isNullOrBlank()) {
            com.example.player.YouTubeUrlParser.fetchOEmbedMetadata(ytRef)
          } else {
            null
          }
        syncMutex.withLock {
          safeCall {
            val existing = videoDao.getVideoByUri(trimmed)
            val resolvedTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: ytMeta?.title
            val item =
              metadataExtractor.createNetworkStreamItem(trimmed, resolvedTitle).let { base ->
                val withAuthor =
                  if (ytMeta?.authorName != null) {
                    base.copy(folderName = "YouTube • ${ytMeta.authorName}")
                  } else {
                    base
                  }
                if (existing != null) {
                  val isFav =
                    existing.isFavorite || favoriteDao.getByVideoId(existing.id) != null
                  val resumePos =
                    resumePositionDao.getByVideoId(existing.id)?.positionMs
                      ?: existing.lastPlayedPositionMs
                  val historyAt =
                    playbackHistoryDao.getByVideoId(existing.id)?.playedAtMs
                      ?: existing.lastPlayedAtMs
                  withAuthor.copy(
                    id = existing.id,
                    title =
                      resolvedTitle
                        ?: existing.title.takeUnless {
                          it.startsWith("YouTube (") ||
                            it.startsWith("Facebook Video") ||
                            it.startsWith("Facebook Reel")
                        }
                        ?: withAuthor.title,
                    folderName =
                      when {
                        ytMeta?.authorName != null -> "YouTube • ${ytMeta.authorName}"
                        existing.folderName.isNotBlank() -> existing.folderName
                        else -> withAuthor.folderName
                      },
                    durationMs = existing.durationMs.takeIf { it > 0L } ?: withAuthor.durationMs,
                    width = existing.width.takeIf { it > 0 } ?: withAuthor.width,
                    height = existing.height.takeIf { it > 0 } ?: withAuthor.height,
                    mimeType = existing.mimeType.takeIf { it.isNotBlank() } ?: withAuthor.mimeType,
                    dateAddedMs = existing.dateAddedMs,
                    lastPlayedPositionMs = resumePos,
                    lastPlayedAtMs = historyAt,
                    isFavorite = isFav,
                  )
                } else {
                  withAuthor
                }
              }
            videoDao.upsertVideo(item.toEntity())
            item
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun addNetworkStreamBatch(
    items: List<NetworkStreamSeed>
  ): AppResult<List<VideoItem>> {
    if (items.isEmpty()) return AppResult.Success(emptyList())
    val result =
      withContext(ioDispatcher) {
        syncMutex.withLock {
          safeCall {
            val baseTimestampMs = System.currentTimeMillis()
            val prepared = ArrayList<VideoItem>(items.size)
            val seenUris = HashSet<String>(items.size)
            items.forEachIndexed { index, seed ->
              val validated =
                com.example.player.NetworkStreamUrlValidator.validate(seed.url)
                  as? com.example.player.StreamUrlValidationResult.Valid ?: return@forEachIndexed
              val normalized = validated.normalizedUrl
              if (!seenUris.add(normalized)) return@forEachIndexed

              val existing = videoDao.getVideoByUri(normalized)
              val cleanTitle = seed.title?.trim()?.takeIf { it.isNotBlank() }
              val base = metadataExtractor.createNetworkStreamItem(normalized, cleanTitle)
              val targetFolder =
                seed.folderName?.trim()?.takeIf { it.isNotBlank() } ?: base.folderName
              val targetDuration = seed.durationMs.takeIf { it > 0L } ?: base.durationMs
              val targetMime = seed.mimeType?.trim()?.takeIf { it.isNotBlank() } ?: base.mimeType

              val merged =
                if (existing != null) {
                  val isFav =
                    existing.isFavorite || favoriteDao.getByVideoId(existing.id) != null
                  val resumePos =
                    resumePositionDao.getByVideoId(existing.id)?.positionMs
                      ?: existing.lastPlayedPositionMs
                  val historyAt =
                    playbackHistoryDao.getByVideoId(existing.id)?.playedAtMs
                      ?: existing.lastPlayedAtMs
                  base.copy(
                    id = existing.id,
                    title =
                      cleanTitle
                        ?: existing.title.takeUnless {
                          it.startsWith("YouTube (") ||
                            it.startsWith("Facebook Video") ||
                            it.startsWith("Facebook Reel")
                        }
                        ?: base.title,
                    folderName = targetFolder.ifBlank { existing.folderName },
                    durationMs = targetDuration.takeIf { it > 0L } ?: existing.durationMs,
                    width = existing.width.takeIf { it > 0 } ?: base.width,
                    height = existing.height.takeIf { it > 0 } ?: base.height,
                    mimeType = targetMime.ifBlank { existing.mimeType },
                    dateAddedMs = baseTimestampMs - index,
                    lastPlayedPositionMs = resumePos,
                    lastPlayedAtMs = historyAt,
                    isFavorite = isFav,
                  )
                } else {
                  base.copy(
                    folderName = targetFolder,
                    durationMs = targetDuration,
                    mimeType = targetMime,
                    dateAddedMs = baseTimestampMs - index,
                  )
                }
              prepared.add(merged)
            }
            if (prepared.isNotEmpty()) {
              runInTransaction {
                prepared.chunked(100).forEach { chunk ->
                  videoDao.upsertVideos(chunk.map { it.toEntity() })
                }
              }
            }
            prepared.toList()
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun updateNetworkStreamMetadata(
    videoId: String,
    title: String?,
    folderName: String?,
    durationMs: Long,
    mimeType: String?,
  ): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        syncMutex.withLock {
          safeCall {
            val existing = videoDao.getVideoById(videoId) ?: return@safeCall
            if (existing.sourceType != VideoSourceType.NETWORK_STREAM.name) return@safeCall

            val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }
            val nextTitle =
              if (
                cleanTitle != null &&
                  (existing.title.startsWith("YouTube (") ||
                    existing.title.startsWith("Facebook Video") ||
                    existing.title.startsWith("Facebook Reel") ||
                    existing.title == existing.uri ||
                    existing.title == existing.folderName ||
                    existing.title == "Network Stream" ||
                    existing.title == "watch" ||
                    existing.title == "video" ||
                    cleanTitle.length > existing.title.length)
              ) {
                cleanTitle
              } else {
                existing.title
              }
            val cleanFolder = folderName?.trim()?.takeIf { it.isNotBlank() }
            val nextFolder = cleanFolder ?: existing.folderName
            val nextDuration = durationMs.takeIf { it > 0L } ?: existing.durationMs
            val cleanMime =
              mimeType?.trim()?.takeIf {
                it.isNotBlank() && !it.equals("text/html", ignoreCase = true)
              }
            val nextMime = cleanMime ?: existing.mimeType

            if (
              nextTitle != existing.title ||
                nextFolder != existing.folderName ||
                nextDuration != existing.durationMs ||
                nextMime != existing.mimeType
            ) {
              videoDao.upsertVideo(
                existing.copy(
                  title = nextTitle,
                  folderName = nextFolder,
                  durationMs = nextDuration,
                  mimeType = nextMime,
                )
              )
            }
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun toggleFavorite(videoId: String, isFavorite: Boolean): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          runInTransaction {
            videoDao.updateFavorite(videoId, isFavorite)
            if (isFavorite) {
              favoriteDao.upsert(FavoriteEntity(videoId = videoId))
            } else {
              favoriteDao.deleteByVideoId(videoId)
            }
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun updatePlaybackProgress(
    videoId: String,
    positionMs: Long,
    durationMs: Long,
  ): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          val safePosition = positionMs.coerceAtLeast(0L)
          val safeDuration = durationMs.coerceAtLeast(0L)
          val now = System.currentTimeMillis()
          runInTransaction {
            videoDao.updatePlaybackProgress(
              videoId = videoId,
              positionMs = safePosition,
              durationMs = safeDuration,
              playedAtMs = now,
            )
            resumePositionDao.upsert(
              ResumePositionEntity(
                videoId = videoId,
                positionMs = safePosition,
                durationMs = safeDuration,
                updatedAtMs = now,
              )
            )
            playbackHistoryDao.recordPlayback(
              videoId = videoId,
              positionMs = safePosition,
              durationMs = safeDuration,
              playedAtMs = now,
            )
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun renameVideo(videoId: String, newTitle: String): AppResult<Unit> {
    val cleanTitle = newTitle.trim()
    if (cleanTitle.isEmpty()) {
      val err = AppError.Validation("Video title cannot be empty.")
      errorHandler.report(err)
      return AppResult.Error(err)
    }
    val result =
      withContext(ioDispatcher) { safeCall { videoDao.renameVideo(videoId, cleanTitle) } }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun removeVideo(videoId: String): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          runInTransaction {
            videoDao.deleteVideoById(videoId)
            playbackHistoryDao.deleteByVideoId(videoId)
            favoriteDao.deleteByVideoId(videoId)
            resumePositionDao.deleteByVideoId(videoId)
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun clearVideoHistory(videoId: String): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          runInTransaction {
            videoDao.clearVideoHistory(videoId)
            playbackHistoryDao.deleteByVideoId(videoId)
            resumePositionDao.deleteByVideoId(videoId)
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }

  override suspend fun clearWatchHistory(): AppResult<Unit> {
    val result =
      withContext(ioDispatcher) {
        safeCall {
          runInTransaction {
            videoDao.clearWatchHistory()
            playbackHistoryDao.clearAll()
            resumePositionDao.clearAll()
          }
        }
      }
    if (result is AppResult.Error) errorHandler.report(result.error)
    return result
  }
}
