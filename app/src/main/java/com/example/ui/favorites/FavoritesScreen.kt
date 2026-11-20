package com.example.ui.favorites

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
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GridView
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.LibraryLayoutMode
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoSortOption
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraErrorState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.AuraSearchBar
import com.example.ui.components.ConfirmDeleteDialog
import com.example.ui.components.PlaylistPickerSheet
import com.example.ui.components.RenameVideoDialog
import com.example.ui.components.VideoGridCard
import com.example.ui.components.VideoInfoSheet
import com.example.ui.components.VideoListRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesScreen(
  onNavigateBack: () -> Unit,
  onBrowseAllVideos: () -> Unit,
  onOpenPlayer: (videoId: String, playlistId: Long?) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: FavoritesViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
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
              text = stringResource(R.string.screen_favorites),
              style = MaterialTheme.typography.headlineSmall,
            )
            if (uiState.favorites.isNotEmpty()) {
              Text(
                text = "${uiState.favorites.size} pinned videos",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("favorites_back_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          IconButton(
            onClick = viewModel::toggleLayoutMode,
            modifier = Modifier.minimumInteractiveComponentSize(),
          ) {
            Icon(
              imageVector =
                if (uiState.layoutMode == LibraryLayoutMode.GRID)
                  Icons.AutoMirrored.Rounded.ViewList
                else Icons.Rounded.GridView,
              contentDescription = "Switch layout",
            )
          }
          Box {
            IconButton(
              onClick = { showSortMenu = true },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort favorites")
            }
            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
              VideoSortOption.entries.forEach { option ->
                DropdownMenuItem(
                  text = { Text(option.label) },
                  onClick = {
                    viewModel.onSortSelected(option)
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
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      when {
        uiState.isLoading -> AuraLoadingState(label = "Loading favorites...")
        uiState.error != null ->
          AuraErrorState(
            message = uiState.error?.message ?: "Unable to load favorites.",
            onRetry = viewModel::retry,
          )
        uiState.favorites.isEmpty() && uiState.searchQuery.isBlank() -> {
          AuraEmptyState(
            icon = Icons.Rounded.FavoriteBorder,
            title = stringResource(R.string.empty_favorites_title),
            subtitle = stringResource(R.string.empty_favorites_subtitle),
            actionLabel = "Browse Videos",
            onAction = onBrowseAllVideos,
          )
        }
        else -> {
          AuraSearchBar(
            query = uiState.searchQuery,
            onQueryChange = viewModel::onSearchQueryChange,
            placeholder = "Search favorites...",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          )
          if (uiState.favorites.isEmpty()) {
            AuraEmptyState(
              icon = Icons.Rounded.FavoriteBorder,
              title = "No matching favorites",
              subtitle = "Try clearing your search filter.",
            )
          } else if (uiState.layoutMode == LibraryLayoutMode.GRID) {
            LazyVerticalGrid(
              columns = GridCells.Adaptive(minSize = 168.dp),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 32.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.fillMaxSize().testTag("favorites_grid"),
            ) {
              items(
                items = uiState.favorites,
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
          } else {
            LazyColumn(
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 32.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.fillMaxSize().testTag("favorites_list"),
            ) {
              items(
                items = uiState.favorites,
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
    }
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
      playlists = uiState.playlists,
      onDismiss = { videoForPlaylist = null },
      onSelectPlaylist = { viewModel.addVideoToPlaylist(it, target.id) },
      onCreateAndAdd = { viewModel.createPlaylistAndAddVideo(it, target.id) },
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
