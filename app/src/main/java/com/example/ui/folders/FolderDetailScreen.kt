package com.example.ui.folders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.ConfirmDeleteDialog
import com.example.ui.components.PlaylistPickerSheet
import com.example.ui.components.RenameVideoDialog
import com.example.ui.components.VideoGridCard
import com.example.ui.components.VideoInfoSheet
import com.example.ui.components.VideoListRow
import com.example.utils.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderDetailScreen(
  folderName: String,
  onNavigateBack: () -> Unit,
  onOpenPlayer: (videoId: String, playlistId: Long?) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: FoldersViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val playlists by viewModel.playlists.collectAsStateWithLifecycle()
  val folder =
    remember(uiState.allFoldersUnfiltered, folderName) {
      uiState.allFoldersUnfiltered.firstOrNull { it.name == folderName }
    }
  val effectiveLayoutMode = folder?.layoutModeOverride ?: uiState.layoutMode
  val effectiveSortOption = folder?.sortOptionOverride ?: uiState.defaultSortOption

  var showSortMenu by remember { mutableStateOf(false) }
  var videoForInfo by remember { mutableStateOf<VideoItem?>(null) }
  var videoToRename by remember { mutableStateOf<VideoItem?>(null) }
  var videoForPlaylist by remember { mutableStateOf<VideoItem?>(null) }
  var videoToDelete by remember { mutableStateOf<VideoItem?>(null) }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = folderName,
              style = MaterialTheme.typography.titleLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            if (folder != null) {
              val sizeText =
                if (folder.totalSizeBytes > 0L) Formatters.formatFileSize(folder.totalSizeBytes)
                else null
              val subtitle =
                listOfNotNull("${folder.videoCount} videos", sizeText).joinToString(" • ")
              Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("folder_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = "Back to folders",
            )
          }
        },
        actions = {
          if (folder != null) {
            IconButton(
              onClick = { viewModel.toggleFolderPinned(folderName, folder.isPinned) },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("folder_pin_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = if (folder.isPinned) "Unpin folder" else "Pin folder",
                tint =
                  if (folder.isPinned) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          IconButton(
            onClick = { viewModel.toggleFolderLayoutMode(folderName, effectiveLayoutMode) },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("folder_layout_button"),
          ) {
            Icon(
              imageVector =
                if (effectiveLayoutMode == LibraryLayoutMode.GRID)
                  Icons.AutoMirrored.Rounded.ViewList
                else Icons.Rounded.GridView,
              contentDescription = "Switch folder layout",
            )
          }
          Box {
            IconButton(
              onClick = { showSortMenu = true },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("folder_sort_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.Sort,
                contentDescription = "Sort folder videos",
              )
            }
            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
              VideoSortOption.entries.forEach { option ->
                DropdownMenuItem(
                  text = {
                    Text(
                      text = option.label,
                      color =
                        if (effectiveSortOption == option) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                  },
                  onClick = {
                    viewModel.setFolderSortOption(folderName, option)
                    showSortMenu = false
                  },
                )
              }
            }
          }
        },
        colors =
          TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
          ),
      )
    },
  ) { innerPadding ->
    when {
      uiState.isLoading -> AuraLoadingState(modifier = Modifier.padding(innerPadding))
      folder == null || folder.videos.isEmpty() ->
        AuraEmptyState(
          icon = Icons.Rounded.FolderOpen,
          title = "Folder is empty",
          subtitle = "No videos are currently stored under this folder.",
          modifier = Modifier.padding(innerPadding),
        )
      effectiveLayoutMode == LibraryLayoutMode.GRID -> {
        LazyVerticalGrid(
          columns = GridCells.Adaptive(minSize = 168.dp),
          contentPadding =
            PaddingValues(
              start = 16.dp,
              end = 16.dp,
              top = innerPadding.calculateTopPadding() + 8.dp,
              bottom = 32.dp,
            ),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          items(
            items = folder.videos,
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
        }
      }
      else -> {
        LazyColumn(
          contentPadding =
            PaddingValues(
              start = 16.dp,
              end = 16.dp,
              top = innerPadding.calculateTopPadding() + 8.dp,
              bottom = 32.dp,
            ),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          items(
            items = folder.videos,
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
        }
      }
    }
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

  videoForInfo?.let { VideoInfoSheet(video = it, onDismiss = { videoForInfo = null }) }
  videoToRename?.let { target ->
    RenameVideoDialog(
      initialTitle = target.title,
      onDismiss = { videoToRename = null },
      onConfirm = { newTitle ->
        viewModel.renameVideo(target.id, newTitle)
        videoToRename = null
      },
    )
  }
  videoForPlaylist?.let { target ->
    PlaylistPickerSheet(
      playlists = playlists,
      onDismiss = { videoForPlaylist = null },
      onSelectPlaylist = { viewModel.addVideoToPlaylist(it, target.id) },
      onCreateAndAdd = { viewModel.createPlaylistAndAddVideo(it, target.id) },
    )
  }
}
