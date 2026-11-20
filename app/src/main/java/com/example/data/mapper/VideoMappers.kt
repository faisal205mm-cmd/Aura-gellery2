package com.example.data.mapper

import com.example.database.entity.PlaylistWithVideos
import com.example.database.entity.VideoEntity
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.domain.model.VideoSourceType

fun VideoEntity.toDomain(): VideoItem =
  VideoItem(
    id = id,
    uri = uri,
    title = title,
    folderName = folderName,
    durationMs = durationMs,
    width = width,
    height = height,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    sourceType =
      runCatching { VideoSourceType.valueOf(sourceType) }.getOrDefault(VideoSourceType.LOCAL_URI),
    dateAddedMs = dateAddedMs,
    mediaStoreId = mediaStoreId,
    volumeName = volumeName,
    lastPlayedPositionMs = lastPlayedPositionMs,
    lastPlayedAtMs = lastPlayedAtMs,
    isFavorite = isFavorite,
  )

fun VideoItem.toEntity(): VideoEntity =
  VideoEntity(
    id = id,
    uri = uri,
    title = title,
    folderName = folderName,
    durationMs = durationMs,
    width = width,
    height = height,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    sourceType = sourceType.name,
    dateAddedMs = dateAddedMs,
    mediaStoreId = mediaStoreId,
    volumeName = volumeName,
    lastPlayedPositionMs = lastPlayedPositionMs,
    lastPlayedAtMs = lastPlayedAtMs,
    isFavorite = isFavorite,
  )

fun PlaylistWithVideos.toDomain(): VideoPlaylist =
  VideoPlaylist(
    id = playlist.id,
    name = playlist.name,
    description = playlist.description,
    createdAtMs = playlist.createdAtMs,
    videos = videos.map { it.toDomain() },
  )
