package com.example.ui.folders

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import com.example.media.MediaPermissionLevel
import com.example.ui.components.AddStreamUrlDialog
import com.example.ui.components.AuraEmptyState
import com.example.ui.components.AuraErrorState
import com.example.ui.components.AuraLoadingState
import com.example.ui.components.AuraSearchBar
import com.example.ui.components.ConfirmDeleteDialog
import com.example.ui.components.FolderGridCard
import com.example.ui.components.ImportSourceSheet
import com.example.ui.components.MediaPermissionBanner

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersScreen(
  onOpenFolder: (String) -> Unit,
  onOpenPlaylists: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: FoldersViewModel = hiltViewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var showImportSheet by remember { mutableStateOf(false) }
  var showStreamDialog by remember { mutableStateOf(false) }
  var folderToHide by remember { mutableStateOf<String?>(null) }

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

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = stringResource(R.string.nav_folders),
              style = MaterialTheme.typography.headlineSmall,
            )
            if (uiState.folders.isNotEmpty() || uiState.hiddenFolderCount > 0) {
              val hiddenSuffix =
                if (uiState.hiddenFolderCount > 0) " (${uiState.hiddenFolderCount} hidden)" else ""
              Text(
                text = "${uiState.folders.size} collections$hiddenSuffix",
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
          if (uiState.hiddenFolderCount > 0) {
            IconButton(
              onClick = viewModel::toggleShowHiddenFolders,
              modifier =
                Modifier.minimumInteractiveComponentSize().testTag("toggle_hidden_folders_button"),
            ) {
              Icon(
                imageVector =
                  if (uiState.showHiddenFolders) Icons.Rounded.Visibility
                  else Icons.Rounded.VisibilityOff,
                contentDescription =
                  if (uiState.showHiddenFolders) "Hide hidden folders" else "Show hidden folders",
              )
            }
          }
          IconButton(
            onClick = viewModel::onPermissionsChanged,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("folders_rescan_button"),
          ) {
            Icon(imageVector = Icons.Rounded.Refresh, contentDescription = "Rescan folders")
          }
          IconButton(
            onClick = onOpenPlaylists,
            modifier =
              Modifier.minimumInteractiveComponentSize().testTag("folders_playlists_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
              contentDescription = "Open playlists",
            )
          }
        },
      )
    },
    floatingActionButton = {
      ExtendedFloatingActionButton(
        onClick = { showImportSheet = true },
        icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
        text = { Text(stringResource(R.string.action_import_videos)) },
        modifier = Modifier.testTag("folders_import_fab"),
      )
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
          onPickManually = {
            photoPickerLauncher.launch(
              PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
          },
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
      }

      when {
        uiState.isLoading -> AuraLoadingState(label = "Scanning video folders...")
        uiState.error != null ->
          AuraErrorState(
            message = uiState.error?.message ?: "Unable to read video folders.",
            onRetry = viewModel::retry,
          )
        uiState.allFoldersUnfiltered.isEmpty() && uiState.searchQuery.isBlank() -> {
          AuraEmptyState(
            icon = Icons.Rounded.FolderOpen,
            title = stringResource(R.string.empty_folders_title),
            subtitle = stringResource(R.string.empty_folders_subtitle),
            actionLabel = stringResource(R.string.action_import_videos),
            onAction = { showImportSheet = true },
          )
        }
        else -> {
          AuraSearchBar(
            query = uiState.searchQuery,
            onQueryChange = viewModel::onSearchQueryChange,
            placeholder = "Search folders...",
            modifier =
              Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("folders_search_bar"),
          )

          if (uiState.hiddenFolderCount > 0) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
              horizontalArrangement = Arrangement.Start,
            ) {
              FilterChip(
                selected = uiState.showHiddenFolders,
                onClick = viewModel::toggleShowHiddenFolders,
                label = {
                  Text(
                    if (uiState.showHiddenFolders) "Showing hidden (${uiState.hiddenFolderCount})"
                    else "Show hidden folders (${uiState.hiddenFolderCount})"
                  )
                },
              )
            }
          }

          if (uiState.folders.isEmpty()) {
            AuraEmptyState(
              icon = Icons.Rounded.FolderOpen,
              title =
                if (uiState.hiddenFolderCount > 0 && !uiState.showHiddenFolders)
                  "All folders are hidden"
                else "No matching folders",
              subtitle =
                if (uiState.hiddenFolderCount > 0 && !uiState.showHiddenFolders)
                  "Tap Show hidden folders to restore them."
                else "Try clearing the folder search filter.",
            )
          } else {
            LazyVerticalGrid(
              columns = GridCells.Adaptive(minSize = 172.dp),
              contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
              modifier = Modifier.fillMaxSize().testTag("folders_grid"),
            ) {
              items(
                items = uiState.folders,
                key = { it.name },
                contentType = { "folder_card" },
              ) { folder ->
                FolderGridCard(
                  folder = folder,
                  onClick = { onOpenFolder(folder.name) },
                  onTogglePin = { viewModel.toggleFolderPinned(folder.name, folder.isPinned) },
                  onToggleHide = {
                    if (folder.isHidden) {
                      viewModel.setFolderHidden(folder.name, hidden = false)
                    } else {
                      folderToHide = folder.name
                    }
                  },
                )
              }
            }
          }
        }
      }
    }
  }

  folderToHide?.let { targetFolder ->
    ConfirmDeleteDialog(
      title = "Hide \"$targetFolder\"?",
      message = "Hidden folders are excluded from the Folders tab until you unhide them.",
      confirmLabel = "Hide Folder",
      onDismiss = { folderToHide = null },
      onConfirm = { viewModel.setFolderHidden(targetFolder, hidden = true) },
    )
  }

  if (showImportSheet) {
    ImportSourceSheet(
      onDismiss = { showImportSheet = false },
      onPickFromGallery = {
        photoPickerLauncher.launch(
          PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
        )
      },
      onBrowseFiles = { safLauncher.launch(arrayOf("video/*")) },
      onAddStreamUrl = { showStreamDialog = true },
    )
  }

  if (showStreamDialog) {
    AddStreamUrlDialog(
      onDismiss = { showStreamDialog = false },
      onConfirm = { url, title ->
        viewModel.addNetworkStream(url, title)
        showStreamDialog = false
      },
    )
  }
}
