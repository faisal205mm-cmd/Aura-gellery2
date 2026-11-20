package com.example.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.R
import com.example.domain.usecase.SavePlaybackProgressUseCase
import com.example.player.AuraPlayerManager
import com.example.player.PipController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MediaPlaybackService : MediaSessionService() {

  companion object {
    const val CHANNEL_ID = "aura_media_playback"
    const val NOTIFICATION_ID = 4102
  }

  @Inject lateinit var playerManager: AuraPlayerManager
  @Inject lateinit var savePlaybackProgressUseCase: SavePlaybackProgressUseCase

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var mediaSession: MediaSession? = null

  private val servicePlayerListener =
    object : Player.Listener {
      override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) {
          persistProgressSnapshotAsync()
        }
      }

      override fun onPlaybackStateChanged(playbackState: Int) {
        val player = playerManager.currentPlayer ?: return
        if (playbackState == Player.STATE_ENDED) {
          persistProgressSnapshotAsync()
          if (!playerManager.isUiActive && !player.playWhenReady) {
            stopPlaybackNotificationAndSelf()
          }
        } else if (playbackState == Player.STATE_IDLE && !playerManager.isUiActive) {
          stopPlaybackNotificationAndSelf()
        }
      }
    }

  @OptIn(UnstableApi::class)
  override fun onCreate() {
    super.onCreate()
    ensurePlaybackNotificationChannel()

    val notificationProvider =
      DefaultMediaNotificationProvider.Builder(this)
        .setChannelId(CHANNEL_ID)
        .setNotificationId(NOTIFICATION_ID)
        .build()
        .apply { setSmallIcon(R.drawable.ic_notification_play) }
    setMediaNotificationProvider(notificationProvider)

    val player = playerManager.acquirePlayer()
    player.addListener(servicePlayerListener)

    val launchIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(PipController.EXTRA_RESUME_ACTIVE_PLAYBACK, true)
      }
    val sessionActivityPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        launchIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val session =
      MediaSession.Builder(this, player)
        .setSessionActivity(sessionActivityPendingIntent)
        .build()
    mediaSession = session
    addSession(session)
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
    mediaSession

  override fun onTaskRemoved(rootIntent: Intent?) {
    val player = playerManager.currentPlayer
    if (
      player == null ||
        !player.playWhenReady ||
        player.mediaItemCount == 0 ||
        player.playbackState == Player.STATE_ENDED ||
        player.playbackState == Player.STATE_IDLE
    ) {
      persistProgressSnapshotAsync()
      stopPlaybackNotificationAndSelf()
    }
  }

  override fun onDestroy() {
    persistProgressSnapshotAsync()
    playerManager.currentPlayer?.removeListener(servicePlayerListener)
    mediaSession?.release()
    mediaSession = null
    serviceScope.cancel()
    if (!playerManager.isUiActive) {
      playerManager.releasePlayer()
    }
    super.onDestroy()
  }

  private fun persistProgressSnapshotAsync() {
    val snapshot = playerManager.currentProgressSnapshot() ?: return
    serviceScope.launch {
      savePlaybackProgressUseCase(snapshot.videoId, snapshot.positionMs, snapshot.durationMs)
    }
  }

  private fun stopPlaybackNotificationAndSelf() {
    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    stopSelf()
  }

  private fun ensurePlaybackNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val notificationManager =
      getSystemService(NotificationManager::class.java) ?: return
    if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.notification_channel_playback),
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = getString(R.string.notification_channel_playback_desc)
        setShowBadge(false)
      }
    notificationManager.createNotificationChannel(channel)
  }
}
