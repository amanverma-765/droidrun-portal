package com.riva.core.controller.internal

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.riva.core.controller.host.AccessibilityServiceBridge
import com.riva.core.controller.overlay.OverlayController
import com.riva.core.controller.screenshot.ScreenshotResult
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException

/**
 * Coordinates overlay hide → bridge.takeScreenshot() → overlay restore.
 */
internal class ScreenshotController(
    private val bridge: AccessibilityServiceBridge,
    private val overlayController: OverlayController,
    private val timeoutMs: Long,
) {

    companion object {
        private const val TAG = "ScreenshotController"
    }

    fun takeScreenshot(hideOverlay: Boolean): CompletableFuture<ScreenshotResult> {
        val future = CompletableFuture<ScreenshotResult>()

        val wasDrawingEnabled = if (hideOverlay) {
            val enabled = overlayController.isDrawingEnabled()
            overlayController.setDrawingEnabled(false)
            enabled
        } else {
            true
        }

        try {
            val bridgeFuture = bridge.takeScreenshot()

            val timeoutRunnable = Runnable {
                bridgeFuture.completeExceptionally(
                    TimeoutException("Screenshot timed out after ${timeoutMs}ms")
                )
            }
            val timeoutHandler = Handler(Looper.getMainLooper())
            timeoutHandler.postDelayed(timeoutRunnable, timeoutMs)

            bridgeFuture.whenComplete { data, throwable ->
                    timeoutHandler.removeCallbacks(timeoutRunnable)
                    try {
                        if (throwable != null) {
                            Log.e(TAG, "Screenshot failed: ${throwable.message}")
                            future.complete(ScreenshotResult.Failure("Screenshot failed: ${throwable.message}"))
                        } else {
                            when (data) {
                                is AccessibilityServiceBridge.ScreenshotData.Success -> {
                                    future.complete(ScreenshotResult.Success(data.base64Png))
                                }
                                is AccessibilityServiceBridge.ScreenshotData.Error -> {
                                    future.complete(ScreenshotResult.Failure(data.message))
                                }
                            }
                        }
                    } finally {
                        if (hideOverlay) {
                            overlayController.setDrawingEnabled(wasDrawingEnabled)
                        }
                    }
                }
        } catch (e: Exception) {
            Log.e(TAG, "Error taking screenshot", e)
            future.complete(ScreenshotResult.Failure("Failed to take screenshot: ${e.message}"))
            if (hideOverlay) {
                overlayController.setDrawingEnabled(wasDrawingEnabled)
            }
        }

        return future
    }
}
