package com.riva.core.controller.internal

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.Log
import com.riva.core.controller.action.ActionResult
import com.riva.core.controller.action.NavigationAction
import com.riva.core.controller.action.ScrollDirection
import com.riva.core.controller.host.AccessibilityServiceBridge
import com.riva.core.controller.model.Bounds

/**
 * Builds GestureDescription objects and delegates to the bridge for dispatch.
 */
internal class GestureDispatcher(private val bridge: AccessibilityServiceBridge) {

    companion object {
        private const val TAG = "GestureDispatcher"
        private const val TAP_DURATION_MS = 50L
        private const val DEFAULT_SWIPE_DURATION_MS = 300
        private const val MIN_SWIPE_DURATION_MS = 10
        private const val MAX_SWIPE_DURATION_MS = 5000
    }

    fun tap(x: Int, y: Int): ActionResult {
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val stroke = GestureDescription.StrokeDescription(path, 0, TAP_DURATION_MS)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            if (bridge.dispatchGesture(gesture, null, null)) {
                ActionResult.Success("Tapped at ($x, $y)")
            } else {
                ActionResult.Failure("Tap dispatch failed at ($x, $y)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tap error", e)
            ActionResult.Failure("Tap error: ${e.message}")
        }
    }

    fun longPress(x: Int, y: Int, durationMs: Long): ActionResult {
        return try {
            val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(100))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            if (bridge.dispatchGesture(gesture, null, null)) {
                ActionResult.Success("Long pressed at ($x, $y) for ${durationMs}ms")
            } else {
                ActionResult.Failure("Long press dispatch failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Long press error", e)
            ActionResult.Failure("Long press error: ${e.message}")
        }
    }

    fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int): ActionResult {
        return try {
            val path = Path().apply {
                moveTo(startX.toFloat(), startY.toFloat())
                lineTo(endX.toFloat(), endY.toFloat())
            }
            val dur = durationMs.coerceIn(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
            val stroke = GestureDescription.StrokeDescription(path, 0, dur.toLong())
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            if (bridge.dispatchGesture(gesture, null, null)) {
                ActionResult.Success("Swiped ($startX,$startY)->($endX,$endY)")
            } else {
                ActionResult.Failure("Swipe dispatch failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Swipe error", e)
            ActionResult.Failure("Swipe error: ${e.message}")
        }
    }

    fun scroll(
        direction: ScrollDirection,
        distance: Float,
        durationMs: Int,
        screenBounds: Bounds,
    ): ActionResult {
        val centerX = screenBounds.centerX
        val centerY = screenBounds.centerY
        val scrollDistance = (minOf(screenBounds.width, screenBounds.height) * distance).toInt()

        val (endX, endY) = when (direction) {
            ScrollDirection.UP -> Pair(centerX, centerY - scrollDistance)
            ScrollDirection.DOWN -> Pair(centerX, centerY + scrollDistance)
            ScrollDirection.LEFT -> Pair(centerX - scrollDistance, centerY)
            ScrollDirection.RIGHT -> Pair(centerX + scrollDistance, centerY)
        }

        return swipe(centerX, centerY, endX, endY, durationMs)
    }

    fun scrollElement(
        elementBounds: Bounds,
        direction: ScrollDirection,
        distance: Float,
        durationMs: Int,
    ): ActionResult {
        val centerX = elementBounds.centerX
        val centerY = elementBounds.centerY
        val scrollDistance = (minOf(elementBounds.width, elementBounds.height) * distance).toInt()

        val (endX, endY) = when (direction) {
            ScrollDirection.UP -> Pair(centerX, centerY - scrollDistance)
            ScrollDirection.DOWN -> Pair(centerX, centerY + scrollDistance)
            ScrollDirection.LEFT -> Pair(centerX - scrollDistance, centerY)
            ScrollDirection.RIGHT -> Pair(centerX + scrollDistance, centerY)
        }

        return swipe(centerX, centerY, endX, endY, durationMs)
    }

    fun navigate(action: NavigationAction): ActionResult {
        return try {
            if (bridge.performGlobalAction(action.globalAction)) {
                ActionResult.Success("Navigated: ${action.name}")
            } else {
                ActionResult.Failure("Navigation failed: ${action.name}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Navigation error", e)
            ActionResult.Failure("Navigation error: ${e.message}")
        }
    }
}
