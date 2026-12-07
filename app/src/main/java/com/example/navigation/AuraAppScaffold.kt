package com.example.navigation

import android.graphics.Rect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.R
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel
import com.example.player.AuraPlayerManager
import com.example.ui.MainViewModel
import com.example.ui.favorites.FavoritesScreen
import com.example.ui.folders.FolderDetailScreen
import com.example.ui.folders.FoldersScreen
import com.example.ui.history.HistoryScreen
import com.example.ui.home.HomeScreen
import com.example.ui.library.LibraryScreen
import com.example.ui.player.PlayerScreen
import com.example.ui.playlists.PlaylistDetailScreen
import com.example.ui.playlists.PlaylistsScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.stream.NetworkStreamScreen
import com.example.utils.ErrorEvent
import kotlinx.coroutines.flow.SharedFlow

private data class TopLevelNavItem(
  val route: AuraRoute,
  val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

private val TOP_LEVEL_ITEMS =
  listOf(
    TopLevelNavItem(
      route = AuraRoute.Home,
      labelRes = R.string.nav_home,
      selectedIcon = Icons.Rounded.Home,
      unselectedIcon = Icons.Outlined.Home,
      testTag = "nav_home",
    ),
    TopLevelNavItem(
      route = AuraRoute.Folders,
      labelRes = R.string.nav_folders,
      selectedIcon = Icons.Rounded.Folder,
      unselectedIcon = Icons.Outlined.Folder,
      testTag = "nav_folders",
    ),
    TopLevelNavItem(
      route = AuraRoute.Videos,
      labelRes = R.string.nav_videos,
      selectedIcon = Icons.Rounded.VideoLibrary,
      unselectedIcon = Icons.Outlined.VideoLibrary,
      testTag = "nav_videos",
    ),
    TopLevelNavItem(
      route = AuraRoute.Settings,
      labelRes = R.string.nav_settings,
      selectedIcon = Icons.Rounded.Settings,
      unselectedIcon = Icons.Outlined.Settings,
      testTag = "nav_settings",
    ),
  )

@Composable
fun AuraAppScaffold(
  widthSizeClass: WindowWidthSizeClass,
  mainViewModel: MainViewModel,
  playerManager: AuraPlayerManager,
  errorEvents: SharedFlow<ErrorEvent>,
  externalVideoOpen: SharedFlow<String>,
  isInPipMode: Boolean = false,
  onPlayerScreenActiveChanged: (Boolean) -> Unit,
  onUpdatePipParams: (Int, Int, Boolean, Rect?, Boolean, Int) -> Unit = { _, _, _, _, _, _ -> },
  onRequestEnterPip: (Int, Int, Boolean, Rect?, Int) -> Boolean = { _, _, _, _, _ -> false },
  modifier: Modifier = Modifier,
) {
  val navController = rememberNavController()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = backStackEntry?.destination
  val isPlayerDestination = currentDestination?.hasRoute<AuraRoute.Player>() == true
  val context = LocalContext.current

  val homePlaybackRequest by mainViewModel.homePlaybackRequest.collectAsStateWithLifecycle()

  var hasPromptedStartupPermission by rememberSaveable { mutableStateOf(false) }
  val startupPermissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
      mainViewModel.syncMediaAfterPermissionGrant()
    }

  LaunchedEffect(Unit) {
    if (!hasPromptedStartupPermission) {
      hasPromptedStartupPermission = true
      if (MediaPermissionHelper.getPermissionLevel(context) == MediaPermissionLevel.DENIED) {
        startupPermissionLauncher.launch(MediaPermissionHelper.requiredPermissions())
      } else {
        mainViewModel.syncMediaAfterPermissionGrant()
      }
    }
  }

  LaunchedEffect(isPlayerDestination) { onPlayerScreenActiveChanged(isPlayerDestination) }

  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(errorEvents) {
    errorEvents.collect { event ->
      val result =
        snackbarHostState.showSnackbar(
          message = event.error.message,
          actionLabel = event.actionLabel,
          duration = SnackbarDuration.Long,
        )
      if (result == SnackbarResult.ActionPerformed) {
        event.onRetry?.invoke()
      }
    }
  }

  LaunchedEffect(externalVideoOpen) {
    externalVideoOpen.collect { videoId ->
      navController.navigate(AuraRoute.Player(videoId = videoId, playlistId = null)) {
        launchSingleTop = true
      }
    }
  }

  val useRail = widthSizeClass != WindowWidthSizeClass.Compact && !isPlayerDestination
  val showBottomBar = widthSizeClass == WindowWidthSizeClass.Compact && !isPlayerDestination

  val navigateTopLevel: (AuraRoute) -> Unit = { destination ->
    navController.navigate(destination) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  val isItemSelected: (AuraRoute) -> Boolean = { route ->
    when (route) {
      AuraRoute.Home ->
        currentDestination?.hasRoute<AuraRoute.Home>() == true ||
          currentDestination?.hasRoute<AuraRoute.Favorites>() == true ||
          currentDestination?.hasRoute<AuraRoute.History>() == true ||
          currentDestination?.hasRoute<AuraRoute.NetworkStream>() == true
      AuraRoute.Folders ->
        currentDestination?.hasRoute<AuraRoute.Folders>() == true ||
          currentDestination?.hasRoute<AuraRoute.FolderDetail>() == true ||
          currentDestination?.hasRoute<AuraRoute.Playlists>() == true ||
          currentDestination?.hasRoute<AuraRoute.PlaylistDetail>() == true
      AuraRoute.Videos -> currentDestination?.hasRoute<AuraRoute.Videos>() == true
      AuraRoute.Settings -> currentDestination?.hasRoute<AuraRoute.Settings>() == true
      else -> false
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    containerColor = MaterialTheme.colorScheme.background,
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    bottomBar = {
      if (showBottomBar) {
        NavigationBar(
          containerColor = MaterialTheme.colorScheme.surface,
          tonalElevation = 0.dp,
        ) {
          TOP_LEVEL_ITEMS.forEach { item ->
            val selected = isItemSelected(item.route)
            NavigationBarItem(
              selected = selected,
              onClick = { navigateTopLevel(item.route) },
              icon = {
                Icon(
                  imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                  contentDescription = stringResource(item.labelRes),
                )
              },
              label = { Text(stringResource(item.labelRes)) },
              modifier = Modifier.testTag(item.testTag),
            )
          }
        }
      }
    },
  ) { innerPadding ->
    Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (useRail) {
        NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
          TOP_LEVEL_ITEMS.forEach { item ->
            val selected = isItemSelected(item.route)
            NavigationRailItem(
              selected = selected,
              onClick = { navigateTopLevel(item.route) },
              icon = {
                Icon(
                  imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                  contentDescription = stringResource(item.labelRes),
                )
              },
              label = { Text(stringResource(item.labelRes)) },
              modifier = Modifier.testTag(item.testTag),
            )
          }
        }
      }

      Box(modifier = Modifier.weight(1f).fillMaxSize()) {
        NavHost(
          navController = navController,
          startDestination = AuraRoute.Home,
          enterTransition = { fadeIn(animationSpec = tween(220)) },
          exitTransition = { fadeOut(animationSpec = tween(180)) },
          popEnterTransition = { fadeIn(animationSpec = tween(220)) },
          popExitTransition = { fadeOut(animationSpec = tween(180)) },
        ) {
          composable<AuraRoute.Home> {
            HomeScreen(
              playbackRequest = homePlaybackRequest,
              playerManager = playerManager,
              onClearPlaybackRequest = { mainViewModel.clearHomePlaybackRequest() },
              onOpenFolders = { navigateTopLevel(AuraRoute.Folders) },
              onOpenFullscreen = { videoId, playlistId ->
                navController.navigate(
                  AuraRoute.Player(
                    videoId = videoId,
                    playlistId = playlistId,
                    preservePlayerOnBack = true,
                  )
                )
              },
              onMediaPermissionGranted = { mainViewModel.syncMediaAfterPermissionGrant() },
              onOpenSettings = { navigateTopLevel(AuraRoute.Settings) },
            )
          }

          composable<AuraRoute.Folders> {
            FoldersScreen(
              onOpenFolder = { folderName ->
                navController.navigate(AuraRoute.FolderDetail(folderName = folderName))
              },
              onOpenPlaylists = { navController.navigate(AuraRoute.Playlists) },
            )
          }

          composable<AuraRoute.FolderDetail> { backStack ->
            val route = backStack.toRoute<AuraRoute.FolderDetail>()
            FolderDetailScreen(
              folderName = route.folderName,
              onNavigateBack = { navController.popBackStack() },
              onOpenPlayer = { videoId, playlistId ->
                mainViewModel.openVideoOnHome(
                  videoId = videoId,
                  folderName = route.folderName,
                  playlistId = playlistId,
                )
                navigateTopLevel(AuraRoute.Home)
              },
            )
          }

          composable<AuraRoute.Videos> {
            LibraryScreen(
              onOpenPlayer = { videoId, playlistId ->
                mainViewModel.openVideoOnHome(
                  videoId = videoId,
                  folderName = null,
                  playlistId = playlistId,
                )
                navigateTopLevel(AuraRoute.Home)
              },
              onOpenNetworkStream = { navController.navigate(AuraRoute.NetworkStream) },
            )
          }

          composable<AuraRoute.Favorites> {
            FavoritesScreen(
              onNavigateBack = { navController.popBackStack() },
              onBrowseAllVideos = { navigateTopLevel(AuraRoute.Videos) },
              onOpenPlayer = { videoId, playlistId ->
                navController.navigate(AuraRoute.Player(videoId = videoId, playlistId = playlistId))
              },
            )
          }

          composable<AuraRoute.History> {
            HistoryScreen(
              onNavigateBack = { navController.popBackStack() },
              onBrowseAllVideos = { navigateTopLevel(AuraRoute.Videos) },
              onOpenPlayer = { videoId, playlistId ->
                navController.navigate(AuraRoute.Player(videoId = videoId, playlistId = playlistId))
              },
            )
          }

          composable<AuraRoute.Playlists> {
            PlaylistsScreen(
              onNavigateBack = { navController.popBackStack() },
              onOpenPlaylist = { playlistId ->
                navController.navigate(AuraRoute.PlaylistDetail(playlistId = playlistId))
              },
              onPlayPlaylist = { videoId, playlistId ->
                navController.navigate(AuraRoute.Player(videoId = videoId, playlistId = playlistId))
              },
            )
          }

          composable<AuraRoute.PlaylistDetail> { backStack ->
            val route = backStack.toRoute<AuraRoute.PlaylistDetail>()
            PlaylistDetailScreen(
              playlistId = route.playlistId,
              onNavigateBack = { navController.popBackStack() },
              onOpenPlayer = { videoId, playlistId ->
                navController.navigate(AuraRoute.Player(videoId = videoId, playlistId = playlistId))
              },
            )
          }

          composable<AuraRoute.NetworkStream> {
            NetworkStreamScreen(
              onNavigateBack = { navController.popBackStack() },
              onPlayStream = { videoId, useSoftwareDecoder ->
                navController.navigate(
                  AuraRoute.Player(
                    videoId = videoId,
                    playlistId = null,
                    forceSoftwareDecoder = useSoftwareDecoder,
                  )
                )
              },
              onOpenChannelOnHome = { _, firstVideoId ->
                if (!firstVideoId.isNullOrBlank()) {
                  mainViewModel.openVideoOnHome(
                    videoId = firstVideoId,
                    folderName = null,
                    playlistId = null,
                  )
                }
                navController.popBackStack()
                navigateTopLevel(AuraRoute.Home)
              },
            )
          }

          composable<AuraRoute.Settings> {
            SettingsScreen(
              onOpenFavorites = { navController.navigate(AuraRoute.Favorites) },
              onOpenHistory = { navController.navigate(AuraRoute.History) },
              onOpenPlaylists = { navController.navigate(AuraRoute.Playlists) },
            )
          }

          composable<AuraRoute.Player>(
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
          ) { backStack ->
            val route = backStack.toRoute<AuraRoute.Player>()
            PlayerScreen(
              videoId = route.videoId,
              playlistId = route.playlistId,
              playerManager = playerManager,
              preservePlayerOnBack = route.preservePlayerOnBack,
              forceSoftwareDecoder = route.forceSoftwareDecoder,
              isInPipMode = isInPipMode,
              onUpdatePipParams = onUpdatePipParams,
              onRequestEnterPip = onRequestEnterPip,
              onNavigateBack = { navController.popBackStack() },
            )
          }
        }
      }
    }
  }
}
