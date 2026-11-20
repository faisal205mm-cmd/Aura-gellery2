package com.example.ui.history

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import com.example.player.DeviceMemoryProfile
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraErrorState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.AuraSearchBar
import com.example.ui.components.ConfirmDeleteDialog
import com.example.utils.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
  onNavigateBack: () -> Unit,
  onBrowseAllVideos: () -> Unit,
  onOpenPlayer: (videoId: String, playlistId: Long?) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: HistoryViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var showClearDialog by remember { mutableStateOf(false) }
  var historyItemToRemove by remember { mutableStateOf<VideoItem?>(null) }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = stringResource(R.string.screen_history),
              style = MaterialTheme.typography.headlineSmall,
            )
            if (uiState.historyItems.isNotEmpty()) {
              Text(
                text = "${uiState.historyItems.size} watched videos",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("history_back_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          if (uiState.historyItems.isNotEmpty()) {
            IconButton(
              onClick = { showClearDialog = true },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("clear_all_history_button"),
            ) {
              Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear all history")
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
        uiState.isLoading -> AuraLoadingState(label = "Loading watch history...")
        uiState.error != null ->
          AuraErrorState(
            message = uiState.error?.message ?: "Unable to load watch history.",
            onRetry = viewModel::retry,
          )
        uiState.historyItems.isEmpty() && uiState.searchQuery.isBlank() -> {
          AuraEmptyState(
            icon = Icons.Rounded.History,
            title = stringResource(R.string.empty_history_title),
            subtitle = stringResource(R.string.empty_history_subtitle),
            actionLabel = "Browse Videos",
            onAction = onBrowseAllVideos,
          )
        }
        else -> {
          AuraSearchBar(
            query = uiState.searchQuery,
            onQueryChange = viewModel::onSearchQueryChange,
            placeholder = "Search watch history...",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          )
          if (uiState.historyItems.isEmpty()) {
            AuraEmptyState(
              icon = Icons.Rounded.History,
              title = "No matching history",
              subtitle = "Try clearing your search filter.",
            )
          } else {
            LazyColumn(
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 32.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.fillMaxSize().testTag("history_list"),
            ) {
              items(
                items = uiState.historyItems,
                key = { it.id },
                contentType = { "history_row" },
              ) { video ->
                HistoryRowCard(
                  video = video,
                  onClick = { onOpenPlayer(video.id, null) },
                  onRemoveFromHistory = { historyItemToRemove = video },
                )
              }
            }
          }
        }
      }
    }
  }

  if (showClearDialog) {
    AlertDialog(
      onDismissRequest = { showClearDialog = false },
      title = { Text("Clear Watch History?") },
      text = { Text("Remove all watch timestamps and resume positions from History.") },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.clearAllHistory()
            showClearDialog = false
          }
        ) {
          Text("Clear All")
        }
      },
      dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } },
    )
  }

  historyItemToRemove?.let { target ->
    ConfirmDeleteDialog(
      title = "Remove from History?",
      message = "Clear saved watch timestamp and resume progress for \"${target.title}\"?",
      confirmLabel = "Remove",
      onDismiss = { historyItemToRemove = null },
      onConfirm = { viewModel.removeFromHistory(target.id) },
    )
  }
}

@Composable
private fun HistoryRowCard(
  video: VideoItem,
  onClick: () -> Unit,
  onRemoveFromHistory: () -> Unit,
) {
  val context = LocalContext.current
  Card(
    modifier =
      Modifier.fillMaxWidth()
        .clip(MaterialTheme.shapes.medium)
        .clickable(onClick = onClick)
        .testTag("history_item_${video.id}"),
    shape = MaterialTheme.shapes.medium,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
      ),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier =
          Modifier.width(128.dp)
            .aspectRatio(16f / 10f)
            .clip(MaterialTheme.shapes.small)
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
                .videoFrameMillis(video.lastPlayedPositionMs.coerceAtLeast(1_500L))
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

        if (video.durationMs > 0L) {
          Surface(
            modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp),
            shape = RoundedCornerShape(4.dp),
            color = Color.Black.copy(alpha = 0.75f),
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
            trackColor = Color.White.copy(alpha = 0.22f),
          )
        }
      }

      Spacer(modifier = Modifier.width(12.dp))

      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = video.title,
          style = MaterialTheme.typography.titleSmall,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        val watchedLabel =
          video.lastPlayedAtMs?.let { "Watched ${Formatters.formatRelativeTime(it)}" }
            ?: video.folderName
        Text(
          text = watchedLabel,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.secondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        val resumeLabel =
          if (video.durationMs > 0L) {
            "${Formatters.formatDuration(video.lastPlayedPositionMs)} / ${Formatters.formatDuration(video.durationMs)}"
          } else {
            video.folderName
          }
        Text(
          text = resumeLabel,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      IconButton(
        onClick = onRemoveFromHistory,
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = "Remove from history",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}
