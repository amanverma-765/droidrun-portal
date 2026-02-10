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
import com.droidrun.portal.util.JsonBuilders
import com.droidrun.portal.state.StateRepository
import com.droidrun.portal.input.GestureController
import com.droidrun.portal.service.DroidrunAccessibilityService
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

    val forceStopAutomation = ForceStopAutomation(stateRepo, context)
    val installManager = InstallManager(getPackageManager, stateRepo, context)
    val streamApi = StreamApiHandler(context)

    // Queries
    fun ping() = ApiResponse.Success("pong")

    fun getTree(): ApiResponse {
        val elements = stateRepo.getVisibleElements()
        val json = elements.map { JsonBuilders.elementNodeToJson(it) }
        return ApiResponse.RawArray(JSONArray(json))
    }

    fun getTreeFull(filter: Boolean): ApiResponse {
        val tree = stateRepo.getFullTree(filter)
            ?: return ApiResponse.Error("No active window or root filtered out")
        return ApiResponse.Success(tree.toString())
    }

    fun getPhoneState(): ApiResponse {
        val state = stateRepo.getPhoneState()
        return ApiResponse.RawObject(JsonBuilders.phoneStateToJson(state))
    }

    fun getState(): ApiResponse {
        val elements = stateRepo.getVisibleElements()
        val treeJson = elements.map { JsonBuilders.elementNodeToJson(it) }
        val phoneStateJson = JsonBuilders.phoneStateToJson(stateRepo.getPhoneState())

        val combined = JSONObject().apply {
            put("a11y_tree", JSONArray(treeJson))
            put("phone_state", phoneStateJson)
        }
        return ApiResponse.RawObject(combined)
    }

    fun getStateFull(filter: Boolean): ApiResponse {
        val tree = stateRepo.getFullTree(filter)
            ?: return ApiResponse.Error("No active window or root filtered out")
        val phoneStateJson = JsonBuilders.phoneStateToJson(stateRepo.getPhoneState())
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

            Log.d("ApiHandler", "Found ${resolvedApps.size} raw resolved apps")

            val arr = JSONArray()

            for (resolveInfo in resolvedApps) {
                try {
                    val pkgInfo = try {
                        pm.getPackageInfo(resolveInfo.activityInfo.packageName, 0)
                    } catch (e: PackageManager.NameNotFoundException) {
                        Log.w(
                            "ApiHandler",
                            "Package not found: ${resolveInfo.activityInfo.packageName}",
                        )
                        continue
                    }

                    val label = try {
                        resolveInfo.loadLabel(pm).toString()
                    } catch (e: Exception) {
                        Log.w(
                            "ApiHandler",
                            "Label load failed for ${pkgInfo.packageName}: ${e.message}",
                        )
                        // Fallback to package name if label load fails (Samsung resource error with ARzone or something)
                        pkgInfo.packageName
                    }

                    val appInfo = resolveInfo.activityInfo.applicationInfo
                    val obj = JSONObject()

                    obj.put("packageName", pkgInfo.packageName)
                    obj.put("label", label)
                    obj.put("versionName", pkgInfo.versionName ?: JSONObject.NULL)

                    val versionCode = pkgInfo.longVersionCode
                    obj.put("versionCode", versionCode)

                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    obj.put("isSystemApp", isSystem)

                    arr.put(obj)
                } catch (e: Exception) {
                    Log.w(
                        "ApiHandler",
                        "Skipping package ${resolveInfo.activityInfo.packageName}: ${e.message}",
                    )
                }
            }

            Log.d("ApiHandler", "Returning ${arr.length()} packages")

            ApiResponse.RawArray(arr)

        } catch (e: Exception) {
            Log.e("ApiHandler", "getPackages failed", e)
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

        // Fallback to accessibility services if IME is not active or failed
        try {
            val textBytes = android.util.Base64.decode(base64Text, android.util.Base64.DEFAULT)
            val text = String(textBytes, java.nio.charset.StandardCharsets.UTF_8)

            if (stateRepo.inputText(text, clear))
                return ApiResponse.Success("input done via Accessibility (clear=$clear)")

        } catch (e: Exception) {
            Log.e("ApiHandler", "Accessibility input fallback failed: ${e.message}")
        }

        return ApiResponse.Error("input failed (IME not active and Accessibility fallback failed)")
    }

    fun keyboardClear(): ApiResponse {
        val ime = getKeyboardIME()

        if (ime != null && ime.hasInputConnection()) {
            if (ime.clearText()) {
                return ApiResponse.Success("Text cleared via IME")
            }
            Log.w(TAG, "IME clearText() failed, falling back to Accessibility")
        }

        return if (stateRepo.inputText("", clear = true)) {
            ApiResponse.Success("Text cleared via Accessibility")
        } else {
            ApiResponse.Error("Clear failed (IME not active and Accessibility fallback failed)")
        }
    }

    /**
     * Helper to check if DroidrunKeyboardIME is both available and selected as the system default.
     * Matches the pattern used in ScrcpyControlChannel.
     */
    private fun isKeyboardImeActiveAndSelected(): Boolean {
        if (!DroidrunKeyboardIME.isAvailable()) return false
        val service = DroidrunAccessibilityService.getInstance() ?: return false
        return DroidrunKeyboardIME.isSelected(service)
    }

    fun keyboardKey(keyCode: Int): ApiResponse {
        // System navigation keys - use global actions (no IME needed)
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            KeyEvent.KEYCODE_HOME -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            KeyEvent.KEYCODE_APP_SWITCH -> return performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        }

        // ENTER key: use ACTION_IME_ENTER first, then fallback to newline insertion
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val state = stateRepo.getPhoneState()
            val focusedNode = state.focusedElement

            try {
                if (focusedNode != null) {
                    if (focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                        return ApiResponse.Success("Enter performed via Accessibility")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Accessibility enter failed", e)
            } finally {
                try {
                    focusedNode?.recycle()
                } catch (_: Exception) {
                }
            }

            // Fallback: some multiline fields accept newline via ACTION_SET_TEXT
            return if (stateRepo.inputText("\n", clear = false))
                ApiResponse.Success("Newline inserted via Accessibility")
            else
                ApiResponse.Success("Enter handled (no focused element)")
        }

        // DEL key: manipulate text via accessibility
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            val state = stateRepo.getPhoneState()
            val focusedNode = state.focusedElement

            val currentText: String?
            val hintText: String?
            try {
                currentText = focusedNode?.text?.toString()
                hintText = focusedNode?.hintText?.toString()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read focused text for delete", e)
                return ApiResponse.Success("Delete handled (could not read focused text)")
            } finally {
                try {
                    focusedNode?.recycle()
                } catch (_: Exception) {
                }
            }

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

        // Forward DEL key: accessibility only
        if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            val service = DroidrunAccessibilityService.getInstance()
                ?: return ApiResponse.Success("Forward delete handled (no service)")
            service.deleteText(1, forward = true)
            return ApiResponse.Success("Forward delete handled")
        }

        // TAB key: try IME if available and selected, else use accessibility
        // If nothing is focused, just succeed silently (noop)
        if (keyCode == KeyEvent.KEYCODE_TAB) {
            if (isKeyboardImeActiveAndSelected()) {
                val keyboard = DroidrunKeyboardIME.getInstance()
                if (keyboard != null && keyboard.sendKeyEventDirect(keyCode)) {
                    return ApiResponse.Success("Tab sent via IME")
                }
            }
            // Fallback to accessibility - if it fails (nothing focused), just succeed as noop
            stateRepo.inputText("\t", clear = false)
            return ApiResponse.Success("Tab handled")
        }

        // For other keycodes: try IME first, then convert to unicode character
        if (isKeyboardImeActiveAndSelected()) {
            val keyboard = DroidrunKeyboardIME.getInstance()
            if (keyboard != null && keyboard.sendKeyEventDirect(keyCode)) {
                return ApiResponse.Success("Key event sent via IME - code: $keyCode")
            }
        }

        // Fallback: convert keycode to character using KeyEvent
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
            // Wait up to a fixed timeout
            val result =
                future.get(SCREENSHOT_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)

            if (result.startsWith("error:")) {
                ApiResponse.Error(result.substring(7))
            } else {
                // Result is Base64 string from Service.
                // decode it back to bytes to pass as Binary response.
                // In future, Service should return bytes directly to avoid this encode/decode cycle.
                // val bytes = android.util.Base64.decode(result, android.util.Base64.DEFAULT)

                // use base64 encoding to be compatible with json rpc 1.0.
                ApiResponse.Text(result)
            }
        } catch (e: java.util.concurrent.TimeoutException) {
            ApiResponse.Error("Screenshot timeout - operation took too long")
        } catch (e: Exception) {
            ApiResponse.Error("Failed to get screenshot: ${e.message}")
        }
    }

    // New Gesture Actions
    fun performTap(x: Int, y: Int): ApiResponse {
        return if (GestureController.tap(x, y)) {
            ApiResponse.Success("Tap performed at ($x, $y)")
        } else {
            ApiResponse.Error("Failed to perform tap at ($x, $y)")
        }
    }

    fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, duration: Int): ApiResponse {
        return if (GestureController.swipe(startX, startY, endX, endY, duration)) {
            ApiResponse.Success("Swipe performed")
        } else {
            ApiResponse.Error("Failed to perform swipe")
        }
    }

    fun performGlobalAction(action: Int): ApiResponse {
        return if (GestureController.performGlobalAction(action)) {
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
                        if (activityName.startsWith(".")) packageName + activityName else activityName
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
                Log.e(
                    "ApiHandler",
                    "Could not create intent for $packageName - getLaunchIntentForPackage returned null. Trying fallback.",
                )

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
                    Log.e("ApiHandler", "Fallback start failed", e2)
                    ApiResponse.Error("Could not create intent for $packageName")
                }
            }
        } catch (e: Exception) {
            Log.e("ApiHandler", "Error starting app", e)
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

        val phoneState = stateRepo.getPhoneState()
        if (phoneState.packageName == packageName) {
            GestureController.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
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
            ApiResponse.RawObject(resultJson)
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
            Log.w(TAG, "Failed to get app label for $packageName: ${e.message}")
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
