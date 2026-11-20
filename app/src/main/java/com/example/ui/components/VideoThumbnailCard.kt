package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import coil.size.Precision
import com.example.R
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.DeviceMemoryProfile
import com.example.utils.Formatters

@Composable
fun VideoGridCard(
  video: VideoItem,
  onClick: () -> Unit,
  onToggleFavorite: () -> Unit,
  onAddToPlaylist: () -> Unit,
  onRename: () -> Unit,
  onShowInfo: () -> Unit,
  onRemove: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var menuExpanded by remember { mutableStateOf(false) }

  Card(
    modifier =
      modifier
        .fillMaxWidth()
        .testTag("video_grid_card_${video.id}")
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onClick),
    shape = MaterialTheme.shapes.medium,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
      ),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
  ) {
    Column {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .aspectRatio(16f / 10f)
            .background(MaterialTheme.colorScheme.surface)
      ) {
        VideoThumbnailImage(video = video, modifier = Modifier.fillMaxSize())

        Box(
          modifier =
            Modifier.fillMaxSize()
              .background(
                Brush.verticalGradient(
                  colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                  startY = 60f,
                )
              )
        )

        // Top-left resolution / stream pill
        val badgeText =
          when {
            video.sourceType == VideoSourceType.NETWORK_STREAM -> "STREAM"
            else -> Formatters.formatResolutionBadge(video.width, video.height)
          }
        if (badgeText != null) {
          Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.68f),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
              if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
                Icon(
                  imageVector = Icons.Rounded.Sensors,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.tertiary,
                  modifier = Modifier.size(11.dp),
                )
              }
              Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
              )
            }
          }
        }

        // Top-right favorite quick toggle
        IconButton(
          onClick = onToggleFavorite,
          modifier =
            Modifier.align(Alignment.TopEnd)
              .minimumInteractiveComponentSize()
              .testTag("favorite_toggle_${video.id}"),
        ) {
          Box(
            modifier =
              Modifier.size(30.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                if (video.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
              contentDescription =
                if (video.isFavorite) "Remove from favorites" else "Add to favorites",
              tint = if (video.isFavorite) MaterialTheme.colorScheme.secondary else Color.White,
              modifier = Modifier.size(16.dp),
            )
          }
        }

        // Center subtle play emblem
        Box(
          modifier =
            Modifier.align(Alignment.Center)
              .size(40.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.45f))
              .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(24.dp),
          )
        }

        // Bottom-right duration badge
        if (video.durationMs > 0L) {
          Surface(
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.72f),
          ) {
            Text(
              text = Formatters.formatDuration(video.durationMs),
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }

        // Watch progress bar
        if (video.progressFraction > 0.02f) {
          LinearProgressIndicator(
            progress = { video.progressFraction },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
            color = MaterialTheme.colorScheme.secondary,
            trackColor = Color.White.copy(alpha = 0.25f),
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = video.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = "${video.folderName} • ${Formatters.formatFileSize(video.sizeBytes)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        Box {
          IconButton(
            onClick = { menuExpanded = true },
            modifier =
              Modifier.minimumInteractiveComponentSize().testTag("video_menu_${video.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.MoreVert,
              contentDescription = "Video options",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          VideoOverflowMenu(
            expanded = menuExpanded,
            onDismiss = { menuExpanded = false },
            onAddToPlaylist = onAddToPlaylist,
            onRename = onRename,
            onShowInfo = onShowInfo,
            onRemove = onRemove,
          )
        }
      }
    }
  }
}

