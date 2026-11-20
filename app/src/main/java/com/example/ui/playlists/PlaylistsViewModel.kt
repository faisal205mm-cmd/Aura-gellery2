package com.example.ui.playlists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.VideoItem
import com.example.domain.model.VideoPlaylist
import com.example.domain.repository.PlaylistRepository
import com.example.domain.repository.VideoRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class PlaylistsViewModel
@Inject
constructor(
  private val playlistRepository: PlaylistRepository,
  private val videoRepository: VideoRepository,
) : ViewModel() {

  val playlists: StateFlow<List<VideoPlaylist>> =
    playlistRepository
      .observePlaylists()
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
      )

  val allVideos: StateFlow<List<VideoItem>> =
    videoRepository
      .observeAllVideos()
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
      )

  fun observePlaylist(playlistId: Long): Flow<VideoPlaylist?> =
    playlistRepository.observePlaylistById(playlistId)

  fun createPlaylist(name: String, description: String) {
    viewModelScope.launch { playlistRepository.createPlaylist(name, description) }
  }

  fun renamePlaylist(playlistId: Long, name: String, description: String) {
    viewModelScope.launch { playlistRepository.renamePlaylist(playlistId, name, description) }
  }

  fun deletePlaylist(playlistId: Long) {
    viewModelScope.launch { playlistRepository.deletePlaylist(playlistId) }
  }

  fun addVideoToPlaylist(playlistId: Long, videoId: String) {
    viewModelScope.launch { playlistRepository.addVideoToPlaylist(playlistId, videoId) }
  }

  fun removeVideoFromPlaylist(playlistId: Long, videoId: String) {
    viewModelScope.launch { playlistRepository.removeVideoFromPlaylist(playlistId, videoId) }
  }
}
