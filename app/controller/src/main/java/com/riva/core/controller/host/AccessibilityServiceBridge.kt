package com.riva.core.controller.host

import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.graphics.Rect
import android.os.Handler
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CompletableFuture

interface AccessibilityServiceBridge {
    fun getRootInActiveWindow(): AccessibilityNodeInfo?
    fun findFocus(focusType: Int): AccessibilityNodeInfo?
    fun dispatchGesture(gesture: GestureDescription, callback: GestureResultCallback?, handler: Handler?): Boolean
    fun performGlobalAction(action: Int): Boolean
    fun takeScreenshot(): CompletableFuture<ScreenshotData>
    fun getWindows(): List<AccessibilityWindowInfo>
    fun getScreenBounds(): Rect
    fun getDisplayMetrics(): DisplayMetrics
    fun getAppName(packageName: String): String?

    sealed class ScreenshotData {
        data class Success(val base64Png: String) : ScreenshotData()
        data class Error(val message: String) : ScreenshotData()
    }
}
