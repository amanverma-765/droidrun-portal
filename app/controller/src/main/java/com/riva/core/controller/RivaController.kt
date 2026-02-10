package com.riva.core.controller

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.riva.core.controller.action.ActionResult
import com.riva.core.controller.action.NavigationAction
import com.riva.core.controller.action.ScrollDirection
import com.riva.core.controller.host.AccessibilityServiceBridge
import com.riva.core.controller.host.KeyboardBridge
import com.riva.core.controller.internal.AccessibilityTreeBuilder
import com.riva.core.controller.internal.ElementScanner
import com.riva.core.controller.internal.GestureDispatcher
import com.riva.core.controller.internal.NodePool
import com.riva.core.controller.internal.RefreshLoop
import com.riva.core.controller.internal.ScreenshotController
import com.riva.core.controller.internal.TextInputController
import com.riva.core.controller.model.Bounds
import com.riva.core.controller.model.DeviceState
import com.riva.core.controller.model.ScreenInfo
import com.riva.core.controller.model.UiElement
import com.riva.core.controller.overlay.OverlayController
import com.riva.core.controller.screenshot.ScreenshotResult
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

class RivaController private constructor(
    private val bridge: AccessibilityServiceBridge,
    private val config: RivaControllerConfig,
    private val scanner: ElementScanner,
    private val gestureDispatcher: GestureDispatcher,
    private val textInputController: TextInputController,
    private val screenshotController: ScreenshotController,
    val overlayController: OverlayController,
    private val nodePool: NodePool,
) {

    private lateinit var refreshLoop: RefreshLoop

    companion object {
        private const val TAG = "RivaController"

        @Volatile
        private var instance: RivaController? = null

        fun getInstance(): RivaController? = instance

        fun create(
            context: Context,
            bridge: AccessibilityServiceBridge,
            keyboard: KeyboardBridge? = null,
            config: RivaControllerConfig = RivaControllerConfig(),
        ): RivaController {
            val overlayController = OverlayController(context)
            val scanner = ElementScanner(config.minElementSize)
            val gestureDispatcher = GestureDispatcher(bridge)
            val textInputController = TextInputController(bridge, keyboard)
            val screenshotController = ScreenshotController(bridge, overlayController, config.screenshotTimeoutMs)
            val nodePool = NodePool()
            val mainHandler = Handler(Looper.getMainLooper())

            val controller = RivaController(
                bridge = bridge,
                config = config,
                scanner = scanner,
                gestureDispatcher = gestureDispatcher,
                textInputController = textInputController,
                screenshotController = screenshotController,
                overlayController = overlayController,
                nodePool = nodePool,
            )

            controller.refreshLoop = RefreshLoop(mainHandler, config.refreshIntervalMs) {
                controller.doRefresh()
            }

            instance = controller
            return controller
        }
    }

    @Volatile
    private var currentPackageName: String = ""
    @Volatile
    private var currentActivityName: String = ""
    private val isProcessing = AtomicBoolean(false)
    private val cachedElements = mutableListOf<UiElement>()
    private var cachedIndexMap: Map<Int, Int> = emptyMap()
    private val appNameCache = HashMap<String, String?>()

    // --- Lifecycle ---

    fun start() {
        if (config.overlayVisible) {
            overlayController.show()
        }
        overlayController.setOffsetY(config.overlayOffsetY)
        refreshLoop.start()
        Log.d(TAG, "RivaController started")
    }

    fun onAccessibilityEvent(packageName: String?, className: String?, eventType: Int) {
        val pkg = packageName ?: ""
        val cls = className ?: ""

        if (pkg.isNotEmpty() && pkg != currentPackageName && currentPackageName.isNotEmpty()) {
            overlayController.clear()
            synchronized(cachedElements) {
                cachedElements.clear()
            }
        }

        if (pkg.isNotEmpty()) {
            currentPackageName = pkg
        }

        // TYPE_WINDOW_STATE_CHANGED = 32
        if (eventType == 32) {
            if (cls.isNotEmpty() && !cls.startsWith("android.")) {
                currentActivityName = cls
            }
        }
    }

    fun shutdown() {
        refreshLoop.stop()
        nodePool.recycleAll()
        overlayController.hide()
        synchronized(cachedElements) {
            cachedElements.clear()
        }
        instance = null
        Log.d(TAG, "RivaController shutdown")
    }

    // --- Element Queries ---

    fun getElements(): List<UiElement> {
        synchronized(cachedElements) {
            return ArrayList(cachedElements)
        }
    }

    fun findElementByIndex(index: Int): UiElement? {
        return getElements().flattenTree().find { it.index == index }
    }

    fun findElementsByResourceId(resourceId: String): List<UiElement> {
        return getElements().flattenTree().filter { it.resourceId == resourceId }
    }

    fun findElementsByText(text: String): List<UiElement> {
        val lowerText = text.lowercase()
        return getElements().flattenTree().filter {
            it.text.lowercase().contains(lowerText) ||
                    it.contentDescription.lowercase().contains(lowerText)
        }
    }

    fun getFullTree(filterOffScreen: Boolean): JSONObject? {
        val root = bridge.getRootInActiveWindow() ?: return null
        val bounds = if (filterOffScreen) bridge.getScreenBounds() else null
        return AccessibilityTreeBuilder.buildFullAccessibilityTreeJson(root, bounds)
    }

    // --- Device State ---

    fun getDeviceState(): DeviceState {
        val focusedNode = bridge.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: bridge.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val isEditable = focusedNode?.isEditable ?: false
        val focusedText = focusedNode?.text?.toString()
        val focusedClassName = focusedNode?.className?.toString()
        val focusedResourceId = focusedNode?.viewIdResourceName
        val focusedHintText = focusedNode?.hintText?.toString()
        try { focusedNode?.recycle() } catch (_: Exception) {}

        val keyboardVisible = detectKeyboardVisibility()
        val rootNode = bridge.getRootInActiveWindow()
        val currentPackage = rootNode?.packageName?.toString()
        try { rootNode?.recycle() } catch (_: Exception) {}
        val appName = getAppName(currentPackage)

        val metrics = bridge.getDisplayMetrics()
        val screenBounds = bridge.getScreenBounds()

        return DeviceState(
            foregroundApp = appName,
            foregroundPackage = currentPackage,
            currentActivity = currentActivityName,
            keyboardVisible = keyboardVisible,
            isEditable = isEditable,
            focusedText = focusedText,
            focusedClassName = focusedClassName,
            focusedResourceId = focusedResourceId,
            focusedHintText = focusedHintText,
            screen = ScreenInfo(
                widthPx = screenBounds.width(),
                heightPx = screenBounds.height(),
                density = metrics.density,
                scaledDensity = metrics.scaledDensity,
                densityDpi = metrics.densityDpi,
                displayWidthPx = metrics.widthPixels,
                displayHeightPx = metrics.heightPixels,
            ),
        )
    }

    // --- Tap ---

    fun tap(x: Int, y: Int): ActionResult = gestureDispatcher.tap(x, y)

    fun tapElement(index: Int): ActionResult {
        val element = findElementByIndex(index) ?: return ActionResult.Failure("Element $index not found")
        return gestureDispatcher.tap(element.bounds.centerX, element.bounds.centerY)
    }

    fun tapByResourceId(resourceId: String): ActionResult {
        val element = findElementsByResourceId(resourceId).firstOrNull()
            ?: return ActionResult.Failure("Element with resourceId '$resourceId' not found")
        return gestureDispatcher.tap(element.bounds.centerX, element.bounds.centerY)
    }

    fun tapByText(text: String): ActionResult {
        val element = findElementsByText(text).firstOrNull()
            ?: return ActionResult.Failure("Element with text '$text' not found")
        return gestureDispatcher.tap(element.bounds.centerX, element.bounds.centerY)
    }

    fun longPress(x: Int, y: Int, durationMs: Long = 500): ActionResult =
        gestureDispatcher.longPress(x, y, durationMs)

    fun longPressElement(index: Int, durationMs: Long = 500): ActionResult {
        val element = findElementByIndex(index) ?: return ActionResult.Failure("Element $index not found")
        return gestureDispatcher.longPress(element.bounds.centerX, element.bounds.centerY, durationMs)
    }

    // --- Swipe / Scroll ---

    fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int = 300): ActionResult =
        gestureDispatcher.swipe(startX, startY, endX, endY, durationMs)

    fun scroll(direction: ScrollDirection, distance: Float = 0.5f, durationMs: Int = 300): ActionResult {
        val sb = bridge.getScreenBounds()
        return gestureDispatcher.scroll(
            direction, distance, durationMs,
            Bounds(sb.left, sb.top, sb.right, sb.bottom),
        )
    }

    fun scrollElement(index: Int, direction: ScrollDirection, distance: Float = 0.5f, durationMs: Int = 300): ActionResult {
        val element = findElementByIndex(index) ?: return ActionResult.Failure("Element $index not found")
        return gestureDispatcher.scrollElement(element.bounds, direction, distance, durationMs)
    }

    // --- Text Input ---

    fun typeText(text: String, clear: Boolean = false): ActionResult =
        textInputController.typeText(text, clear)

    fun clearText(): ActionResult = textInputController.clearText()

    fun deleteText(count: Int = 1, forward: Boolean = false): ActionResult =
        textInputController.deleteText(count, forward)

    fun pressEnter(): ActionResult = textInputController.pressEnter()

    fun pressKey(keyCode: Int): ActionResult = textInputController.pressKey(keyCode)

    // --- Navigation ---

    fun navigate(action: NavigationAction): ActionResult = gestureDispatcher.navigate(action)

    // --- Screenshots ---

    fun takeScreenshot(hideOverlay: Boolean = config.hideOverlayForScreenshots): CompletableFuture<ScreenshotResult> =
        screenshotController.takeScreenshot(hideOverlay)

    // --- Overlay ---

    fun setOverlayVisible(visible: Boolean): ActionResult {
        overlayController.setVisible(visible)
        return ActionResult.Success("Overlay visibility set to $visible")
    }

    fun isOverlayVisible(): Boolean = overlayController.isVisible()

    fun setOverlayOffsetY(offset: Int): ActionResult {
        overlayController.setOffsetY(offset)
        return ActionResult.Success("Overlay offset set to $offset")
    }

    fun getOverlayOffsetY(): Int = overlayController.getOffsetY()

    // --- Internal ---

    internal fun doRefresh() {
        if (!isProcessing.compareAndSet(false, true)) return

        try {
            if (currentPackageName.isEmpty()) {
                overlayController.clear()
                return
            }

            val root = bridge.getRootInActiveWindow()
            val scanResult = scanner.scan(root, bridge.getScreenBounds())

            nodePool.recyclePrevious()
            nodePool.setCurrent(scanResult.rawNodes)

            synchronized(cachedElements) {
                cachedElements.clear()
                cachedElements.addAll(scanResult.elements)
                cachedIndexMap = scanResult.indexMap
            }

            if (overlayController.isVisible() && scanResult.elements.isNotEmpty()) {
                overlayController.update(scanResult.elements)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in refresh: ${e.message}", e)
        } finally {
            isProcessing.set(false)
        }
    }

    private fun detectKeyboardVisibility(): Boolean {
        return try {
            val windows = bridge.getWindows()
            val hasInputMethod = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            windows.forEach { it.recycle() }
            hasInputMethod
        } catch (e: Exception) {
            false
        }
    }

    private fun getAppName(packageName: String?): String? {
        if (packageName == null) return null
        return appNameCache.getOrPut(packageName) {
            bridge.getAppName(packageName)
        }
    }

    private fun List<UiElement>.flattenTree(): List<UiElement> {
        val result = mutableListOf<UiElement>()
        for (element in this) {
            result.add(element)
            result.addAll(element.children.flattenTree())
        }
        return result
    }
}
