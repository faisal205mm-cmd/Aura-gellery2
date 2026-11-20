package com.example.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import com.example.R
import kotlin.math.roundToInt

object PipParamsCalculator {
  private const val MIN_ASPECT_RATIO = 0.42f // Strictly within Android's >= 1/2.39 (~0.4184) limit
  private const val MAX_ASPECT_RATIO = 2.38f // Strictly within Android's <= 2.39 limit

  fun computeClampedAspectRatio(width: Int, height: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) {
      return 16 to 9
    }
    val rawRatio = width.toFloat() / height.toFloat()
    val clamped = rawRatio.coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
    val numerator = (clamped * 1000f).roundToInt().coerceAtLeast(420)
    return numerator to 1000
  }

  fun toRational(width: Int, height: Int): Rational {
    val (w, h) = computeClampedAspectRatio(width, height)
    return Rational(w, h)
  }
}

object PipController {
  const val ACTION_PIP_CONTROL = "com.auragellery.videoplayer.action.PIP_CONTROL"
  const val EXTRA_PIP_COMMAND = "extra_pip_command"
  const val EXTRA_RESUME_ACTIVE_PLAYBACK = "extra_resume_active_playback"

  const val CMD_PLAY_PAUSE = 1
  const val CMD_SEEK_BACKWARD = 2
  const val CMD_SEEK_FORWARD = 3

  fun isPipSupported(context: Context): Boolean {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
  }

  @RequiresApi(Build.VERSION_CODES.O)
  fun buildParams(
    context: Context,
    videoWidth: Int,
    videoHeight: Int,
    isPlaying: Boolean,
    sourceRectHint: Rect? = null,
    autoEnterEnabled: Boolean = false,
    seekSeconds: Int = 10,
  ): PictureInPictureParams {
    val builder =
      PictureInPictureParams.Builder()
        .setAspectRatio(PipParamsCalculator.toRational(videoWidth, videoHeight))
        .setActions(buildRemoteActions(context, isPlaying, seekSeconds))

    if (sourceRectHint != null && sourceRectHint.width() > 0 && sourceRectHint.height() > 0) {
      builder.setSourceRectHint(sourceRectHint)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      builder.setAutoEnterEnabled(autoEnterEnabled)
      builder.setSeamlessResizeEnabled(true)
    }

    return builder.build()
  }

  @RequiresApi(Build.VERSION_CODES.O)
  fun buildRemoteActions(
    context: Context,
    isPlaying: Boolean,
    seekSeconds: Int = 10,
  ): List<RemoteAction> {
    val rewindTitle = context.getString(R.string.pip_action_rewind)
    val playPauseTitle =
      context.getString(if (isPlaying) R.string.pip_action_pause else R.string.pip_action_play)
    val forwardTitle = context.getString(R.string.pip_action_forward)

    val rewindAction =
      RemoteAction(
        Icon.createWithResource(context, R.drawable.ic_pip_replay_10),
        rewindTitle,
        "$rewindTitle ${seekSeconds}s",
        createCommandPendingIntent(context, CMD_SEEK_BACKWARD),
      )

    val playPauseIconRes =
      if (isPlaying) R.drawable.ic_pip_pause else R.drawable.ic_pip_play
    val playPauseAction =
      RemoteAction(
        Icon.createWithResource(context, playPauseIconRes),
        playPauseTitle,
        playPauseTitle,
        createCommandPendingIntent(context, CMD_PLAY_PAUSE),
      )

    val forwardAction =
      RemoteAction(
        Icon.createWithResource(context, R.drawable.ic_pip_forward_10),
        forwardTitle,
        "$forwardTitle ${seekSeconds}s",
        createCommandPendingIntent(context, CMD_SEEK_FORWARD),
      )

    return listOf(rewindAction, playPauseAction, forwardAction)
  }

  fun dispatchCommand(command: Int, playerManager: AuraPlayerManager, seekSeconds: Int = 10) {
    val stepMs = seekSeconds.coerceIn(5, 30) * 1_000L
    when (command) {
      CMD_PLAY_PAUSE -> playerManager.togglePlayPause()
      CMD_SEEK_BACKWARD -> playerManager.seekBy(-stepMs)
      CMD_SEEK_FORWARD -> playerManager.seekBy(stepMs)
    }
  }

  fun createControlReceiver(onCommand: (Int) -> Unit): BroadcastReceiver {
    return object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ACTION_PIP_CONTROL) return
        val cmd = intent.getIntExtra(EXTRA_PIP_COMMAND, 0)
        if (cmd != 0) {
          onCommand(cmd)
        }
      }
    }
  }

  private fun createCommandPendingIntent(context: Context, command: Int): PendingIntent {
    val intent =
      Intent(ACTION_PIP_CONTROL).apply {
        setPackage(context.packageName)
        putExtra(EXTRA_PIP_COMMAND, command)
      }
    return PendingIntent.getBroadcast(
      context,
      command,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }
}
