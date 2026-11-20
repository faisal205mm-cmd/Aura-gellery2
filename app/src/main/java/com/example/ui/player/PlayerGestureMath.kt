package com.example.ui.player

import com.example.domain.model.GestureSensitivity
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

enum class GestureZone {
  LEFT,
  CENTER,
  RIGHT,
}

enum class LockedGestureAxis {
  NONE,
  HORIZONTAL_SEEK,
  VERTICAL_BRIGHTNESS,
  VERTICAL_VOLUME,
}

data class EdgeInsetsPx(
  val horizontalGuardPx: Float,
  val verticalGuardPx: Float,
)

/**
 * Pure, framework-independent gesture math & arbitration helpers for Aura's player gestures:
 * - Prevents horizontal vs. vertical conflicts via directional dominance ratio (1.25x)
 * - Normalizes drag distances across phones and large tablets via capped reference spans
 * - Guards Android predictive-back & system navigation/status bar edges
 * - Debounces double-taps so rapid triple taps never fire accidental duplicate seeks
 */
object PlayerGestureMath {

  private const val AXIS_DOMINANCE_RATIO = 1.25f

  fun isInsideSystemEdgeGuard(
    x: Float,
    y: Float,
    widthPx: Float,
    heightPx: Float,
    edgeGuard: EdgeInsetsPx,
  ): Boolean {
    if (widthPx <= 0f || heightPx <= 0f) return false
    val safeHorizontalGuard = min(edgeGuard.horizontalGuardPx, widthPx * 0.15f)
    val safeVerticalGuard = min(edgeGuard.verticalGuardPx, heightPx * 0.15f)
    return x < safeHorizontalGuard ||
      x > (widthPx - safeHorizontalGuard) ||
      y < safeVerticalGuard ||
      y > (heightPx - safeVerticalGuard)
  }

  fun classifyDoubleTapZone(x: Float, widthPx: Float): GestureZone {
    if (widthPx <= 0f) return GestureZone.CENTER
    val ratio = x / widthPx
    return when {
      ratio < 0.44f -> GestureZone.LEFT
      ratio > 0.56f -> GestureZone.RIGHT
      else -> GestureZone.CENTER
    }
  }

  fun resolveAxisLock(
    totalDx: Float,
    totalDy: Float,
    touchSlopPx: Float,
    startX: Float,
    widthPx: Float,
  ): LockedGestureAxis {
    val absDx = abs(totalDx)
    val absDy = abs(totalDy)
    val slop = touchSlopPx.coerceAtLeast(4f)
    if (hypot(absDx, absDy) < slop) {
      return LockedGestureAxis.NONE
    }
    return when {
      absDx >= slop && absDx > absDy * AXIS_DOMINANCE_RATIO -> LockedGestureAxis.HORIZONTAL_SEEK
      absDy >= slop && absDy > absDx * AXIS_DOMINANCE_RATIO -> {
        if (startX < widthPx / 2f) {
          LockedGestureAxis.VERTICAL_BRIGHTNESS
        } else {
          LockedGestureAxis.VERTICAL_VOLUME
        }
      }
      else -> LockedGestureAxis.NONE
    }
  }

  fun computeVerticalProgressDelta(
    deltaY: Float,
    containerHeightPx: Float,
    maxReferenceSpanPx: Float,
    sensitivity: GestureSensitivity,
  ): Float {
    val effectiveHeight =
      min(containerHeightPx, maxReferenceSpanPx).coerceAtLeast(1f)
    return (-deltaY / effectiveHeight) * sensitivity.multiplier
  }

  fun computeHorizontalSeekTargetMs(
    startPositionMs: Long,
    durationMs: Long,
    totalDx: Float,
    containerWidthPx: Float,
    maxReferenceSpanPx: Float,
    sensitivity: GestureSensitivity,
  ): Long {
    if (durationMs <= 0L) return startPositionMs.coerceAtLeast(0L)
    val effectiveWidth =
      min(containerWidthPx, maxReferenceSpanPx).coerceAtLeast(1f)
    val scrubWindowMs =
      if (durationMs <= 90_000L) durationMs else 90_000L
    val deltaMs =
      ((totalDx / effectiveWidth) * scrubWindowMs * sensitivity.multiplier).toLong()
    return (startPositionMs + deltaMs).coerceIn(0L, durationMs)
  }
}

enum class TapEvaluation {
  SINGLE_TAP_IMMEDIATE,
  WAIT_FOR_DOUBLE_TAP,
  DOUBLE_TAP_SEEK,
  IGNORED_COOLDOWN,
}

data class TapRecord(
  val x: Float,
  val y: Float,
  val zone: GestureZone,
  val timestampMs: Long,
)

/**
 * Ensures double-tap seeks require two spatially & temporally close taps in the same side zone,
 * immediately consumes the pending tap on match, and suppresses post-seek cooldown accidental taps.
 */
class DoubleTapArbitrator(
  private val doubleTapTimeoutMs: Long = 300L,
  private val postSeekCooldownMs: Long = 260L,
  private val maxTapDistancePx: Float = 160f,
) {
  private var pendingTap: TapRecord? = null
  private var lastDoubleTapAtMs: Long = Long.MIN_VALUE

  fun registerTap(
    x: Float,
    y: Float,
    widthPx: Float,
    nowMs: Long,
    allowDoubleTapSeek: Boolean,
  ): Pair<TapEvaluation, GestureZone> {
    val zone = PlayerGestureMath.classifyDoubleTapZone(x, widthPx)
    if (!allowDoubleTapSeek || zone == GestureZone.CENTER) {
      pendingTap = null
      return TapEvaluation.SINGLE_TAP_IMMEDIATE to zone
    }

    val previous = pendingTap
    if (
      previous != null &&
        previous.zone == zone &&
        (nowMs - previous.timestampMs) <= doubleTapTimeoutMs &&
        hypot(x - previous.x, y - previous.y) <= maxTapDistancePx
    ) {
      pendingTap = null
      lastDoubleTapAtMs = nowMs
      return TapEvaluation.DOUBLE_TAP_SEEK to zone
    }

    if (lastDoubleTapAtMs != Long.MIN_VALUE && (nowMs - lastDoubleTapAtMs) < postSeekCooldownMs) {
      pendingTap = null
      return TapEvaluation.IGNORED_COOLDOWN to zone
    }

    pendingTap = TapRecord(x = x, y = y, zone = zone, timestampMs = nowMs)
    return TapEvaluation.WAIT_FOR_DOUBLE_TAP to zone
  }

  fun clear() {
    pendingTap = null
  }
}
