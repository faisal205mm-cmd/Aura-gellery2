package com.example.ui.playlists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.VideoItem
import com.example.ui.components.ConfirmDeleteDialog
import com.example.utils.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
  playlistId: Long,
  onNavigateBack: () -> Unit,
  onOpenPlayer: (videoId: String, playlistId: Long) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: PlaylistsViewModel = hiltViewModel(),
) {
  val playlist by
    remember(playlistId) { viewModel.observePlaylist(playlistId) }
      .collectAsStateWithLifecycle(initialValue = null)
  val libraryVideos by viewModel.allVideos.collectAsStateWithLifecycle()
  var showAddVideosSheet by remember { mutableStateOf(false) }
  var videoToRemoveFromPlaylist by remember { mutableStateOf<VideoItem?>(null) }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = playlist?.name ?: "Playlist",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("playlist_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = "Back",
            )
          }
        },
      )
    },
    floatingActionButton = {
      FloatingActionButton(
        onClick = { showAddVideosSheet = true },
        modifier = Modifier.testTag("add_to_playlist_fab"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = "Add videos to playlist")
      }
    },
  ) { innerPadding ->
    val currentPlaylist = playlist
    if (currentPlaylist == null) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
        contentAlignment = Alignment.Center,
      ) {
        Text("Loading playlist...", style = MaterialTheme.typography.bodyLarge)
      }
    } else if (currentPlaylist.videos.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text("No videos in this playlist yet", style = MaterialTheme.typography.titleLarge)
          Spacer(modifier = Modifier.height(8.dp))
          Text(
            text = "Tap + to add videos from your Aura Gellery library.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      LazyColumn(
        contentPadding =
          PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = innerPadding.calculateTopPadding() + 8.dp,
            bottom = 96.dp,
          ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        item(key = "playlist_header") {
          Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(16.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "${currentPlaylist.videoCount} videos • ${Formatters.formatDuration(currentPlaylist.totalDurationMs)}",
                  style = MaterialTheme.typography.labelLarge,
                  color = MaterialTheme.colorScheme.primary,
                )
                if (currentPlaylist.description.isNotBlank()) {
                  Spacer(modifier = Modifier.height(4.dp))
                  Text(
                    text = currentPlaylist.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
              Spacer(modifier = Modifier.width(12.dp))
              Button(
                onClick = {
                  currentPlaylist.videos.firstOrNull()?.let { first ->
                    onOpenPlayer(first.id, currentPlaylist.id)
                  }
                },
                modifier = Modifier.height(48.dp).testTag("play_all_button"),
              ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Play All")
              }
            }
          }
        }

        items(currentPlaylist.videos, key = { it.id }) { video ->
          Surface(
            shape = MaterialTheme.shapes.medium,
            tonalElevation = 1.dp,
            modifier =
              Modifier.fillMaxWidth().clickable { onOpenPlayer(video.id, currentPlaylist.id) },
          ) {
            ListItem(
              headlineContent = {
                Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
              },
              supportingContent = {
                Text(
                  "${Formatters.formatDuration(video.durationMs)} • ${video.folderName}",
                  style = MaterialTheme.typography.bodySmall,
                )
              },
              trailingContent = {
                IconButton(
                  onClick = { videoToRemoveFromPlaylist = video },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Remove from playlist",
                  )
                }
              },
            )
          }
        }
      }
    }
  }

  if (showAddVideosSheet) {
    val existingIds = playlist?.videos?.map { it.id }?.toSet().orEmpty()
    val candidates = libraryVideos.filter { it.id !in existingIds }
    ModalBottomSheet(onDismissRequest = { showAddVideosSheet = false }) {
      Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
          text = "Add Library Videos",
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        if (candidates.isEmpty()) {
          Text(
            text = "All imported library videos are already in this playlist.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
          )
        } else {
          LazyColumn {
            items(candidates, key = { it.id }) { video ->
              ListItem(
                headlineContent = { Text(video.title) },
                supportingContent = { Text(Formatters.formatDuration(video.durationMs)) },
                trailingContent = { Icon(Icons.Rounded.Add, contentDescription = null) },
                modifier =
                  Modifier.clickable {
                    viewModel.addVideoToPlaylist(playlistId, video.id)
                    showAddVideosSheet = false
                  },
              )
            }
          }
        }
      }
    }
  }

  videoToRemoveFromPlaylist?.let { target ->
    ConfirmDeleteDialog(
      title = "Remove from Playlist?",
      message = "Remove \"${target.title}\" from \"${playlist?.name ?: "this playlist"}\"?",
      confirmLabel = "Remove",
      onDismiss = { videoToRemoveFromPlaylist = null },
      onConfirm = { viewModel.removeVideoFromPlaylist(playlistId, target.id) },
    )
  }
}
