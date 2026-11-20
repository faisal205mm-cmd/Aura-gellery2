package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import coil.size.Precision
import com.example.R
import com.example.domain.model.VideoFolder
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.player.DeviceMemoryProfile
import com.example.ui.theme.AuraDarkSecondary
import com.example.ui.theme.AuraLightPrimary
import com.example.ui.theme.AuraLightSecondary
import com.example.utils.Formatters

@Composable
fun AuraBrandHeader(
  subtitle: String? = null,
  showPremiumBadge: Boolean = false,
  modifier: Modifier = Modifier,
  trailingContent: @Composable () -> Unit = {},
) {
  val isDark = MaterialTheme.colorScheme.background.red < 0.5f
  val brandTitleColor = if (isDark) Color(0xFFF5F6FA) else AuraLightSecondary
  val brandSubtitleColor = if (isDark) AuraDarkSecondary else AuraLightPrimary

  Column(modifier = modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.weight(1f),
      ) {
        Surface(
          modifier = Modifier.size(40.dp),
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.25.dp, brandSubtitleColor.copy(alpha = 0.7f)),
          color = Color(0xFF050608),
        ) {
          Image(
            painter = painterResource(id = R.drawable.ic_launcher_art),
            contentDescription = "Aura Gellery logo",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
        Column {
          Text(
            text = "AURA",
            style =
              MaterialTheme.typography.titleLarge.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
                letterSpacing = androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp),
              ),
            color = brandTitleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "GELLERY",
            style =
              MaterialTheme.typography.labelMedium.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                letterSpacing = androidx.compose.ui.unit.TextUnit(2.4f, androidx.compose.ui.unit.TextUnitType.Sp),
              ),
            color = brandSubtitleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (subtitle != null) {
            Text(
              text = subtitle,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
      trailingContent()
    }

    if (showPremiumBadge) {
      Spacer(modifier = Modifier.height(10.dp))
      Surface(
        shape = CircleShape,
        color = Color(0xFF121318),
        border =
          BorderStroke(
            width = 1.dp,
            color = if (isDark) AuraDarkSecondary.copy(alpha = 0.72f) else AuraLightPrimary.copy(alpha = 0.55f),
          ),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = androidx.compose.material.icons.Icons.Rounded.WorkspacePremium,
            contentDescription = null,
            tint = AuraDarkSecondary,
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = "Premium Player",
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFFF5F6FA),
          )
        }
      }
    }
  }
}

@Composable
fun AuraSearchBar(
  query: String,
  onQueryChange: (String) -> Unit,
  placeholder: String = "Search videos, folders, streams...",
  modifier: Modifier = Modifier,
) {
  OutlinedTextField(
    value = query,
    onValueChange = onQueryChange,
    placeholder = {
      Text(
        text = placeholder,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    },
    singleLine = true,
    leadingIcon = {
      Icon(
        imageVector = Icons.Rounded.Search,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    },
    trailingIcon = {
      if (query.isNotEmpty()) {
        IconButton(onClick = { onQueryChange("") }) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Clear search",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    shape = RoundedCornerShape(16.dp),
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
      ),
    modifier = modifier.fillMaxWidth(),
  )
}

@Composable
fun AuraSectionHeader(
  title: String,
  count: Int? = null,
  actionLabel: String? = null,
  onActionClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val isDark = MaterialTheme.colorScheme.background.red < 0.5f
  val actionGold = if (isDark) AuraDarkSecondary else AuraLightPrimary
  Row(
    modifier = modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
      )
      if (count != null && count > 0) {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
          Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
          )
        }
      }
    }
    if (actionLabel != null && onActionClick != null) {
      TextButton(
        onClick = onActionClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
      ) {
        Text(
          text = actionLabel,
          style = MaterialTheme.typography.labelLarge,
          color = actionGold,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
          contentDescription = null,
          tint = actionGold,
          modifier = Modifier.size(16.dp),
        )
      }
    }
  }
}