@Composable
fun VideoListRow(
  video: VideoItem,
  onClick: () -> Unit,
  onToggleFavorite: () -> Unit,
  onAddToPlaylist: () -> Unit,
  onRename: () -> Unit,
  onShowInfo: () -> Unit,
  onRemove: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var menuExpanded by remember { mutableStateOf(false) }

  Card(
    modifier =
      modifier
        .fillMaxWidth()
        .testTag("video_list_row_${video.id}")
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onClick),
    shape = MaterialTheme.shapes.medium,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
      ),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier =
          Modifier.width(124.dp)
            .aspectRatio(16f / 10f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surface)
      ) {
        VideoThumbnailImage(video = video, modifier = Modifier.fillMaxSize())
        if (video.durationMs > 0L) {
          Surface(
            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp),
            shape = RoundedCornerShape(4.dp),
            color = Color.Black.copy(alpha = 0.74f),
          ) {
            Text(
              text = Formatters.formatDuration(video.durationMs),
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
          }
        }
        if (video.progressFraction > 0.02f) {
          LinearProgressIndicator(
            progress = { video.progressFraction },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
            color = MaterialTheme.colorScheme.secondary,
            trackColor = Color.White.copy(alpha = 0.25f),
          )
        }
      }

      Spacer(modifier = Modifier.width(12.dp))

      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = video.title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        val resBadge = Formatters.formatResolutionBadge(video.width, video.height)
        val meta =
          listOfNotNull(
            video.folderName,
            resBadge,
            Formatters.formatFileSize(video.sizeBytes),
          ).joinToString(" • ")
        Text(
          text = meta,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      IconButton(
        onClick = onToggleFavorite,
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Icon(
          imageVector =
            if (video.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
          contentDescription =
            if (video.isFavorite) "Remove from favorites" else "Add to favorites",
          tint =
            if (video.isFavorite) MaterialTheme.colorScheme.secondary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Box {
        IconButton(
          onClick = { menuExpanded = true },
          modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
          Icon(
            imageVector = Icons.Rounded.MoreVert,
            contentDescription = "Video options",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        VideoOverflowMenu(
          expanded = menuExpanded,
          onDismiss = { menuExpanded = false },
          onAddToPlaylist = onAddToPlaylist,
          onRename = onRename,
          onShowInfo = onShowInfo,
          onRemove = onRemove,
        )
      }
    }
  }
}

@Composable
private fun VideoThumbnailImage(video: VideoItem, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
    androidx.compose.foundation.Image(
      painter = painterResource(id = R.drawable.img_cinema_banner),
      contentDescription = "${video.title} stream thumbnail",
      contentScale = ContentScale.Crop,
      modifier = modifier,
    )
  } else {
    val memProfile = remember(context) { DeviceMemoryProfile.fromContext(context) }
    val request =
      remember(video.uri, memProfile.thumbnailMaxWidthPx, memProfile.thumbnailMaxHeightPx) {
        ImageRequest.Builder(context)
          .data(video.uri)
          .memoryCacheKey("${video.uri}_thumb_${memProfile.thumbnailMaxWidthPx}")
          .diskCacheKey("${video.uri}_thumb")
          .videoFrameMillis(1_500L)
          .size(memProfile.thumbnailMaxWidthPx, memProfile.thumbnailMaxHeightPx)
          .precision(Precision.INEXACT)
          .bitmapConfig(Bitmap.Config.RGB_565)
          .allowHardware(true)
          .crossfade(!memProfile.isLowRamTier)
          .build()
      }
    AsyncImage(
      model = request,
      contentDescription = "${video.title} thumbnail",
      placeholder = painterResource(id = R.drawable.img_cinema_banner),
      error = painterResource(id = R.drawable.img_cinema_banner),
      contentScale = ContentScale.Crop,
      modifier = modifier,
    )
  }
}

@Composable
private fun VideoOverflowMenu(
  expanded: Boolean,
  onDismiss: () -> Unit,
  onAddToPlaylist: () -> Unit,
  onRename: () -> Unit,
  onShowInfo: () -> Unit,
  onRemove: () -> Unit,
) {
  DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
    DropdownMenuItem(
      text = { Text("Add to playlist") },
      leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
      onClick = {
        onDismiss()
        onAddToPlaylist()
      },
    )
    DropdownMenuItem(
      text = { Text("Rename") },
      leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null) },
      onClick = {
        onDismiss()
        onRename()
      },
    )
    DropdownMenuItem(
      text = { Text("Video details") },
      leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
      onClick = {
        onDismiss()
        onShowInfo()
      },
    )
    DropdownMenuItem(
      text = { Text("Remove from library") },
      leadingIcon = {
        Icon(
          Icons.Outlined.DeleteOutline,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.error,
        )
      },
      onClick = {
        onDismiss()
        onRemove()
      },
    )
  }
}
