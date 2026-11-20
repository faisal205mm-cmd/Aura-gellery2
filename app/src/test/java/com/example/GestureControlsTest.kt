package com.example

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.GestureSensitivity
import com.example.ui.player.DoubleTapArbitrator
import com.example.ui.player.EdgeInsetsPx
import com.example.ui.player.GestureZone
import com.example.ui.player.LockedGestureAxis
import com.example.ui.player.PlayerGestureMath
import com.example.ui.player.PlayerSystemController
import com.example.ui.player.TapEvaluation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GestureControlsTest {

  @Test
  fun `axis lock separates horizontal seek from left brightness and right volume without conflict`() {
    val width = 1000f
    val slop = 16f

    // Sub-slop movement must not lock
    assertEquals(
      LockedGestureAxis.NONE,
      PlayerGestureMath.resolveAxisLock(
        totalDx = 8f,
        totalDy = 4f,
        touchSlopPx = slop,
        startX = 200f,
        widthPx = width,
      ),
    )

    // Ambiguous diagonal drag stays unlocked
    assertEquals(
      LockedGestureAxis.NONE,
      PlayerGestureMath.resolveAxisLock(
        totalDx = 40f,
        totalDy = 38f,
        touchSlopPx = slop,
        startX = 200f,
        widthPx = width,
      ),
    )

    // Dominant horizontal drag -> HORIZONTAL_SEEK
    assertEquals(
      LockedGestureAxis.HORIZONTAL_SEEK,
      PlayerGestureMath.resolveAxisLock(
        totalDx = 45f,
        totalDy = 12f,
        touchSlopPx = slop,
        startX = 200f,
        widthPx = width,
      ),
    )

    // Dominant vertical drag on left side -> VERTICAL_BRIGHTNESS
    assertEquals(
      LockedGestureAxis.VERTICAL_BRIGHTNESS,
      PlayerGestureMath.resolveAxisLock(
        totalDx = 8f,
        totalDy = -40f,
        touchSlopPx = slop,
        startX = 250f,
        widthPx = width,
      ),
    )

    // Dominant vertical drag on right side -> VERTICAL_VOLUME
    assertEquals(
      LockedGestureAxis.VERTICAL_VOLUME,
      PlayerGestureMath.resolveAxisLock(
        totalDx = -10f,
        totalDy = 42f,
        touchSlopPx = slop,
        startX = 760f,
        widthPx = width,
      ),
    )
  }

  @Test
  fun `system edge guard ignores edge swipes while allowing interior gestures`() {
    val guard = EdgeInsetsPx(horizontalGuardPx = 40f, verticalGuardPx = 48f)
    assertTrue(PlayerGestureMath.isInsideSystemEdgeGuard(10f, 500f, 1080f, 2000f, guard))
    assertTrue(PlayerGestureMath.isInsideSystemEdgeGuard(1065f, 500f, 1080f, 2000f, guard))
    assertTrue(PlayerGestureMath.isInsideSystemEdgeGuard(500f, 20f, 1080f, 2000f, guard))
    assertTrue(PlayerGestureMath.isInsideSystemEdgeGuard(500f, 1980f, 1080f, 2000f, guard))
    assertFalse(PlayerGestureMath.isInsideSystemEdgeGuard(540f, 1000f, 1080f, 2000f, guard))
  }

  @Test
  fun `tablet normalization and sensitivity scaling produce expected deltas and bounds`() {
    // Large tablet height (2000px) should normalize to maxReferenceSpanPx (1000px)
    val mediumUp =
      PlayerGestureMath.computeVerticalProgressDelta(
        deltaY = -200f,
        containerHeightPx = 2000f,
        maxReferenceSpanPx = 1000f,
        sensitivity = GestureSensitivity.MEDIUM,
      )
    val lowUp =
      PlayerGestureMath.computeVerticalProgressDelta(
        deltaY = -200f,
        containerHeightPx = 2000f,
        maxReferenceSpanPx = 1000f,
        sensitivity = GestureSensitivity.LOW,
      )
    val highUp =
      PlayerGestureMath.computeVerticalProgressDelta(
        deltaY = -200f,
        containerHeightPx = 2000f,
        maxReferenceSpanPx = 1000f,
        sensitivity = GestureSensitivity.HIGH,
      )

    assertEquals(0.20f, mediumUp, 0.001f)
    assertTrue(lowUp < mediumUp)
    assertTrue(highUp > mediumUp)

    val targetClampedHigh =
      PlayerGestureMath.computeHorizontalSeekTargetMs(
        startPositionMs = 80_000L,
        durationMs = 120_000L,
        totalDx = 1200f,
        containerWidthPx = 2400f,
        maxReferenceSpanPx = 1200f,
        sensitivity = GestureSensitivity.HIGH,
      )
    assertEquals(120_000L, targetClampedHigh)

    val targetClampedLow =
      PlayerGestureMath.computeHorizontalSeekTargetMs(
        startPositionMs = 10_000L,
        durationMs = 120_000L,
        totalDx = -1200f,
        containerWidthPx = 2400f,
        maxReferenceSpanPx = 1200f,
        sensitivity = GestureSensitivity.MEDIUM,
      )
    assertEquals(0L, targetClampedLow)
  }

  @Test
  fun `double tap arbitrator fires single seek and suppresses accidental triple-tap seeks`() {
    val arbitrator = DoubleTapArbitrator(doubleTapTimeoutMs = 300L, postSeekCooldownMs = 260L)

    // Center tap toggles HUD immediately
    val (centerEval, centerZone) =
      arbitrator.registerTap(x = 500f, y = 400f, widthPx = 1000f, nowMs = 1000L, allowDoubleTapSeek = true)
    assertEquals(TapEvaluation.SINGLE_TAP_IMMEDIATE, centerEval)
    assertEquals(GestureZone.CENTER, centerZone)

    // Two fast left taps seek backward once
    val (leftTap1, _) =
      arbitrator.registerTap(x = 180f, y = 400f, widthPx = 1000f, nowMs = 2000L, allowDoubleTapSeek = true)
    assertEquals(TapEvaluation.WAIT_FOR_DOUBLE_TAP, leftTap1)

    val (leftTap2, leftZone) =
      arbitrator.registerTap(x = 185f, y = 405f, widthPx = 1000f, nowMs = 2160L, allowDoubleTapSeek = true)
    assertEquals(TapEvaluation.DOUBLE_TAP_SEEK, leftTap2)
    assertEquals(GestureZone.LEFT, leftZone)

    // Stray 3rd tap within cooldown must NOT trigger a second seek
    val (leftTap3, _) =
      arbitrator.registerTap(x = 185f, y = 405f, widthPx = 1000f, nowMs = 2300L, allowDoubleTapSeek = true)
    assertEquals(TapEvaluation.IGNORED_COOLDOWN, leftTap3)

    // Locked mode bypasses double tap completely
    val (lockedTap, _) =
      arbitrator.registerTap(x = 850f, y = 400f, widthPx = 1000f, nowMs = 3000L, allowDoubleTapSeek = false)
    assertEquals(TapEvaluation.SINGLE_TAP_IMMEDIATE, lockedTap)
  }

  @Test
  fun `PlayerSystemController updates window brightness and media volume safely`() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val context: Context = ApplicationProvider.getApplicationContext()
    val controller = PlayerSystemController(context = context, activity = activity)

    val applied = controller.setBrightness(0.75f)
    assertEquals(0.75f, applied, 0.001f)
    assertEquals(0.75f, activity.window.attributes.screenBrightness, 0.001f)

    // Lower bound clamped cleanly above zero so screen never goes completely black/override-off
    val clampedLow = controller.setBrightness(-0.5f)
    assertEquals(PlayerSystemController.MIN_BRIGHTNESS, clampedLow, 0.001f)

    controller.restoreSystemBrightness()
    assertEquals(
      WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE,
      activity.window.attributes.screenBrightness,
      0.001f,
    )

    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val volResult = controller.setVolumeFraction(0.5f)
    assertTrue(volResult.currentStep in volResult.minStep..volResult.maxStep)
    assertEquals(
      audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
      volResult.currentStep,
    )
  }
}
