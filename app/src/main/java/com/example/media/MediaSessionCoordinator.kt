package com.example.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface PlaybackSessionBridge {
  fun ensureSessionActive()

  fun releaseSession()
}

object NoOpPlaybackSessionBridge : PlaybackSessionBridge {
  override fun ensureSessionActive() = Unit

  override fun releaseSession() = Unit
}

@Singleton
class MediaSessionCoordinator
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
) : PlaybackSessionBridge {

  private var controllerFuture: ListenableFuture<MediaController>? = null

  override fun ensureSessionActive() {
    if (controllerFuture != null) return
    runCatching {
      val token =
        SessionToken(context, ComponentName(context, MediaPlaybackService::class.java))
      val future = MediaController.Builder(context, token).buildAsync()
      controllerFuture = future
      future.addListener(
        {
          if (future.isCancelled) {
            if (controllerFuture === future) {
              controllerFuture = null
            }
          } else {
            runCatching { future.get() }
              .onFailure {
                if (controllerFuture === future) {
                  controllerFuture = null
                }
              }
          }
        },
        ContextCompat.getMainExecutor(context),
      )
    }
  }

  override fun releaseSession() {
    val future = controllerFuture
    controllerFuture = null
    if (future != null) {
      runCatching { MediaController.releaseFuture(future) }
    }
    runCatching {
      context.stopService(Intent(context, MediaPlaybackService::class.java))
    }
  }
}
