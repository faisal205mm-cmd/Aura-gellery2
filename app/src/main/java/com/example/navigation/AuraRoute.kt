package com.example.navigation

import kotlinx.serialization.Serializable

sealed interface AuraRoute {
  @Serializable data object Home : AuraRoute

  @Serializable data object Folders : AuraRoute

  @Serializable data class FolderDetail(val folderName: String) : AuraRoute

  @Serializable data object Videos : AuraRoute

  @Serializable data object Favorites : AuraRoute

  @Serializable data object History : AuraRoute

  @Serializable data object Playlists : AuraRoute

  @Serializable data class PlaylistDetail(val playlistId: Long) : AuraRoute

  @Serializable data object NetworkStream : AuraRoute

  @Serializable data object Settings : AuraRoute

  @Serializable
  data class Player(
    val videoId: String,
    val playlistId: Long? = null,
    val preservePlayerOnBack: Boolean = false,
    val forceSoftwareDecoder: Boolean = false,
  ) : AuraRoute
}
