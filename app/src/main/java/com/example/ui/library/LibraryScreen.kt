package com.example.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoFilter
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.media.MediaPermissionLevel
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraErrorState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.AuraSearchBar
import com.example.ui.components.ConfirmDeleteDialog
import com.example.ui.components.EmptyGalleryHero
import com.example.ui.components.ImportSourceSheet
import com.example.ui.components.MediaPermissionBanner
import com.example.ui.components.PlaylistPickerSheet
import com.example.ui.components.RenameVideoDialog
import com.example.ui.components.VideoGridCard
import com.example.ui.components.VideoInfoSheet
import com.example.ui.components.VideoListRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
  onOpenPlayer: (videoId: String, playlistId: Long?) -> Unit,
  onOpenNetworkStream: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: LibraryViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  var showSortMenu by remember { mutableStateOf(false) }
  var showImportSheet by remember { mutableStateOf(false) }
  var videoForInfo by remember { mutableStateOf<VideoItem?>(null) }
  var videoToRename by remember { mutableStateOf<VideoItem?>(null) }
  var videoForPlaylist by remember { mutableStateOf<VideoItem?>(null) }
  var videoToDelete by remember { mutableStateOf<VideoItem?>(null) }

  val gridState = rememberLazyGridState()
  val listState = rememberLazyListState()

  val shouldLoadMoreGrid by
    remember(uiState.hasMoreVideos, uiState.videos.size) {
      derivedStateOf {
        val total = gridState.layoutInfo.totalItemsCount
        val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        uiState.hasMoreVideos && total > 0 && lastVisible >= total - 6
      }
    }

  val shouldLoadMoreList by
    remember(uiState.hasMoreVideos, uiState.videos.size) {
      derivedStateOf {
        val total = listState.layoutInfo.totalItemsCount
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        uiState.hasMoreVideos && total > 0 && lastVisible >= total - 6
      }
    }

  LaunchedEffect(shouldLoadMoreGrid, shouldLoadMoreList) {
    if (shouldLoadMoreGrid || shouldLoadMoreList) {
      viewModel.loadNextPage()
    }
  }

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

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = stringResource(R.string.nav_videos),
              style = MaterialTheme.typography.headlineSmall,
            )
            if (uiState.totalLibraryCount > 0) {
              val countText =
                if (uiState.totalFilteredCount != uiState.totalLibraryCount) {
                  "${uiState.totalFilteredCount} of ${uiState.totalLibraryCount} videos"
                } else {
                  "${uiState.totalLibraryCount} videos"
                }
              Text(
                text = countText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        colors =
          TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
          ),
        actions = {
          IconButton(
            onClick = onOpenNetworkStream,
            modifier =
              Modifier.minimumInteractiveComponentSize().testTag("library_network_stream_button"),
          ) {
            Icon(imageVector = Icons.Rounded.RssFeed, contentDescription = "Open network stream")
          }

          IconButton(
            onClick = viewModel::onPermissionsChanged,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("library_rescan_button"),
          ) {
            Icon(imageVector = Icons.Rounded.Refresh, contentDescription = "Rescan videos")
          }

          IconButton(
            onClick = viewModel::toggleLayoutMode,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_layout_button"),
          ) {
            Icon(
              imageVector =
                if (uiState.layoutMode == LibraryLayoutMode.GRID)
                  Icons.AutoMirrored.Rounded.ViewList
                else Icons.Rounded.GridView,
              contentDescription = "Switch gallery layout",
            )
          }

          Box {
            IconButton(
              onClick = { showSortMenu = true },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("sort_menu_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.Sort,
                contentDescription = "Sort videos",
              )
            }
            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
              VideoSortOption.entries.forEach { option ->
                DropdownMenuItem(
                  text = {
                    Text(
                      text = option.label,
                      color =
                        if (uiState.sortOption == option) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                  },
                  onClick = {
                    viewModel.onSortOptionSelected(option)
                    showSortMenu = false
                  },
                )
              }
            }
          }
        },
      )
    },
    floatingActionButton = {
      if (uiState.totalLibraryCount > 0) {
        ExtendedFloatingActionButton(
          onClick = { showImportSheet = true },
          icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
          text = { Text(stringResource(R.string.action_import_videos)) },
          modifier = Modifier.testTag("import_videos_fab"),
        )
      }
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (uiState.isImporting || uiState.isSyncingMediaStore) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
      }

      if (uiState.permissionLevel != MediaPermissionLevel.FULL) {
        MediaPermissionBanner(
          permissionLevel = uiState.permissionLevel,
          onPermissionUpdated = viewModel::onPermissionsChanged,
          onPickManually = launchPhotoPicker,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
      }

      when {
        uiState.isLoading -> AuraLoadingState(label = "Loading your video catalog...")
        uiState.error != null ->
          AuraErrorState(
            message = uiState.error?.message ?: "Unable to load videos.",
            onRetry = viewModel::retry,
          )
        uiState.totalLibraryCount == 0 -> {
          Box(
            modifier = Modifier.fillMaxSize().padding(bottom = 24.dp),
            contentAlignment = Alignment.Center,
          ) {
            EmptyGalleryHero(
              onPickFromGallery = launchPhotoPicker,
              onBrowseFiles = launchSafPicker,
              onAddStreamUrl = onOpenNetworkStream,
            )
          }
        }
        else -> {
          AuraSearchBar(
            query = uiState.searchQuery,
            onQueryChange = viewModel::onSearchQueryChange,
            placeholder = "Search all videos...",
            modifier =
              Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("library_search_field"),
          )

          LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(VideoFilter.entries, key = { it.name }, contentType = { "filter_chip" }) { filter ->
              FilterChip(
                selected = uiState.selectedFilter == filter,
                onClick = { viewModel.onFilterSelected(filter) },
                label = { Text(filter.label) },
                modifier = Modifier.testTag("filter_chip_${filter.name}"),
              )
            }
          }

          if (uiState.videos.isEmpty()) {
            AuraEmptyState(
              icon = Icons.Rounded.VideoLibrary,
              title = "No matching videos",
              subtitle = "Try clearing your search or switching the active filter.",
            )
          } else {
            AnimatedContent(
              targetState = uiState.layoutMode,
              label = "video_layout_transition",
            ) { mode ->
              if (mode == LibraryLayoutMode.GRID) {
                LazyVerticalGrid(
                  state = gridState,
                  columns = GridCells.Adaptive(minSize = 168.dp),
                  contentPadding =
                    PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                  modifier = Modifier.fillMaxSize().testTag("library_video_grid"),
                ) {
                  items(
                    items = uiState.videos,
                    key = { it.id },
                    contentType = { "video_grid_card" },
                  ) { video ->
                    VideoGridCard(
                      video = video,
                      onClick = { onOpenPlayer(video.id, null) },
                      onToggleFavorite = { viewModel.toggleFavorite(video) },
                      onAddToPlaylist = { videoForPlaylist = video },
                      onRename = { videoToRename = video },
                      onShowInfo = { videoForInfo = video },
                      onRemove = { videoToDelete = video },
                    )
                  }
                  if (uiState.hasMoreVideos) {
                    item(
                      key = "load_more_grid_footer",
                      contentType = "load_more_footer",
                      span = { GridItemSpan(maxLineSpan) },
                    ) {
                      Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                      ) {
                        OutlinedButton(
                          onClick = viewModel::loadNextPage,
                          modifier = Modifier.testTag("library_load_more_button"),
                        ) {
                          val remaining = uiState.totalFilteredCount - uiState.videos.size
                          Text("Load More ($remaining remaining)")
                        }
                      }
                    }
                  }
                }
              } else {
                LazyColumn(
                  state = listState,
                  contentPadding =
                    PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                  verticalArrangement = Arrangement.spacedBy(10.dp),
                  modifier = Modifier.fillMaxSize().testTag("library_video_list"),
                ) {
                  items(
                    items = uiState.videos,
                    key = { it.id },
                    contentType = { "video_list_row" },
                  ) { video ->
                    VideoListRow(
                      video = video,
                      onClick = { onOpenPlayer(video.id, null) },
                      onToggleFavorite = { viewModel.toggleFavorite(video) },
                      onAddToPlaylist = { videoForPlaylist = video },
                      onRename = { videoToRename = video },
                      onShowInfo = { videoForInfo = video },
                      onRemove = { videoToDelete = video },
                    )
                  }
                  if (uiState.hasMoreVideos) {
                    item(key = "load_more_list_footer", contentType = "load_more_footer") {
                      Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                      ) {
                        OutlinedButton(
                          onClick = viewModel::loadNextPage,
                          modifier = Modifier.testTag("library_load_more_button"),
                        ) {
                          val remaining = uiState.totalFilteredCount - uiState.videos.size
                          Text("Load More ($remaining remaining)")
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

  videoForInfo?.let { infoVideo ->
    VideoInfoSheet(video = infoVideo, onDismiss = { videoForInfo = null })
  }

  videoToRename?.let { renameTarget ->
    RenameVideoDialog(
      initialTitle = renameTarget.title,
      onDismiss = { videoToRename = null },
      onConfirm = { newTitle ->
        viewModel.renameVideo(renameTarget.id, newTitle)
        videoToRename = null
      },
    )
  }

  videoForPlaylist?.let { targetVideo ->
    PlaylistPickerSheet(
      playlists = uiState.playlists,
      onDismiss = { videoForPlaylist = null },
      onSelectPlaylist = { playlistId ->
        viewModel.addVideoToPlaylist(playlistId, targetVideo.id)
      },
      onCreateAndAdd = { name -> viewModel.createPlaylistAndAddVideo(name, targetVideo.id) },
    )
  }

  videoToDelete?.let { target ->
    ConfirmDeleteDialog(
      title = "Remove Video from Library?",
      message = "\"${target.title}\" and its watch history will be removed from Aura Gellery.",
      confirmLabel = "Remove",
      onDismiss = { videoToDelete = null },
      onConfirm = { viewModel.removeVideo(target.id) },
    )
  }
}
