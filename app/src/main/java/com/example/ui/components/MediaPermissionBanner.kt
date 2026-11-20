package com.example.ui.components

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.example.media.MediaPermissionHelper
import com.example.media.MediaPermissionLevel

@Composable
fun MediaPermissionBanner(
  permissionLevel: MediaPermissionLevel,
  onPermissionUpdated: () -> Unit,
  onPickManually: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (permissionLevel == MediaPermissionLevel.FULL) return

  val context = LocalContext.current
  val activity = context as? Activity
  var hasRequestedOnce by remember { mutableStateOf(false) }

  val permissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestMultiplePermissions(),
      onResult = {
        hasRequestedOnce = true
        onPermissionUpdated()
      },
    )

  val requiredPerms = remember { MediaPermissionHelper.requiredPermissions() }
  val canShowRationale =
    activity != null &&
      requiredPerms.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
  val showSettingsFallback =
    permissionLevel == MediaPermissionLevel.DENIED && hasRequestedOnce && !canShowRationale

  Surface(
    modifier = modifier.fillMaxWidth().testTag("media_permission_banner"),
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
  ) {
    Column(modifier = Modifier.padding(16.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector =
            if (permissionLevel == MediaPermissionLevel.PARTIAL) Icons.Rounded.FolderShared
            else Icons.Rounded.PermMedia,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(22.dp),
        )
        Text(
          text =
            if (permissionLevel == MediaPermissionLevel.PARTIAL)
              "Limited Device Video Access"
            else "Discover Device Videos",
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      Spacer(modifier = Modifier.height(6.dp))

      Text(
        text =
          if (permissionLevel == MediaPermissionLevel.PARTIAL) {
            "Aura Gellery currently has access to selected videos only. Manage your selection or grant full access to index all folders."
          } else if (showSettingsFallback) {
            "Video access was denied. Enable video permissions in App Settings to auto-discover folders, or pick videos manually."
          } else {
            "Allow read-only video access to automatically discover folders across internal and removable storage."
          },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (showSettingsFallback) {
          Button(
            onClick = { context.startActivity(MediaPermissionHelper.createAppSettingsIntent(context)) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("open_permission_settings_button"),
          ) {
            Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("App Settings")
          }
        } else {
          Button(
            onClick = { permissionLauncher.launch(requiredPerms) },
            modifier = Modifier.weight(1f).height(48.dp).testTag("grant_media_permission_button"),
          ) {
            Text(
              if (permissionLevel == MediaPermissionLevel.PARTIAL) "Manage Access"
              else "Grant Access"
            )
          }
        }

        if (permissionLevel == MediaPermissionLevel.PARTIAL) {
          FilledTonalButton(
            onClick = onPickManually,
            modifier = Modifier.weight(1f).height(48.dp),
          ) {
            Text("Pick Video")
          }
        } else {
          OutlinedButton(
            onClick = onPickManually,
            modifier = Modifier.weight(1f).height(48.dp),
          ) {
            Text("Pick Manually")
          }
        }
      }
    }
  }
}
