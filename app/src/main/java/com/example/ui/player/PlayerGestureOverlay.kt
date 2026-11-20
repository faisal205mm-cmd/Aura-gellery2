package com.example.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CinemaHudScrim
import com.example.utils.Formatters
import kotlin.math.abs
import kotlin.math.roundToInt

sealed interface GestureHudState {
  data object Idle : GestureHudState

  data class Brightness(val fraction: Float) : GestureHudState

  data class Volume(
    val fraction: Float,
    val isFixed: Boolean,
  ) : GestureHudState

  data class HorizontalScrub(
    val targetPositionMs: Long,
    val startPositionMs: Long,
    val durationMs: Long,
  ) : GestureHudState

  data class DoubleTapSeek(
    val isForward: Boolean,
    val seconds: Int,
    val eventId: Long = System.nanoTime(),
  ) : GestureHudState

  data class SpeedBoost(val speed: Float) : GestureHudState

  data class LockedHint(val eventId: Long = System.nanoTime()) : GestureHudState
}

@Composable
fun BoxScope.PlayerGestureOverlay(
  hudState: GestureHudState,
  isSpeedBoostActive: Boolean,
  boostSpeed: Float,
) {
  // Persistent top pill while long-press speed boost is active
  AnimatedVisibility(
    visible = isSpeedBoostActive,
    enter = fadeIn() + scaleIn(initialScale = 0.92f),
    exit = fadeOut() + scaleOut(targetScale = 0.92f),
    modifier =
      Modifier.align(Alignment.TopCenter)
        .safeDrawingPadding()
        .padding(top = 18.dp),
  ) {
    Surface(
      shape = CircleShape,
      color = CinemaHudScrim,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
      modifier = Modifier.testTag("gesture_speed_boost_pill"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.FastForward,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text = "${boostSpeed}x Speed",
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
    }
  }

  // Left-side Brightness Meter (shown cleanly on opposite/center side or clear edge)
  AnimatedVisibility(
    visible = hudState is GestureHudState.Brightness,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier =
      Modifier.align(Alignment.CenterStart)
        .safeDrawingPadding()
        .padding(start = 28.dp),
  ) {
    val brightness = (hudState as? GestureHudState.Brightness)?.fraction ?: 0.5f
    val icon =
      when {
        brightness < 0.25f -> Icons.Rounded.BrightnessLow
        brightness < 0.65f -> Icons.Rounded.BrightnessMedium
        else -> Icons.Rounded.BrightnessHigh
      }
    VerticalMeterPill(
      icon = icon,
      label = "${(brightness * 100f).roundToInt()}%",
      progress = brightness,
      accentColor = MaterialTheme.colorScheme.secondary,
      tag = "gesture_brightness_overlay",
    )
  }

  // Right-side Volume Meter
  AnimatedVisibility(
    visible = hudState is GestureHudState.Volume,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier =
      Modifier.align(Alignment.CenterEnd)
        .safeDrawingPadding()
        .padding(end = 28.dp),
  ) {
    val vol = hudState as? GestureHudState.Volume
    val fraction = vol?.fraction ?: 0f
    val isFixed = vol?.isFixed == true
    val icon =
      when {
        fraction <= 0.01f -> Icons.AutoMirrored.Rounded.VolumeOff
        fraction < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
      }
    VerticalMeterPill(
      icon = icon,
      label = if (isFixed) "Fixed" else "${(fraction * 100f).roundToInt()}%",
      progress = fraction,
      accentColor = MaterialTheme.colorScheme.primary,
      tag = "gesture_volume_overlay",
    )
  }

  // Center Horizontal Scrub Preview Card
  AnimatedVisibility(
    visible = hudState is GestureHudState.HorizontalScrub,
    enter = fadeIn() + scaleIn(initialScale = 0.94f),
    exit = fadeOut() + scaleOut(targetScale = 0.94f),
    modifier = Modifier.align(Alignment.Center),
  ) {
    val scrub = hudState as? GestureHudState.HorizontalScrub
    if (scrub != null) {
      val deltaMs = scrub.targetPositionMs - scrub.startPositionMs
      val sign = if (deltaMs >= 0L) "+" else "-"
      val deltaFormatted = "$sign${Formatters.formatDuration(abs(deltaMs))}"
      val fraction =
        if (scrub.durationMs > 0L) {
          (scrub.targetPositionMs.toFloat() / scrub.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
          0f
        }
      Surface(
        shape = MaterialTheme.shapes.large,
        color = CinemaHudScrim,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier.widthIn(min = 196.dp, max = 260.dp).testTag("gesture_scrub_overlay"),
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector =
                if (deltaMs >= 0L) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(22.dp),
            )
            Text(
              text = Formatters.formatDuration(scrub.targetPositionMs),
              style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
          }
          Text(
            text = "$deltaFormatted  •  ${Formatters.formatDuration(scrub.durationMs)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.secondary,
          )
          LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.22f),
          )
        }
      }
    }
  }

  // Left / Right Double-Tap Seek Indicator
  val doubleTap = hudState as? GestureHudState.DoubleTapSeek
  AnimatedVisibility(
    visible = doubleTap != null,
    enter = fadeIn() + scaleIn(initialScale = 0.88f),
    exit = fadeOut() + scaleOut(targetScale = 0.88f),
    modifier =
      Modifier.align(if (doubleTap?.isForward == true) Alignment.CenterEnd else Alignment.CenterStart)
        .safeDrawingPadding()
        .padding(horizontal = 42.dp),
  ) {
    if (doubleTap != null) {
      Surface(
        shape = CircleShape,
        color = CinemaHudScrim,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        modifier = Modifier.testTag("gesture_double_tap_overlay"),
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(
            imageVector =
              if (doubleTap.isForward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(26.dp),
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text =
              if (doubleTap.isForward) "+${doubleTap.seconds}s" else "-${doubleTap.seconds}s",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
          )
        }
      }
    }
  }

  // Locked Screen Hint Pill
  AnimatedVisibility(
    visible = hudState is GestureHudState.LockedHint,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier =
      Modifier.align(Alignment.BottomCenter)
        .safeDrawingPadding()
        .padding(bottom = 32.dp),
  ) {
    Surface(
      shape = CircleShape,
      color = CinemaHudScrim,
      border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
      modifier = Modifier.testTag("gesture_locked_hint_overlay"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Lock,
          contentDescription = null,
          tint = Color.White,
          modifier = Modifier.size(16.dp),
        )
        Text(
          text = "Screen Locked • Tap lock icon to unlock",
          style = MaterialTheme.typography.labelMedium,
          color = Color.White,
        )
      }
    }
  }
}

@Composable
private fun VerticalMeterPill(
  icon: ImageVector,
  label: String,
  progress: Float,
  accentColor: Color,
  tag: String,
) {
  Surface(
    shape = MaterialTheme.shapes.large,
    color = CinemaHudScrim,
    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    modifier = Modifier.testTag(tag),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = accentColor,
        modifier = Modifier.size(22.dp),
      )
      Box(
        modifier =
          Modifier.width(6.dp)
            .height(104.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.22f)),
        contentAlignment = Alignment.BottomCenter,
      ) {
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .fillMaxHeight(progress.coerceIn(0.02f, 1f))
              .clip(CircleShape)
              .background(accentColor)
        )
      }
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White,
      )
    }
  }
}
