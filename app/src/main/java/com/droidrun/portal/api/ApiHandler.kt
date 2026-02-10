package com.droidrun.portal.api

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.content.Context
import com.droidrun.portal.input.DroidrunKeyboardIME
import com.droidrun.portal.state.StateRepository
import com.droidrun.portal.service.DroidrunAccessibilityService
import com.riva.core.controller.RivaController
import com.riva.core.controller.screenshot.ScreenshotResult
import com.riva.core.controller.util.JsonBuilders
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

class ApiHandler(
    private val stateRepo: StateRepository,
    private val getKeyboardIME: () -> DroidrunKeyboardIME?,
    private val getPackageManager: () -> PackageManager,
    private val appVersionProvider: () -> String,
    private val context: Context,
) {
    companion object {
        private const val SCREENSHOT_TIMEOUT_SECONDS = 5L
        private const val TAG = "ApiHandler"
        private const val ENABLE_UI_STOP_FALLBACK = true
    }

    val forceStopAutomation = ForceStopAutomation(context)
    val installManager = InstallManager(getPackageManager, stateRepo, context)
    val streamApi = StreamApiHandler(context)

    // Queries
    fun ping() = ApiResponse.Success("pong")

    fun getTree(): ApiResponse {
        val elements = stateRepo.getVisibleElements()
        val json = elements.map { JsonBuilders.uiElementToJson(it) }
        return ApiResponse.RawArray(JSONArray(json))
    }

    fun getTreeFull(filter: Boolean): ApiResponse {
        val tree = stateRepo.getFullTree(filter)
            ?: return ApiResponse.Error("No active window or root filtered out")
        return ApiResponse.RawObject(tree)
    }

    fun getPhoneState(): ApiResponse {
        val state = stateRepo.getDeviceState()
        return ApiResponse.RawObject(JsonBuilders.deviceStateToJson(state))
    }

    fun getState(): ApiResponse {
        val elements = stateRepo.getVisibleElements()
        val treeJson = elements.map { JsonBuilders.uiElementToJson(it) }
        val phoneStateJson = JsonBuilders.deviceStateToJson(stateRepo.getDeviceState())

        val combined = JSONObject().apply {
            put("a11y_tree", JSONArray(treeJson))
            put("phone_state", phoneStateJson)
        }
        return ApiResponse.RawObject(combined)
    }

    fun getStateFull(filter: Boolean): ApiResponse {
        val tree = stateRepo.getFullTree(filter)
            ?: return ApiResponse.Error("No active window or root filtered out")
        val phoneStateJson = JsonBuilders.deviceStateToJson(stateRepo.getDeviceState())
        val deviceContext = stateRepo.getDeviceContext()

        val combined = JSONObject().apply {
            put("a11y_tree", tree)
            put("phone_state", phoneStateJson)
            put("device_context", deviceContext)
        }
        return ApiResponse.RawObject(combined)
    }

    fun getVersion() = ApiResponse.Success(appVersionProvider())

    fun getPackages(): ApiResponse {
        Log.d(TAG, "getPackages called")
        return try {
            val pm = getPackageManager()
            val mainIntent =
                Intent(android.content.Intent.ACTION_MAIN, null).apply {
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                }

            val resolvedApps: List<android.content.pm.ResolveInfo> =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(mainIntent, 0)
                }

            val arr = JSONArray()

            for (resolveInfo in resolvedApps) {
                try {
                    val pkgInfo = try {
                        pm.getPackageInfo(resolveInfo.activityInfo.packageName, 0)
                    } catch (e: PackageManager.NameNotFoundException) {
                        continue
                    }

                    val label = try {
                        resolveInfo.loadLabel(pm).toString()
                    } catch (e: Exception) {
                        pkgInfo.packageName
                    }

                    val appInfo = resolveInfo.activityInfo.applicationInfo
                    val obj = JSONObject()

                    obj.put("packageName", pkgInfo.packageName)
                    obj.put("label", label)
                    obj.put("versionName", pkgInfo.versionName ?: JSONObject.NULL)
                    obj.put("versionCode", pkgInfo.longVersionCode)

                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    obj.put("isSystemApp", isSystem)

                    arr.put(obj)
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping package ${resolveInfo.activityInfo.packageName}: ${e.message}")
                }
            }

            ApiResponse.RawArray(arr)
        } catch (e: Exception) {
            Log.e(TAG, "getPackages failed", e)
            ApiResponse.Error("Failed to enumerate launchable apps: ${e.message}")
        }
    }

    // Keyboard actions
    fun keyboardInput(base64Text: String, clear: Boolean): ApiResponse {
        val ime = getKeyboardIME()
        if (ime != null) {
            if (ime.inputB64Text(base64Text, clear)) {
                return ApiResponse.Success("input done via IME (clear=$clear)")
            }
        }

        try {
            val textBytes = android.util.Base64.decode(base64Text, android.util.Base64.DEFAULT)
            val text = String(textBytes, java.nio.charset.StandardCharsets.UTF_8)

            if (stateRepo.inputText(text, clear))
                return ApiResponse.Success("input done via Accessibility (clear=$clear)")
        } catch (e: Exception) {
            Log.e(TAG, "Accessibility input fallback failed: ${e.message}")
        }

        return ApiResponse.Error("input failed (IME not active and Accessibility fallback failed)")
    }

    fun keyboardClear(): ApiResponse {
        val ime = getKeyboardIME()

        if (ime != null && ime.hasInputConnection()) {
            if (ime.clearText()) {
                return ApiResponse.Success("Text cleared via IME")
            }
        }

        return if (stateRepo.inputText("", clear = true)) {
            ApiResponse.Success("Text cleared via Accessibility")
        } else {
            ApiResponse.Error("Clear failed (IME not active and Accessibility fallback failed)")
        }
    }

    private fun isKeyboardImeActiveAndSelected(): Boolean {
        if (!DroidrunKeyboardIME.isAvailable()) return false
        val service = DroidrunAccessibilityService.getInstance() ?: return false
        return DroidrunKeyboardIME.isSelected(service)
    }

    fun keyboardKey(keyCode: Int): ApiResponse {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            KeyEvent.KEYCODE_HOME -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            KeyEvent.KEYCODE_APP_SWITCH -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        }

        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val service = DroidrunAccessibilityService.getInstance()
            val focusedNode = service?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

            try {
                if (focusedNode != null) {
                    if (focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                        return ApiResponse.Success("Enter performed via Accessibility")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Accessibility enter failed", e)
            } finally {
                try { focusedNode?.recycle() } catch (_: Exception) {}
            }

            return if (stateRepo.inputText("\n", clear = false))
                ApiResponse.Success("Newline inserted via Accessibility")
            else
                ApiResponse.Success("Enter handled (no focused element)")
        }

        if (keyCode == KeyEvent.KEYCODE_DEL) {
            val state = stateRepo.getDeviceState()
            val currentText = state.focusedText
            val hintText = state.focusedHintText

            val effectiveText =
                if (!hintText.isNullOrEmpty() && currentText == hintText) "" else currentText.orEmpty()

            if (effectiveText.isEmpty())
                return ApiResponse.Success("Delete noop (field is empty)")

            val updatedText = effectiveText.dropLast(1)
            return if (stateRepo.inputText(updatedText, clear = true))
                ApiResponse.Success("Delete performed via Accessibility")
            else
                ApiResponse.Success("Delete handled")
        }

        if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            val controller = RivaController.getInstance()
                ?: return ApiResponse.Success("Forward delete handled (no controller)")
            controller.deleteText(1, forward = true)
            return ApiResponse.Success("Forward delete handled")
        }

        if (keyCode == KeyEvent.KEYCODE_TAB) {
            if (isKeyboardImeActiveAndSelected()) {
                val keyboard = DroidrunKeyboardIME.getInstance()
                if (keyboard != null && keyboard.sendKeyEventDirect(keyCode)) {
                    return ApiResponse.Success("Tab sent via IME")
                }
            }
            stateRepo.inputText("\t", clear = false)
            return ApiResponse.Success("Tab handled")
        }

        if (isKeyboardImeActiveAndSelected()) {
            val keyboard = DroidrunKeyboardIME.getInstance()
            if (keyboard != null && keyboard.sendKeyEventDirect(keyCode)) {
                return ApiResponse.Success("Key event sent via IME - code: $keyCode")
            }
        }

        val keyEvent = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val unicodeChar = keyEvent.getUnicodeChar(0)

        if (unicodeChar > 0) {
            val char = unicodeChar.toChar()
            return if (stateRepo.inputText(char.toString(), clear = false))
                ApiResponse.Success("Character '$char' inserted via Accessibility")
            else
                ApiResponse.Error("Failed to insert character")
        }

        return ApiResponse.Error("Unsupported key code: $keyCode (no unicode mapping and IME not available)")
    }

    // Overlay
    fun setOverlayOffset(offset: Int): ApiResponse {
        return if (stateRepo.setOverlayOffset(offset)) {
            ApiResponse.Success("Overlay offset updated to $offset")
        } else {
            ApiResponse.Error("Failed to update overlay offset")
        }
    }

    fun setOverlayVisible(visible: Boolean): ApiResponse {
        return if (stateRepo.setOverlayVisible(visible)) {
            ApiResponse.Success("Overlay visibility set to $visible")
        } else {
            ApiResponse.Error("Failed to set overlay visibility")
        }
    }

    fun setSocketPort(port: Int): ApiResponse {
        return if (stateRepo.updateSocketServerPort(port)) {
            ApiResponse.Success("Socket server port updated to $port")
        } else {
            ApiResponse.Error("Failed to update socket server port to $port (bind failed or invalid)")
        }
    }

    fun getScreenshot(hideOverlay: Boolean): ApiResponse {
        return try {
            val future = stateRepo.takeScreenshot(hideOverlay)
            val result = future.get(SCREENSHOT_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)

            when (result) {
                is ScreenshotResult.Success -> ApiResponse.Text(result.base64Png)
                is ScreenshotResult.Failure -> ApiResponse.Error(result.reason)
            }
        } catch (e: java.util.concurrent.TimeoutException) {
            ApiResponse.Error("Screenshot timeout - operation took too long")
        } catch (e: Exception) {
            ApiResponse.Error("Failed to get screenshot: ${e.message}")
        }
    }

    // Gesture Actions via RivaController
    fun performTap(x: Int, y: Int): ApiResponse {
        val controller = RivaController.getInstance()
            ?: return ApiResponse.Error("Controller not available")
        val result = controller.tap(x, y)
        return if (result.isSuccess) {
            ApiResponse.Success("Tap performed at ($x, $y)")
        } else {
            ApiResponse.Error("Failed to perform tap at ($x, $y)")
        }
    }

    fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Int): ApiResponse {
        val controller = RivaController.getInstance()
            ?: return ApiResponse.Error("Controller not available")
        val result = controller.swipe(startX, startY, endX, endY, duration)
        return if (result.isSuccess) {
            ApiResponse.Success("Swipe performed")
        } else {
            ApiResponse.Error("Failed to perform swipe")
        }
    }

    fun performGlobalAction(action: Int): ApiResponse {
        val service = DroidrunAccessibilityService.getInstance()
            ?: return ApiResponse.Error("Service not available")
        return if (service.performGlobalAction(action)) {
            ApiResponse.Success("Global action $action performed")
        } else {
            ApiResponse.Error("Failed to perform global action $action")
        }
    }

    fun startApp(packageName: String, activityName: String? = null): ApiResponse {
        val service = DroidrunAccessibilityService.getInstance()
            ?: return ApiResponse.Error("Accessibility Service not available")

        return try {
            val intent = if (!activityName.isNullOrEmpty() && activityName != "null") {
                Intent().apply {
                    setClassName(
                        packageName,
                        if (activityName.startsWith(".")) packageName + activityName else activityName,
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                service.packageManager.getLaunchIntentForPackage(packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }

            if (intent != null) {
                service.startActivity(intent)
                ApiResponse.Success("Started app $packageName")
            } else {
                try {
                    val fallbackIntent = Intent(Intent.ACTION_MAIN)
                    fallbackIntent.addCategory(Intent.CATEGORY_LAUNCHER)
                    fallbackIntent.setPackage(packageName)
                    fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

                    if (fallbackIntent.resolveActivity(service.packageManager) != null) {
                        service.startActivity(fallbackIntent)
                        ApiResponse.Success("Started app $packageName (fallback)")
                    } else {
                        ApiResponse.Error("Could not create intent for $packageName")
                    }
                } catch (e2: Exception) {
                    ApiResponse.Error("Could not create intent for $packageName")
                }
            }
        } catch (e: Exception) {
            ApiResponse.Error("Error starting app: ${e.message}")
        }
    }

    fun stopApp(packageName: String): ApiResponse {
        if (packageName.isBlank()) {
            return ApiResponse.Error("Missing required param: 'package'")
        }
        if (packageName == context.packageName) {
            return ApiResponse.Error("Refusing to stop Droidrun Portal")
        }

        val pm = getPackageManager()
        val appLabel = getAppLabel(packageName)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            return ApiResponse.Error("Package not installed: $packageName")
        }

        val granted =
            context.checkSelfPermission(Manifest.permission.KILL_BACKGROUND_PROCESSES) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return ApiResponse.Error("Missing permission: KILL_BACKGROUND_PROCESSES")
        }

        val state = stateRepo.getDeviceState()
        if (state.foregroundPackage == packageName) {
            val service = DroidrunAccessibilityService.getInstance()
            service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }

        var killError: String? = null
        val killSuccess = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.killBackgroundProcesses(packageName)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping app", e)
            killError = e.message
            false
        }

        val uiResult = if (ENABLE_UI_STOP_FALLBACK) {
            forceStopAutomation.tryForceStopViaSettings(packageName, appLabel)
        } else {
            ForceStopAutomation.ForceStopUiResult(attempted = false, success = false, reason = "ui_disabled")
        }

        val overallSuccess = if (uiResult.attempted) uiResult.success else killSuccess
        val resultJson = JSONObject().apply {
            put("message", "Stop requested for $packageName")
            put("killBackgroundProcesses", killSuccess)
            put("killError", killError ?: JSONObject.NULL)
            put("uiAttempted", uiResult.attempted)
            put("uiSuccess", uiResult.success)
            put("uiReason", uiResult.reason ?: JSONObject.NULL)
            put("overallSuccess", overallSuccess)
        }

        return if (overallSuccess) {
            ApiResponse.RawObject(resultJson)
        } else {
            ApiResponse.Error(resultJson.toString())
        }
    }

    fun getTime(): ApiResponse {
        return ApiResponse.Success(System.currentTimeMillis())
    }

    private fun getAppLabel(packageName: String): String? {
        return try {
            val pm = getPackageManager()
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            null
        }
    }

    // Delegation to InstallManager
    fun installApp(
        apkStream: InputStream,
        hideOverlay: Boolean = false,
        expectedSizeBytes: Long = -1L,
    ): ApiResponse = installManager.installApp(apkStream, hideOverlay, expectedSizeBytes)

    fun installFromUrls(urls: List<String>, hideOverlay: Boolean = false): ApiResponse =
        installManager.installFromUrls(urls, hideOverlay)

    // Delegation to StreamApiHandler
    fun startStream(params: JSONObject): ApiResponse = streamApi.startStream(params)
    fun stopStream(graceful: Boolean = false): ApiResponse = streamApi.stopStream(graceful)
    fun handleWebRtcAnswer(sdp: String): ApiResponse = streamApi.handleWebRtcAnswer(sdp)
    fun handleWebRtcIce(candidateSdp: String, sdpMid: String, sdpMLineIndex: Int): ApiResponse =
        streamApi.handleWebRtcIce(candidateSdp, sdpMid, sdpMLineIndex)
    fun handleWebRtcOffer(sdp: String, sessionId: String): ApiResponse =
        streamApi.handleWebRtcOffer(sdp, sessionId)
}
