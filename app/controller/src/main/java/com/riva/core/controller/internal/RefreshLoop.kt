package com.riva.core.controller.internal

import android.os.Handler
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handler+Runnable loop that calls the scanner at a fixed interval,
 * updates NodePool, and refreshes the overlay.
 */
internal class RefreshLoop(
    private val handler: Handler,
    private val intervalMs: Long,
    private val onRefresh: () -> Unit,
) {

    companion object {
        private const val TAG = "RefreshLoop"
        private const val MIN_FRAME_TIME_MS = 16L
    }

    private val running = AtomicBoolean(false)
    private var lastUpdateTime = 0L

    private val runnable = object : Runnable {
        override fun run() {
            if (!running.get()) return

            val currentTime = System.currentTimeMillis()
            val timeSinceLastUpdate = currentTime - lastUpdateTime

            if (timeSinceLastUpdate >= MIN_FRAME_TIME_MS) {
                try {
                    onRefresh()
                } catch (e: Exception) {
                    Log.e(TAG, "Error in refresh: ${e.message}", e)
                }
                lastUpdateTime = currentTime
            }

            handler.postDelayed(this, intervalMs)
        }
    }

    fun start() {
        if (running.compareAndSet(false, true)) {
            lastUpdateTime = System.currentTimeMillis()
            handler.postDelayed(runnable, intervalMs)
            Log.d(TAG, "Refresh loop started (interval=${intervalMs}ms)")
        }
    }

    fun stop() {
        if (running.compareAndSet(true, false)) {
            handler.removeCallbacks(runnable)
            Log.d(TAG, "Refresh loop stopped")
        }
    }

    fun isRunning(): Boolean = running.get()
}
