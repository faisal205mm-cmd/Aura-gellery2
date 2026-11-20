package com.example.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

data class VolumeReadout(
  val fraction: Float,
  val currentStep: Int,
  val maxStep: Int,
  val minStep: Int,
  val isFixed: Boolean,
)

/**
 * Bridges player touch gestures to supported Android screen brightness (`WindowManager.LayoutParams`)
 * and media stream volume (`AudioManager.STREAM_MUSIC`) APIs without requiring extra permissions.
 */
class PlayerSystemController(
  private val context: Context,
  activity: Activity?,
) {
  private val activityRef = WeakReference(activity)
  private val audioManager: AudioManager? =
    context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

  fun getCurrentBrightness(): Float {
    val windowBrightness = activityRef.get()?.window?.attributes?.screenBrightness ?: -1f
    if (windowBrightness in 0f..1f) {
      return windowBrightness.coerceIn(MIN_BRIGHTNESS, 1f)
    }
    val systemValue =
      runCatching {
          Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }
        .getOrDefault(128)
    return (systemValue / 255f).coerceIn(MIN_BRIGHTNESS, 1f)
  }

  fun setBrightness(fraction: Float): Float {
    val clamped = fraction.coerceIn(MIN_BRIGHTNESS, 1f)
    val window = activityRef.get()?.window ?: return clamped
    val params = window.attributes
    params.screenBrightness = clamped
    window.attributes = params
    return clamped
  }

  fun restoreSystemBrightness() {
    val window = activityRef.get()?.window ?: return
    val params = window.attributes
    if (params.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
      params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
      window.attributes = params
    }
  }

  fun getCurrentVolume(): VolumeReadout {
    val manager = audioManager ?: return VolumeReadout(0.5f, 5, 10, 0, isFixed = true)
    val minStep =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching { manager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
      } else {
        0
      }
    val maxStep =
      runCatching { manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
        .getOrDefault(15)
        .coerceAtLeast(minStep + 1)
    val currentStep =
      runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }
        .getOrDefault((minStep + maxStep) / 2)
        .coerceIn(minStep, maxStep)
    val span = (maxStep - minStep).coerceAtLeast(1)
    val fraction = ((currentStep - minStep).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    val isFixed = runCatching { manager.isVolumeFixed }.getOrDefault(false)
    return VolumeReadout(
      fraction = fraction,
      currentStep = currentStep,
      maxStep = maxStep,
      minStep = minStep,
      isFixed = isFixed,
    )
  }

  fun setVolumeFraction(fraction: Float): VolumeReadout {
    val clamped = fraction.coerceIn(0f, 1f)
    val manager = audioManager ?: return VolumeReadout(clamped, 0, 1, 0, isFixed = true)
    val current = getCurrentVolume()
    if (current.isFixed) {
      return current
    }
    val span = (current.maxStep - current.minStep).coerceAtLeast(1)
    val targetStep = (current.minStep + (clamped * span).roundToInt()).coerceIn(current.minStep, current.maxStep)
    if (targetStep != current.currentStep) {
      runCatching {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
      }
    }
    val actualStep =
      runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }
        .getOrDefault(targetStep)
        .coerceIn(current.minStep, current.maxStep)
    return current.copy(
      fraction = clamped,
      currentStep = actualStep,
    )
  }

  companion object {
    const val MIN_BRIGHTNESS = 0.01f
  }
}