@Composable
fun VideoCarouselCard(
  video: VideoItem,
  onClick: () -> Unit,
  onToggleFavorite: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  Card(
    modifier =
      modifier
        .width(224.dp)
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onClick)
        .testTag("carousel_video_card_${video.id}"),
    shape = MaterialTheme.shapes.medium,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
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
        if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
          Image(
            painter = painterResource(id = R.drawable.img_cinema_banner),
            contentDescription = video.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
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
            contentDescription = video.title,
            placeholder = painterResource(id = R.drawable.img_cinema_banner),
            error = painterResource(id = R.drawable.img_cinema_banner),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }

        Box(
          modifier =
            Modifier.fillMaxSize()
              .background(
                Brush.verticalGradient(
                  listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                  startY = 40f,
                )
              )
        )

        val badge =
          if (video.sourceType == VideoSourceType.NETWORK_STREAM) "STREAM"
          else Formatters.formatResolutionBadge(video.width, video.height)
        if (badge != null) {
          Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.68f),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
              if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
                Icon(
                  imageVector = Icons.Rounded.Sensors,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.tertiary,
                  modifier = Modifier.size(10.dp),
                )
              }
              Text(text = badge, style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
          }
        }

        IconButton(
          onClick = onToggleFavorite,
          modifier = Modifier.align(Alignment.TopEnd).minimumInteractiveComponentSize(),
        ) {
          Box(
            modifier =
              Modifier.size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.52f)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                if (video.isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
              contentDescription = if (video.isFavorite) "Remove favorite" else "Favorite",
              tint = if (video.isFavorite) MaterialTheme.colorScheme.secondary else Color.White,
              modifier = Modifier.size(15.dp),
            )
          }
        }

        if (video.durationMs > 0L) {
          Surface(
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.75f),
          ) {
            Text(
              text = Formatters.formatDuration(video.durationMs),
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }

        if (video.progressFraction > 0.02f) {
          LinearProgressIndicator(
            progress = { video.progressFraction },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
            color = MaterialTheme.colorScheme.secondary,
            trackColor = Color.White.copy(alpha = 0.22f),
          )
        }
      }

      Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(
          text = video.title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text =
            listOfNotNull(
              video.folderName,
              video.lastPlayedAtMs?.let { Formatters.formatRelativeTime(it) },
            ).joinToString(" • "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
fun FolderGridCard(
  folder: VideoFolder,
  onClick: () -> Unit,
  onTogglePin: () -> Unit = {},
  onToggleHide: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  var menuExpanded by remember { mutableStateOf(false) }

  Card(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onClick)
        .testTag("folder_card_${folder.name}"),
    shape = MaterialTheme.shapes.medium,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
      ),
    border =
      BorderStroke(
        width = if (folder.isPinned) 1.5.dp else 1.dp,
        color =
          if (folder.isPinned) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
          else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
      ),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
  ) {
    Column {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .aspectRatio(16f / 10f)
            .background(MaterialTheme.colorScheme.surface)
      ) {
        val leadUri = folder.thumbnailUri
        if (leadUri != null && !folder.isStreamFolder) {
          val memProfile = remember(context) { DeviceMemoryProfile.fromContext(context) }
          val request =
            remember(leadUri, memProfile.thumbnailMaxWidthPx, memProfile.thumbnailMaxHeightPx) {
              ImageRequest.Builder(context)
                .data(leadUri)
                .memoryCacheKey("${leadUri}_thumb_${memProfile.thumbnailMaxWidthPx}")
                .diskCacheKey("${leadUri}_thumb")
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
            contentDescription = "${folder.name} folder thumbnail",
            placeholder = painterResource(id = R.drawable.img_cinema_banner),
            error = painterResource(id = R.drawable.img_cinema_banner),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          Image(
            painter = painterResource(id = R.drawable.img_cinema_banner),
            contentDescription = "${folder.name} folder thumbnail",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }

        Box(
          modifier =
            Modifier.fillMaxSize()
              .background(
                Brush.verticalGradient(
                  listOf(Color.Black.copy(alpha = 0.12f), Color.Black.copy(alpha = 0.72f))
                )
              )
        )

        Surface(
          modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
          shape = RoundedCornerShape(8.dp),
          color = Color.Black.copy(alpha = 0.68f),
        ) {
          Row(
            modifier = Modifier.padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = if (folder.isStreamFolder) Icons.Rounded.Sensors else Icons.Rounded.Folder,
              contentDescription = null,
              tint =
                if (folder.isStreamFolder) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.secondary,
              modifier = Modifier.size(16.dp),
            )
            if (folder.isPinned) {
              Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = "Pinned folder",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
              )
            }
            if (folder.isHidden) {
              Icon(
                imageVector = Icons.Rounded.VisibilityOff,
                contentDescription = "Hidden folder",
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp),
              )
            }
          }
        }

        Box(modifier = Modifier.align(Alignment.TopEnd)) {
          IconButton(
            onClick = { menuExpanded = true },
            modifier =
              Modifier.minimumInteractiveComponentSize()
                .testTag("folder_menu_${folder.name}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.MoreVert,
              contentDescription = "Folder options for ${folder.name}",
              tint = Color.White,
            )
          }
          DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
          ) {
            DropdownMenuItem(
              text = { Text(if (folder.isPinned) "Unpin folder" else "Pin to top") },
              leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null) },
              onClick = {
                menuExpanded = false
                onTogglePin()
              },
            )
            DropdownMenuItem(
              text = { Text(if (folder.isHidden) "Show folder" else "Hide folder") },
              leadingIcon = {
                Icon(
                  imageVector =
                    if (folder.isHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                  contentDescription = null,
                )
              },
              onClick = {
                menuExpanded = false
                onToggleHide()
              },
            )
          }
        }

        Surface(
          modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
          shape = RoundedCornerShape(6.dp),
          color = Color.Black.copy(alpha = 0.74f),
        ) {
          val countText =
            if (folder.videoCount == 1) "1 video" else "${folder.videoCount} videos"
          Text(
            text = countText,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
          )
        }
      }

      Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(
          text = folder.name,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        val sizePart =
          if (folder.totalSizeBytes > 0L) Formatters.formatFileSize(folder.totalSizeBytes)
          else if (folder.isStreamFolder) "Network Streams"
          else "Size unavailable"
        val durationPart =
          if (folder.totalDurationMs > 0L) Formatters.formatDuration(folder.totalDurationMs)
          else null
        Text(
          text = listOfNotNull(sizePart, durationPart).joinToString(" • "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
fun AuraLoadingState(
  label: String = "Loading your cinema library...",
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
fun AuraErrorState(
  message: String,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier.fillMaxSize().padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier.widthIn(max = 400.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        modifier = Modifier.size(64.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(32.dp),
          )
        }
      }
      Text(
        text = "Unable to Load Media",
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
      )
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      Button(onClick = onRetry, modifier = Modifier.height(48.dp)) { Text("Retry") }
    }
  }
}

@Composable
fun AuraEmptyState(
  icon: ImageVector,
  title: String,
  subtitle: String,
  actionLabel: String? = null,
  onAction: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier.fillMaxSize().padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier.widthIn(max = 420.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Surface(
        modifier = Modifier.size(72.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(34.dp),
          )
        }
      }
      Spacer(modifier = Modifier.height(16.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(8.dp))
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      if (actionLabel != null && onAction != null) {
        Spacer(modifier = Modifier.height(20.dp))
        Button(onClick = onAction, modifier = Modifier.height(48.dp)) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null)
          Spacer(modifier = Modifier.width(6.dp))
          Text(actionLabel)
        }
      }
    }
  }
}
