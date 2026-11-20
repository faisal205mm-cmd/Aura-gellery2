package com.example.ui.home

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import coil.size.Precision
import com.example.R
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSourceType
import com.example.media.MediaPermissionLevel
import com.example.player.DeviceMemoryProfile
import com.example.ui.components.AuraBrandHeader
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraErrorState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.AuraSearchBar
import com.example.ui.components.AuraSectionHeader
import com.example.ui.components.EmptyGalleryHero
import com.example.ui.components.ImportSourceSheet
import com.example.ui.components.MediaPermissionBanner
import com.example.ui.components.VideoCarouselCard
import com.example.ui.theme.AuraDarkSecondary
import com.example.ui.theme.AuraGoldWarmHighlight
import com.example.ui.theme.AuraGoldWarmTint
import com.example.ui.theme.AuraLightPrimary
import com.example.ui.theme.AuraLightSecondary
import com.example.utils.Formatters

@Composable
fun HomeScreen(
  onOpenPlayer: (videoId: String, playlistId: Long?) -> Unit,
  onOpenAllVideos: () -> Unit,
  onOpenFavorites: () -> Unit,
  onOpenHistory: () -> Unit,
  onOpenPlaylists: () -> Unit,
  onOpenNetworkStream: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: HomeViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var showImportSheet by remember { mutableStateOf(false) }

  val photoPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(),
      onResult = { uris -> viewModel.importVideos(uris, persistPermission = false) },
    )

  val safLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.OpenMultipleDocuments(),
      onResult = { uris -> viewModel.importVideos(uris, persistPermission = true) },
    )

  val launchPhotoPicker = {
    photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
  }
  val launchSafPicker = { safLauncher.launch(arrayOf("video/*")) }

  val isDarkTheme = MaterialTheme.colorScheme.background.red < 0.5f
  val topAmbientGlow =
    if (isDarkTheme) AuraDarkSecondary.copy(alpha = 0.08f)
    else AuraGoldWarmTint.copy(alpha = 0.72f)

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(
            Brush.verticalGradient(
              colors = listOf(topAmbientGlow, MaterialTheme.colorScheme.background),
              endY = 480f,
            )
          )
    ) {
      Column(
        modifier =
          Modifier.fillMaxSize()
            .statusBarsPadding()
            .padding(bottom = innerPadding.calculateBottomPadding())
      ) {
        if (uiState.isImporting || uiState.isSyncingMediaStore) {
          LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = if (isDarkTheme) AuraDarkSecondary else AuraLightPrimary,
          )
        }

        when {
          uiState.isLoading -> {
            AuraLoadingState(modifier = Modifier.fillMaxSize())
          }
          uiState.error != null -> {
            AuraErrorState(
              message = uiState.error?.message ?: "Failed to load home library.",
              onRetry = viewModel::retry,
            )
          }
          else -> {
            LazyColumn(
              contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
              verticalArrangement = Arrangement.spacedBy(20.dp),
              modifier = Modifier.fillMaxSize().testTag("home_feed_list"),
            ) {
              item(key = "home_brand_header") {
                AuraBrandHeader(
                  subtitle =
                    if (uiState.totalVideoCount > 0) "${uiState.totalVideoCount} cinema items"
                    else "Personal Cinema Hub",
                  showPremiumBadge = true,
                  modifier = Modifier.padding(horizontal = 20.dp),
                  trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                      FilledTonalIconButton(
                        onClick = { showImportSheet = true },
                        colors =
                          IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor =
                              if (isDarkTheme) MaterialTheme.colorScheme.surfaceVariant
                              else AuraGoldWarmTint,
                            contentColor =
                              if (isDarkTheme) AuraDarkSecondary else AuraLightSecondary,
                          ),
                        modifier =
                          Modifier.minimumInteractiveComponentSize().testTag("home_import_button"),
                      ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Import videos")
                      }
                    }
                  },
                )
              }

            if (uiState.permissionLevel != MediaPermissionLevel.FULL) {
              item(key = "home_permission_banner") {
                MediaPermissionBanner(
                  permissionLevel = uiState.permissionLevel,
                  onPermissionUpdated = viewModel::onPermissionsChanged,
                  onPickManually = launchPhotoPicker,
                  modifier = Modifier.padding(horizontal = 20.dp),
                )
              }
            }

            if (uiState.totalVideoCount == 0) {
              item(key = "home_empty_hero") {
                Box(
                  modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                  contentAlignment = Alignment.Center,
                ) {
                  EmptyGalleryHero(
                    onPickFromGallery = launchPhotoPicker,
                    onBrowseFiles = launchSafPicker,
                    onAddStreamUrl = onOpenNetworkStream,
                  )
                }
              }
            } else {
              item(key = "home_search_and_shortcuts") {
                Column(
                  modifier = Modifier.padding(horizontal = 20.dp),
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  AuraSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = viewModel::onSearchQueryChange,
                    modifier = Modifier.testTag("home_search_bar"),
                  )
                  LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(key = "shortcut_favorites") {
                      AssistChip(
                        onClick = onOpenFavorites,
                        label = { Text("Favorites (${uiState.favoriteVideos.size})") },
                        leadingIcon = {
                          Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp),
                          )
                        },
                        colors =
                          AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                          ),
                        modifier = Modifier.testTag("home_favorites_chip"),
                      )
                    }
                    item(key = "shortcut_history") {
                      AssistChip(
                        onClick = onOpenHistory,
                        label = { Text("History (${uiState.recentlyPlayed.size})") },
                        leadingIcon = {
                          Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                          )
                        },
                        colors =
                          AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                          ),
                        modifier = Modifier.testTag("home_history_chip"),
                      )
                    }
                    item(key = "shortcut_playlists") {
                      AssistChip(
                        onClick = onOpenPlaylists,
                        label = { Text("Playlists") },
                        leadingIcon = {
                          Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp),
                          )
                        },
                        colors =
                          AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                          ),
                        modifier = Modifier.testTag("home_playlists_chip"),
                      )
                    }
                    item(key = "shortcut_network_stream") {
                      AssistChip(
                        onClick = onOpenNetworkStream,
                        label = { Text("Network Stream") },
                        leadingIcon = {
                          Icon(
                            imageVector = Icons.Rounded.RssFeed,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp),
                          )
                        },
                        colors =
                          AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                          ),
                        modifier = Modifier.testTag("home_stream_chip"),
                      )
                    }
                  }
                }
              }

              if (uiState.searchQuery.isNotBlank()) {
                if (uiState.searchResults.isEmpty()) {
                  item(key = "home_search_empty") {
                    AuraEmptyState(
                      icon = Icons.Rounded.SearchOff,
                      title = "No videos match \"${uiState.searchQuery}\"",
                      subtitle = "Try another title, folder name, or browse all videos.",
                      actionLabel = "All Videos",
                      onAction = onOpenAllVideos,
                    )
                  }
                } else {
                  item(key = "home_search_results_header") {
                    AuraSectionHeader(
                      title = "Search Results",
                      count = uiState.searchResults.size,
                      modifier = Modifier.padding(horizontal = 20.dp),
                    )
                  }
                  item(key = "home_search_results_row") {
                    LazyRow(
                      contentPadding = PaddingValues(horizontal = 20.dp),
                      horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                      items(
                        items = uiState.searchResults,
                        key = { it.id },
                        contentType = { "carousel_video" },
                      ) { video ->
                        VideoCarouselCard(
                          video = video,
                          onClick = { onOpenPlayer(video.id, null) },
                          onToggleFavorite = { viewModel.toggleFavorite(video) },
                        )
                      }
                    }
                  }
                }
              } else {
                uiState.continueWatching?.let { resumeVideo ->
                  item(key = "home_continue_watching") {
                    Column(
                      modifier = Modifier.padding(horizontal = 20.dp),
                      verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                      AuraSectionHeader(title = "Continue Watching")
                      ContinueWatchingHeroCard(
                        video = resumeVideo,
                        onClick = { onOpenPlayer(resumeVideo.id, null) },
                      )
                    }
                  }
                }

                if (uiState.recentlyPlayed.isNotEmpty()) {
                  item(key = "home_recently_played") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                      AuraSectionHeader(
                        title = "Recently Played",
                        count = uiState.recentlyPlayed.size,
                        actionLabel = "History",
                        onActionClick = onOpenHistory,
                        modifier = Modifier.padding(horizontal = 20.dp),
                      )
                      LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                      ) {
                        items(
                          items = uiState.recentlyPlayed,
                          key = { "recent_${it.id}" },
                          contentType = { "carousel_video" },
                        ) { video ->
                          VideoCarouselCard(
                            video = video,
                            onClick = { onOpenPlayer(video.id, null) },
                            onToggleFavorite = { viewModel.toggleFavorite(video) },
                          )
                        }
                      }
                    }
                  }
                }

                item(key = "home_recently_added") {
                  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AuraSectionHeader(
                      title = "Recently Added",
                      count = uiState.totalVideoCount,
                      actionLabel = "See all",
                      onActionClick = onOpenAllVideos,
                      modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    LazyRow(
                      contentPadding = PaddingValues(horizontal = 20.dp),
                      horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                      items(
                        items = uiState.recentlyAdded,
                        key = { "added_${it.id}" },
                        contentType = { "carousel_video" },
                      ) { video ->
                        VideoCarouselCard(
                          video = video,
                          onClick = { onOpenPlayer(video.id, null) },
                          onToggleFavorite = { viewModel.toggleFavorite(video) },
                        )
                      }
                    }
                  }
                }

                if (uiState.favoriteVideos.isNotEmpty()) {
                  item(key = "home_favorites") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                      AuraSectionHeader(
                        title = "Favorite Videos",
                        count = uiState.favoriteVideos.size,
                        actionLabel = "Favorites",
                        onActionClick = onOpenFavorites,
                        modifier = Modifier.padding(horizontal = 20.dp),
                      )
                      LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                      ) {
                        items(
                          items = uiState.favoriteVideos,
                          key = { "fav_${it.id}" },
                          contentType = { "carousel_video" },
                        ) { video ->
                          VideoCarouselCard(
                            video = video,
                            onClick = { onOpenPlayer(video.id, null) },
                            onToggleFavorite = { viewModel.toggleFavorite(video) },
                          )
                        }
                      }
                    }
                  }
                }

                item(key = "home_quick_bento_tiles") {
                  Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                  ) {
                    HomeQuickBentoCard(
                      title = "All Videos",
                      subtitle = "${uiState.totalVideoCount} items",
                      icon = Icons.Rounded.VideoLibrary,
                      isGoldHighlighted = true,
                      isDarkTheme = isDarkTheme,
                      onClick = onOpenAllVideos,
                      modifier = Modifier.weight(1f).testTag("home_bento_all_videos"),
                    )
                    HomeQuickBentoCard(
                      title = "Favorites",
                      subtitle = "${uiState.favoriteVideos.size} items",
                      icon = Icons.Rounded.Favorite,
                      isGoldHighlighted = false,
                      isDarkTheme = isDarkTheme,
                      onClick = onOpenFavorites,
                      modifier = Modifier.weight(1f).testTag("home_bento_favorites"),
                    )
                  }
                }
              }
            }
          }
        }
      }
      }
    }
  }

  if (showImportSheet) {
    ImportSourceSheet(
      onDismiss = { showImportSheet = false },
      onPickFromGallery = launchPhotoPicker,
      onBrowseFiles = launchSafPicker,
      onAddStreamUrl = onOpenNetworkStream,
    )
  }
}

