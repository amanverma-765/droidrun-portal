package com.droidrun.portal.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.droidrun.portal.R
import com.droidrun.portal.api.ActionDispatcher
import com.droidrun.portal.api.ApiHandler
import com.droidrun.portal.autoaccept.AutoAcceptGate
import com.droidrun.portal.autoaccept.MediaProjectionAutoAccept
import com.droidrun.portal.autoaccept.PackageInstallerAutoAccept
import com.droidrun.portal.config.ConfigManager
import com.droidrun.portal.events.EventHub
import com.droidrun.portal.input.DroidrunKeyboardHostAdapter
import com.droidrun.portal.input.DroidrunKeyboardIME
import com.droidrun.portal.server.PortalWebSocketServer
import com.droidrun.portal.server.ReverseConnectionService
import com.droidrun.portal.server.SocketServer
import com.droidrun.portal.state.StateRepository
import com.riva.core.controller.RivaController
import com.riva.core.controller.RivaControllerConfig
import com.riva.core.controller.host.AccessibilityServiceBridge
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

@SuppressLint("AccessibilityPolicy")
class DroidrunAccessibilityService : AccessibilityService(),
    AccessibilityServiceBridge,
    ConfigManager.ConfigChangeListener {

    companion object {
        const val TAG = "DroidrunAccessibility"
        @Volatile
        private var instance: DroidrunAccessibilityService? = null
        private const val TOAST_DEBOUNCE_MS = 60_000L
        private const val AUTO_ACCEPT_FAILURE_TOAST_DEBOUNCE_MS = 10_000L

        fun getInstance(): DroidrunAccessibilityService? = instance
    }

    private val screenBounds = Rect()
    private lateinit var configManager: ConfigManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastWebSocketServerToastAtMs = 0L
    private var lastAutoAcceptFailureToastAtMs = 0L

    // SDK Controller
    private var controller: RivaController? = null

    // Servers
    private lateinit var actionDispatcher: ActionDispatcher
    private var socketServer: SocketServer? = null
    private var websocketServer: PortalWebSocketServer? = null

    // Screenshot executor (used by bridge)
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    // App name cache for bridge
    private val appNameCache = HashMap<String, String?>()

    override fun onCreate() {
        super.onCreate()
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val windowMetrics = windowManager.currentWindowMetrics
        val bounds = windowMetrics.bounds
        screenBounds.set(0, 0, bounds.width(), bounds.height())

        // Initialize ConfigManager
        configManager = ConfigManager.getInstance(this)
        configManager.addListener(this)

        // Initialize Event System
        EventHub.init(configManager)

        // Create RivaController
        val controllerConfig = RivaControllerConfig(
            overlayVisible = configManager.overlayVisible,
            overlayOffsetY = configManager.overlayOffset,
        )
        controller = RivaController.create(
            context = this,
            bridge = this,
            keyboard = DroidrunKeyboardHostAdapter(),
            config = controllerConfig,
        )

        // Initialize SocketServer with ApiHandler
        val stateRepo = StateRepository(controller!!)
        val apiHandler = ApiHandler(
            stateRepo,
            { DroidrunKeyboardIME.getInstance() },
            { packageManager },
            {
                try {
                    packageManager.getPackageInfo(packageName, 0).versionName
                } catch (e: Exception) {
                    "unknown"
                }
            },
            this,
        )

        actionDispatcher = ActionDispatcher(apiHandler)
        socketServer = SocketServer(apiHandler, configManager, actionDispatcher)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPES_ALL_MASK
            packageNames = null
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_2_FINGER_PASSTHROUGH
            }
        }

        // Start the controller (overlay + refresh loop)
        controller?.start()

        startSocketServerIfEnabled()
        startWebSocketServerIfEnabled()

        Log.d(TAG, "Accessibility service connected and configured")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val eventPackage = event?.packageName?.toString() ?: ""
        val eventClassName = event?.className?.toString() ?: ""
        val eventType = event?.eventType ?: 0

        // Forward to controller for package/activity tracking
        controller?.onAccessibilityEvent(eventPackage, eventClassName, eventType)

        // Auto-accept MediaProjection dialog
        if (MediaProjectionAutoAccept.isMediaProjectionDialog(event, eventClassName) &&
            ReverseConnectionService.getInstance() != null &&
            configManager.screenShareAutoAcceptEnabled &&
            AutoAcceptGate.isMediaProjectionArmed()
        ) {
            val rootNode = rootInActiveWindow
            if (rootNode != null) {
                try {
                    val result = MediaProjectionAutoAccept.tryAutoAccept(rootNode, eventClassName)
                    if (result is MediaProjectionAutoAccept.AutoAcceptResult.Failed) {
                        showAutoAcceptFailedToastIfEnoughTimeIsPassed()
                    }
                } finally {
                    rootNode.recycle()
                }
            }
        }

        // Auto-accept PackageInstaller dialog
        if (PackageInstallerAutoAccept.isInstallDialog(event, eventClassName) &&
            configManager.installAutoAcceptEnabled &&
            AutoAcceptGate.isInstallArmed()
        ) {
            val rootNode = rootInActiveWindow
            if (rootNode != null) {
                try {
                    PackageInstallerAutoAccept.tryAutoAccept(rootNode, eventClassName)
                } finally {
                    rootNode.recycle()
                }
            }
        }
    }

    // ============================================================
    // AccessibilityServiceBridge implementation
    // ============================================================

    // getRootInActiveWindow(), dispatchGesture(), performGlobalAction() are inherited
    // from AccessibilityService and automatically satisfy the bridge interface.

    override fun findFocus(focusType: Int): AccessibilityNodeInfo? = super.findFocus(focusType)

    override fun takeScreenshot(): CompletableFuture<AccessibilityServiceBridge.ScreenshotData> {
        val future = CompletableFuture<AccessibilityServiceBridge.ScreenshotData>()

        try {
            super.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshotResult: ScreenshotResult) {
                        try {
                            val bitmap = Bitmap.wrapHardwareBuffer(
                                screenshotResult.hardwareBuffer,
                                screenshotResult.colorSpace,
                            )
                            if (bitmap == null) {
                                screenshotResult.hardwareBuffer.close()
                                future.complete(AccessibilityServiceBridge.ScreenshotData.Error("Failed to create bitmap"))
                                return
                            }

                            val baos = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
                            val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

                            bitmap.recycle()
                            screenshotResult.hardwareBuffer.close()
                            baos.close()

                            future.complete(AccessibilityServiceBridge.ScreenshotData.Success(base64))
                        } catch (e: Exception) {
                            Log.e(TAG, "Error processing screenshot", e)
                            try { screenshotResult.hardwareBuffer.close() } catch (_: Exception) {}
                            future.complete(AccessibilityServiceBridge.ScreenshotData.Error("Failed to process screenshot: ${e.message}"))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        val msg = when (errorCode) {
                            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "Internal error"
                            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Screenshot interval too short"
                            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Invalid display"
                            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "No accessibility access"
                            ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "Secure window"
                            else -> "Unknown error (code: $errorCode)"
                        }
                        future.complete(AccessibilityServiceBridge.ScreenshotData.Error("Screenshot failed: $msg"))
                    }
                },
            )
        } catch (e: Exception) {
            future.complete(AccessibilityServiceBridge.ScreenshotData.Error("Failed to take screenshot: ${e.message}"))
        }

        return future
    }

    override fun getWindows(): List<AccessibilityWindowInfo> = super.getWindows() ?: emptyList()

    override fun getScreenBounds(): Rect = Rect(screenBounds)

    override fun getDisplayMetrics(): DisplayMetrics = resources.displayMetrics

    override fun getAppName(packageName: String): String? {
        return appNameCache.getOrPut(packageName) {
            try {
                val pm = getPackageManager()
                val appInfo = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(appInfo).toString()
            } catch (e: Exception) {
                Log.e(TAG, "Error getting app name for $packageName: ${e.message}")
                null
            }
        }
    }

    // ============================================================
    // Public accessors for app module
    // ============================================================

    fun getController(): RivaController? = controller

    fun getActionDispatcher(): ActionDispatcher = actionDispatcher

    fun setOverlayVisible(visible: Boolean): Boolean {
        configManager.overlayVisible = visible
        controller?.setOverlayVisible(visible)
        return true
    }

    fun isOverlayVisible(): Boolean = configManager.overlayVisible

    fun setOverlayOffset(offset: Int): Boolean {
        configManager.overlayOffset = offset
        controller?.setOverlayOffsetY(offset)
        return true
    }

    fun getOverlayOffset(): Int = configManager.overlayOffset

    fun getCurrentAppliedOffset(): Int = controller?.getOverlayOffsetY() ?: 0

    fun getScreenBoundsRect(): Rect = screenBounds

    // ============================================================
    // Socket server management
    // ============================================================

    private fun startSocketServerIfEnabled() {
        if (configManager.socketServerEnabled) startSocketServer()
    }

    private fun startSocketServer() {
        socketServer?.let { server ->
            if (!server.isRunning()) {
                Thread {
                    val port = configManager.socketServerPort
                    val success = server.start(port)
                    if (success) Log.i(TAG, "Socket server started on port $port")
                    else Log.e(TAG, "Failed to start socket server on port $port")
                }.start()
            }
        }
    }

    private fun stopSocketServer() {
        socketServer?.let { server ->
            if (server.isRunning()) {
                server.stop()
                Log.i(TAG, "Socket server stopped")
            }
        }
    }

    fun getSocketServerStatus(): String {
        return socketServer?.let { server ->
            if (server.isRunning()) "Running on port ${server.getPort()}" else "Stopped"
        } ?: "Not initialized"
    }

    fun getAdbForwardCommand(): String {
        val port = configManager.socketServerPort
        return "adb forward tcp:$port tcp:$port"
    }

    fun updateSocketServerPort(port: Int): Boolean {
        if (port !in 1..65535) return false
        val server = socketServer ?: return false
        if (server.getPort() == port && server.isRunning()) return true

        val oldPort = server.getPort()
        val wasRunning = server.isRunning()
        if (wasRunning) server.stop()

        val success = server.start(port)
        if (success) {
            configManager.socketServerPort = port
            return true
        } else {
            if (wasRunning) server.start(oldPort)
            return false
        }
    }

    // WebSocket management

    private fun startWebSocketServerIfEnabled() {
        if (configManager.websocketEnabled) startWebSocketServer()
    }

    private fun startWebSocketServer() {
        try {
            if (websocketServer == null) {
                val port = configManager.websocketPort
                websocketServer = PortalWebSocketServer(
                    port, actionDispatcher, configManager,
                ) { showWebSocketServerStartedToastIfEnoughTimeIsPassed(port) }
                Thread {
                    try {
                        websocketServer?.start()
                        Log.i(TAG, "WebSocket server started on port $port")
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start WebSocket server", e)
                    }
                }.start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start WebSocket server", e)
        }
    }

    private fun stopWebSocketServer() {
        try {
            websocketServer?.stopSafely()
            websocketServer = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping WebSocket server", e)
        }
    }

    private fun showWebSocketServerStartedToastIfEnoughTimeIsPassed(port: Int) {
        val now = SystemClock.elapsedRealtime()
        if (lastWebSocketServerToastAtMs == 0L || now - lastWebSocketServerToastAtMs >= TOAST_DEBOUNCE_MS) {
            lastWebSocketServerToastAtMs = now
            mainHandler.post {
                Toast.makeText(this, getString(R.string.websocket_server_started, port), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showAutoAcceptFailedToastIfEnoughTimeIsPassed() {
        val now = SystemClock.elapsedRealtime()
        if (lastAutoAcceptFailureToastAtMs == 0L || now - lastAutoAcceptFailureToastAtMs >= AUTO_ACCEPT_FAILURE_TOAST_DEBOUNCE_MS) {
            lastAutoAcceptFailureToastAtMs = now
            mainHandler.post {
                Toast.makeText(this, getString(R.string.media_projection_auto_accept_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ============================================================
    // ConfigManager.ConfigChangeListener
    // ============================================================

    override fun onOverlayVisibilityChanged(visible: Boolean) {}
    override fun onOverlayOffsetChanged(offset: Int) {}

    override fun onSocketServerEnabledChanged(enabled: Boolean) {
        if (enabled) startSocketServer() else stopSocketServer()
    }

    override fun onSocketServerPortChanged(port: Int) {
        socketServer?.let { server ->
            val wasRunning = server.isRunning()
            if (wasRunning) server.stop()
            if (wasRunning || configManager.socketServerEnabled) {
                server.start(port)
            }
        }
    }

    override fun onWebSocketEnabledChanged(enabled: Boolean) {
        if (enabled) startWebSocketServer() else stopWebSocketServer()
    }

    override fun onWebSocketPortChanged(port: Int) {
        stopWebSocketServer()
        if (configManager.websocketEnabled) startWebSocketServer()
    }

    // ============================================================
    // Lifecycle
    // ============================================================

    override fun onInterrupt() {
        Log.d(TAG, "Accessibility service interrupted")
        controller?.shutdown()
        stopSocketServer()
        stopWebSocketServer()
        configManager.removeListener(this)
        instance = null
    }

    override fun onDestroy() {
        super.onDestroy()
        controller?.shutdown()
        stopSocketServer()
        stopWebSocketServer()
        configManager.removeListener(this)
        screenshotExecutor.shutdownNow()
        instance = null
        Log.d(TAG, "Accessibility service destroyed")
    }
}
