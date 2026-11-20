package com.example.media

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

enum class MediaPermissionLevel {
  FULL,
  PARTIAL,
  DENIED,
}

object MediaPermissionHelper {

  fun requiredPermissions(): Array<String> {
    return when {
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
        arrayOf(
          Manifest.permission.READ_MEDIA_VIDEO,
          Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
        arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
      else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
  }

  fun getPermissionLevel(context: Context): MediaPermissionLevel {
    return when {
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
        val fullGranted = isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
        val partialGranted = isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        when {
          fullGranted -> MediaPermissionLevel.FULL
          partialGranted -> MediaPermissionLevel.PARTIAL
          else -> MediaPermissionLevel.DENIED
        }
      }
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
        if (isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)) MediaPermissionLevel.FULL
        else MediaPermissionLevel.DENIED
      }
      else -> {
        if (isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)) MediaPermissionLevel.FULL
        else MediaPermissionLevel.DENIED
      }
    }
  }

  fun hasAnyMediaAccess(context: Context): Boolean =
    getPermissionLevel(context) != MediaPermissionLevel.DENIED

  fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      isGranted(context, Manifest.permission.POST_NOTIFICATIONS)
    } else {
      true
    }
  }

  fun createAppSettingsIntent(context: Context): Intent {
    return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
      data = Uri.fromParts("package", context.packageName, null)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  }

  private fun isGranted(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) ==
      PackageManager.PERMISSION_GRANTED
  }
}