@Composable
private fun HomeQuickBentoCard(
  title: String,
  subtitle: String,
  icon: ImageVector,
  isGoldHighlighted: Boolean,
  isDarkTheme: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val containerBrush =
    when {
      isDarkTheme ->
        Brush.verticalGradient(
          listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surface)
        )
      isGoldHighlighted -> Brush.verticalGradient(listOf(AuraGoldWarmTint, AuraGoldWarmHighlight))
      else ->
        Brush.verticalGradient(
          listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
        )
    }
  val iconColor =
    when {
      isDarkTheme -> AuraDarkSecondary
      isGoldHighlighted -> AuraLightPrimary
      else -> AuraLightSecondary
    }
  val subtitleColor =
    when {
      !isDarkTheme && isGoldHighlighted -> AuraLightPrimary
      !isDarkTheme && !isGoldHighlighted -> AuraLightSecondary
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val borderColor =
    if (isDarkTheme) MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    else if (isGoldHighlighted) AuraLightPrimary.copy(alpha = 0.28f)
    else MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)

  Card(
    modifier = modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick),
    shape = MaterialTheme.shapes.medium,
    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
    border = BorderStroke(1.dp, borderColor),
    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().background(containerBrush).padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        modifier = Modifier.size(40.dp),
        shape = CircleShape,
        color = iconColor.copy(alpha = if (isDarkTheme) 0.16f else 0.14f),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(22.dp),
          )
        }
      }
      Column {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.labelSmall,
          color = subtitleColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun ContinueWatchingHeroCard(
  video: VideoItem,
  onClick: () -> Unit,
) {
  val context = LocalContext.current
  Card(
    modifier =
      Modifier.fillMaxWidth()
        .clip(MaterialTheme.shapes.large)
        .clickable(onClick = onClick)
        .testTag("home_continue_watching_card"),
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
  ) {
    Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
      if (video.sourceType == VideoSourceType.NETWORK_STREAM) {
        Image(
          painter = painterResource(id = R.drawable.img_cinema_banner),
          contentDescription = video.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        val memProfile = remember(context) { DeviceMemoryProfile.fromContext(context) }
        val maxHeroW = if (memProfile.isLowRamTier) 480 else 640
        val maxHeroH = if (memProfile.isLowRamTier) 270 else 360
        val request =
          remember(video.uri, maxHeroW, maxHeroH) {
            ImageRequest.Builder(context)
              .data(video.uri)
              .videoFrameMillis(video.lastPlayedPositionMs.coerceAtLeast(1_500L))
              .size(maxHeroW, maxHeroH)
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
                listOf(
                  Color.Black.copy(alpha = 0.1f),
                  Color.Black.copy(alpha = 0.45f),
                  Color.Black.copy(alpha = 0.9f),
                )
              )
            )
      )

      Row(
        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = video.folderName.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = video.title,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(modifier = Modifier.height(4.dp))
          val pos = Formatters.formatDuration(video.lastPlayedPositionMs)
          val dur = Formatters.formatDuration(video.durationMs)
          Text(
            text = if (video.durationMs > 0L) "$pos / $dur watched" else "Resume stream",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.78f),
          )
        }

        Spacer(modifier = Modifier.width(12.dp))

        val isDarkHero = MaterialTheme.colorScheme.background.red < 0.5f
        val heroGold = if (isDarkHero) AuraDarkSecondary else AuraLightPrimary
        Surface(
          shape = CircleShape,
          color = Color.Black.copy(alpha = 0.65f),
          border = BorderStroke(1.5.dp, heroGold),
          modifier = Modifier.size(48.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = "Resume playback",
              tint = Color.White,
              modifier = Modifier.size(28.dp),
            )
          }
        }
      }

      if (video.progressFraction > 0.01f) {
        val isDarkProgress = MaterialTheme.colorScheme.background.red < 0.5f
        LinearProgressIndicator(
          progress = { video.progressFraction },
          modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp),
          color = if (isDarkProgress) AuraDarkSecondary else AuraLightPrimary,
          trackColor = Color.White.copy(alpha = 0.2f),
        )
      }
    }
  }
}
