package com.example.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.domain.model.ThemeMode

private val AuraDarkColorScheme =
  darkColorScheme(
    primary = AuraDarkPrimary,
    onPrimary = AuraDarkOnPrimary,
    primaryContainer = AuraDarkPrimaryContainer,
    onPrimaryContainer = AuraDarkOnPrimaryContainer,
    secondary = AuraDarkSecondary,
    onSecondary = AuraDarkOnSecondary,
    secondaryContainer = AuraDarkSecondaryContainer,
    onSecondaryContainer = AuraDarkOnSecondaryContainer,
    tertiary = AuraDarkTertiary,
    onTertiary = AuraDarkOnTertiary,
    tertiaryContainer = AuraDarkTertiaryContainer,
    onTertiaryContainer = AuraDarkOnTertiaryContainer,
    background = AuraDarkBackground,
    onBackground = AuraDarkOnBackground,
    surface = AuraDarkSurface,
    onSurface = AuraDarkOnSurface,
    surfaceVariant = AuraDarkSurfaceVariant,
    onSurfaceVariant = AuraDarkOnSurfaceVariant,
    outline = AuraDarkOutline,
    error = AuraDarkError,
  )

private val AuraLightColorScheme =
  lightColorScheme(
    primary = AuraLightPrimary,
    onPrimary = AuraLightOnPrimary,
    primaryContainer = AuraLightPrimaryContainer,
    onPrimaryContainer = AuraLightOnPrimaryContainer,
    secondary = AuraLightSecondary,
    onSecondary = AuraLightOnSecondary,
    secondaryContainer = AuraLightSecondaryContainer,
    onSecondaryContainer = AuraLightOnSecondaryContainer,
    tertiary = AuraLightTertiary,
    onTertiary = AuraLightOnTertiary,
    tertiaryContainer = AuraLightTertiaryContainer,
    onTertiaryContainer = AuraLightOnTertiaryContainer,
    background = AuraLightBackground,
    onBackground = AuraLightOnBackground,
    surface = AuraLightSurface,
    onSurface = AuraLightOnSurface,
    surfaceVariant = AuraLightSurfaceVariant,
    onSurfaceVariant = AuraLightOnSurfaceVariant,
    outline = AuraLightOutline,
    error = AuraLightError,
  )

@Composable
fun AuraGalleryTheme(
  themeMode: ThemeMode = ThemeMode.SYSTEM,
  dynamicColor: Boolean = false,
  forceDarkSystemBars: Boolean = false,
  content: @Composable () -> Unit,
) {
  val isDark =
    when (themeMode) {
      ThemeMode.SYSTEM -> isSystemInDarkTheme()
      ThemeMode.LIGHT -> false
      ThemeMode.DARK -> true
    }

  val colorScheme =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val context = LocalContext.current
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      }
      isDark -> AuraDarkColorScheme
      else -> AuraLightColorScheme
    }

  val view = LocalView.current
  if (!view.isInEditMode) {
    SideEffect {
      val window = (view.context as? Activity)?.window
      if (window != null) {
        val controller = WindowCompat.getInsetsController(window, view)
        val lightIcons = !isDark && !forceDarkSystemBars
        controller.isAppearanceLightStatusBars = lightIcons
        controller.isAppearanceLightNavigationBars = lightIcons
      }
    }
  }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = AuraTypography,
    shapes = AuraShapes,
    content = content,
  )
}
