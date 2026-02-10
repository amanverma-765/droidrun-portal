package com.droidrun.portal.api

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.droidrun.portal.service.DroidrunAccessibilityService
import java.util.Locale

/**
 * UI automation for force-stopping apps via Settings.
 * Scans the accessibility tree directly (needs raw AccessibilityNodeInfo for ACTION_CLICK).
 */
class ForceStopAutomation(
    private val context: Context,
) {
    companion object {
        private const val TAG = "ForceStopAutomation"
    }

    internal data class ForceStopUiResult(
        val attempted: Boolean,
        val success: Boolean,
        val reason: String?,
    )

    /** Lightweight node wrapper that holds the raw nodeInfo for click actions. */
    private data class FsNode(
        val nodeInfo: AccessibilityNodeInfo,
        val rect: Rect,
        val text: String,
        val className: String,
        val parent: FsNode? = null,
        val children: MutableList<FsNode> = mutableListOf(),
    )

    private enum class ForceStopButtonState {
        CLICKED, DISABLED, NOT_FOUND, NOT_READY, CLICK_FAILED,
    }

    internal fun tryForceStopViaSettings(packageName: String, appLabel: String?): ForceStopUiResult {
        val service = DroidrunAccessibilityService.getInstance()
            ?: return ForceStopUiResult(false, false, "service_unavailable")
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            return ForceStopUiResult(true, false, "open_settings_failed")
        }

        val screenReady = waitForUiAction(3000L, 250L) {
            val elements = scanCurrentTree()
            isForceStopConfirmDialogVisible(elements) ||
                isAppInfoScreenVisible(elements, appLabel, packageName)
        }
        if (!screenReady) {
            logUiSnapshot("force_stop_screen_not_ready")
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return ForceStopUiResult(true, false, "screen_not_ready")
        }

        val dialogAlreadyVisible = waitForUiAction(1500L, 200L) {
            isForceStopConfirmDialogVisible(scanCurrentTree())
        }
        if (dialogAlreadyVisible) {
            val confirmed = waitForUiAction(4000L, 250L) { tryClickForceStopConfirm() }
            if (!confirmed) logUiSnapshot("force_stop_confirm_not_found")
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return ForceStopUiResult(true, confirmed, if (confirmed) "confirm_clicked" else "confirm_not_found")
        }

        var buttonState = ForceStopButtonState.NOT_FOUND
        val buttonDeadline = SystemClock.elapsedRealtime() + 2500L
        while (SystemClock.elapsedRealtime() < buttonDeadline) {
            buttonState = evaluateForceStopButtonState(appLabel, packageName)
            if (buttonState == ForceStopButtonState.CLICKED || buttonState == ForceStopButtonState.DISABLED) break
            SystemClock.sleep(300L)
        }

        if (buttonState == ForceStopButtonState.DISABLED) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return ForceStopUiResult(true, true, "force_stop_disabled")
        }

        if (buttonState != ForceStopButtonState.CLICKED) {
            val confirmed = waitForUiAction(1000L, 200L) { tryClickForceStopConfirm() }
            if (confirmed) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                return ForceStopUiResult(true, true, "confirm_clicked")
            }
            val openVisible = isOpenButtonVisible(scanCurrentTree())
            if (openVisible) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                return ForceStopUiResult(true, true, "force_stop_unavailable")
            }
            logUiSnapshot("force_stop_button_not_found")
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return ForceStopUiResult(true, false, "force_stop_button_not_found")
        }

        val confirmed = waitForUiAction(4000L, 250L) { tryClickForceStopConfirm() }
        if (!confirmed) logUiSnapshot("force_stop_confirm_not_found")
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        return ForceStopUiResult(true, confirmed, if (confirmed) "confirm_clicked" else "confirm_not_found")
    }

    // ---- Tree scanning ----

    /** Scans the current accessibility tree into a flat list of FsNodes. */
    private fun scanCurrentTree(): List<FsNode> {
        val root = DroidrunAccessibilityService.getInstance()?.rootInActiveWindow ?: return emptyList()
        val all = mutableListOf<FsNode>()
        try {
            buildFsTree(root, null, all)
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning tree: ${e.message}", e)
        }
        // Don't recycle root — the FsNodes hold references to nodeInfo copies
        return all
    }

    private fun buildFsTree(
        node: AccessibilityNodeInfo,
        parent: FsNode?,
        flatList: MutableList<FsNode>,
    ): FsNode? {
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val text = node.text?.toString() ?: ""
        val contentDesc = node.contentDescription?.toString() ?: ""
        val className = node.className?.toString() ?: ""

        val displayText = when {
            text.isNotEmpty() -> text
            contentDesc.isNotEmpty() -> contentDesc
            else -> className.substringAfterLast('.')
        }

        val fsNode = FsNode(
            nodeInfo = node,
            rect = rect,
            text = displayText,
            className = className.substringAfterLast('.'),
            parent = parent,
        )
        parent?.children?.add(fsNode)
        flatList.add(fsNode)

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            buildFsTree(child, fsNode, flatList)
        }

        return fsNode
    }

    // ---- Automation logic (same as before but using FsNode) ----

    private fun evaluateForceStopButtonState(appLabel: String?, packageName: String): ForceStopButtonState {
        val elements = scanCurrentTree()
        if (isForceStopConfirmDialogVisible(elements)) return ForceStopButtonState.NOT_READY
        if (!isAppInfoScreenVisible(elements, appLabel, packageName)) return ForceStopButtonState.NOT_READY
        val button = findForceStopButton(elements) ?: return ForceStopButtonState.NOT_FOUND
        if (!button.nodeInfo.isEnabled) return ForceStopButtonState.DISABLED
        return if (button.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            ForceStopButtonState.CLICKED
        } else {
            ForceStopButtonState.CLICK_FAILED
        }
    }

    private fun tryClickForceStopConfirm(): Boolean {
        val elements = scanCurrentTree()
        if (!isForceStopConfirmDialogVisible(elements)) return false
        val dialogButton = findDialogPositiveButton(elements)
        if (dialogButton != null && dialogButton.nodeInfo.isEnabled) {
            return dialogButton.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!isEnglishLocale()) return false
        val button = findBestClickableMatch(elements, listOf("force stop", "force-stop", "ok", "yes", "confirm"))
        if (button != null && button.nodeInfo.isEnabled) {
            return button.nodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    private fun isForceStopConfirmDialogVisible(elements: List<FsNode>): Boolean {
        var hasDialogText = false
        var hasButtons = false
        var hasButtonPanel = false
        for (element in elements) {
            val viewId = element.nodeInfo.viewIdResourceName.orEmpty()
            if (viewId == "com.android.settings:id/alertTitle" ||
                viewId == "android:id/alertTitle" ||
                viewId == "android:id/message"
            ) hasDialogText = true
            if (viewId == "android:id/button1" || viewId == "android:id/button2") hasButtons = true
            if (viewId == "com.android.settings:id/buttonPanel" ||
                viewId == "android:id/buttonPanel"
            ) hasButtonPanel = true
        }
        if (hasButtons && (hasDialogText || hasButtonPanel)) return true

        val dialogButtons = findDialogButtonRow(elements)
        if (dialogButtons.size < 2) return false

        val screenWidth = elements.maxOfOrNull { it.rect.right }?.toFloat()?.coerceAtLeast(1f) ?: return false
        val screenHeight = elements.maxOfOrNull { it.rect.bottom }?.toFloat()?.coerceAtLeast(1f) ?: return false
        var left = dialogButtons.minOf { it.rect.left }
        var top = dialogButtons.minOf { it.rect.top }
        var right = dialogButtons.maxOf { it.rect.right }
        var bottom = dialogButtons.maxOf { it.rect.bottom }

        val buttonsTop = top
        val horizontalMargin = (screenWidth * 0.08f).toInt()
        val titleCandidates = elements.filter { element ->
            if (!element.className.contains("TextView", ignoreCase = true)) return@filter false
            if (element.text.isBlank()) return@filter false
            if (element.rect.bottom > buttonsTop) return@filter false
            element.rect.right >= left - horizontalMargin && element.rect.left <= right + horizontalMargin
        }
        if (titleCandidates.isEmpty()) return false
        left = minOf(left, titleCandidates.minOf { it.rect.left })
        top = minOf(top, titleCandidates.minOf { it.rect.top })
        right = maxOf(right, titleCandidates.maxOf { it.rect.right })
        bottom = maxOf(bottom, titleCandidates.maxOf { it.rect.bottom })

        val heightRatio = (bottom - top).toFloat() / screenHeight
        val widthRatio = (right - left).toFloat() / screenWidth
        val leftMargin = left.toFloat() / screenWidth
        val rightMargin = (screenWidth - right).toFloat() / screenWidth
        if (heightRatio !in 0.12f..0.6f) return false
        if (widthRatio !in 0.3f..0.95f) return false
        if (leftMargin < 0.05f || rightMargin < 0.05f) return false

        return true
    }

    private fun findDialogButtonRow(elements: List<FsNode>): List<FsNode> {
        val screenWidth = elements.maxOfOrNull { it.rect.right }?.toFloat()?.coerceAtLeast(1f) ?: return emptyList()
        val screenHeight = elements.maxOfOrNull { it.rect.bottom }?.toFloat()?.coerceAtLeast(1f) ?: return emptyList()
        val minButtonWidth = screenWidth * 0.12f
        val minButtonHeight = screenHeight * 0.03f
        val candidates = elements.filter { element ->
            val isButtonClass = element.className.contains("Button", ignoreCase = true)
            (element.nodeInfo.isClickable || isButtonClass) &&
                element.rect.width() >= minButtonWidth && element.rect.height() >= minButtonHeight
        }
        if (candidates.isEmpty()) return emptyList()
        val tolerance = screenHeight * 0.04f
        val rows = mutableListOf<MutableList<FsNode>>()
        for (candidate in candidates) {
            val centerY = candidate.rect.centerY().toFloat()
            val row = rows.firstOrNull { group ->
                kotlin.math.abs(group.first().rect.centerY().toFloat() - centerY) <= tolerance
            }
            if (row != null) row.add(candidate) else rows.add(mutableListOf(candidate))
        }
        return rows.filter { it.size >= 2 }
            .maxByOrNull { row ->
                val span = (row.maxOf { it.rect.right } - row.minOf { it.rect.left }).toFloat()
                span + row.first().rect.centerY().toFloat()
            } ?: emptyList()
    }

    private fun isAppInfoScreenVisible(elements: List<FsNode>, appLabel: String?, packageName: String): Boolean {
        if (isForceStopConfirmDialogVisible(elements)) return true
        val hasForceStopText = if (isEnglishLocale()) {
            elements.any { e ->
                val t = e.text.lowercase()
                val d = e.nodeInfo.contentDescription?.toString()?.lowercase().orEmpty()
                t.contains("force stop") || d.contains("force stop")
            }
        } else false
        val labelVisible = isAppLabelVisible(elements, appLabel, packageName)
        val hasForceStopButton = findForceStopButton(elements) != null
        if (!labelVisible) return false
        return if (isEnglishLocale()) hasForceStopText && hasForceStopButton else hasForceStopButton
    }

    private fun isAppLabelVisible(elements: List<FsNode>, appLabel: String?, packageName: String): Boolean {
        val label = appLabel?.trim().orEmpty().lowercase()
        return elements.any { element ->
            val text = element.text.lowercase()
            val desc = element.nodeInfo.contentDescription?.toString()?.lowercase().orEmpty()
            (label.length >= 3 && (text.contains(label) || desc.contains(label))) ||
                text.contains(packageName) || desc.contains(packageName)
        }
    }

    private fun findForceStopButton(elements: List<FsNode>): FsNode? {
        val idMatches = listOf("force_stop", "force_stop_button", "button_force_stop", "forceStop")
        for (element in elements) {
            val viewId = element.nodeInfo.viewIdResourceName.orEmpty()
            if (idMatches.any { viewId.contains(it, ignoreCase = true) }) return element
        }
        if (isEnglishLocale()) {
            val textMatch = findClickableForText(elements, listOf("force stop", "force-stop"))
            if (textMatch != null) return textMatch
        }
        findSettingsActionButton(elements)?.let { return it }
        findActionRowForceStopFallback(elements)?.let { return it }
        if (!isEnglishLocale()) return null
        return findBestClickableMatch(elements, listOf("force stop", "force-stop"))
    }

    private fun findClickableForText(elements: List<FsNode>, needles: List<String>): FsNode? {
        val matches = elements.filter { element ->
            val t = element.text.lowercase()
            val d = element.nodeInfo.contentDescription?.toString()?.lowercase().orEmpty()
            needles.any { t.contains(it) || d.contains(it) }
        }
        for (match in matches) {
            val ancestor = findClickableAncestor(match)
            if (ancestor != null) return ancestor
            val containing = elements.filter { it.nodeInfo.isClickable && it.rect.contains(match.rect) }
            if (containing.isNotEmpty()) return containing.minBy { it.rect.width() * it.rect.height() }
        }
        return null
    }

    private fun findClickableAncestor(node: FsNode, maxDepth: Int = 6): FsNode? {
        var current = node.parent
        var depth = 0
        while (current != null && depth < maxDepth) {
            if (current.nodeInfo.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun findSettingsActionButton(elements: List<FsNode>): FsNode? {
        val candidates = mutableMapOf<Int, FsNode>()
        for (element in elements) {
            val viewId = element.nodeInfo.viewIdResourceName.orEmpty()
            if (viewId.startsWith("android:id/button")) continue
            val index = settingsButtonIndex(viewId) ?: continue
            candidates[index] = element
        }
        if (candidates.isEmpty()) return null
        val maxIndex = candidates.keys.maxOrNull() ?: return null
        return if (maxIndex >= 3) candidates[maxIndex] else null
    }

    private fun findActionRowForceStopFallback(elements: List<FsNode>): FsNode? {
        if (elements.isEmpty()) return null
        val screenWidth = elements.maxOf { it.rect.right }.toFloat().coerceAtLeast(1f)
        val screenHeight = elements.maxOf { it.rect.bottom }.toFloat().coerceAtLeast(1f)
        val candidates = elements.filter { e ->
            e.nodeInfo.isClickable && e.rect.width() >= screenWidth * 0.2f && e.rect.height() >= screenHeight * 0.05f
        }
        if (candidates.isEmpty()) return null
        val tolerance = screenHeight * 0.08f
        val groups = mutableListOf<MutableList<FsNode>>()
        for (c in candidates) {
            val cy = c.rect.centerY().toFloat()
            val g = groups.firstOrNull { kotlin.math.abs(it.first().rect.centerY().toFloat() - cy) <= tolerance }
            if (g != null) g.add(c) else groups.add(mutableListOf(c))
        }
        val bestGroup = groups.filter { it.size >= 3 }.maxByOrNull { g ->
            (g.maxOf { it.rect.right } - g.minOf { it.rect.left }).toFloat()
        } ?: return null
        val span = (bestGroup.maxOf { it.rect.right } - bestGroup.minOf { it.rect.left }).toFloat()
        if (span < screenWidth * 0.6f) return null
        return bestGroup.maxByOrNull { it.rect.right }
    }

    private fun settingsButtonIndex(viewId: String): Int? {
        val prefix = ":id/button"
        val idx = viewId.lastIndexOf(prefix)
        if (idx == -1) return null
        val suffix = viewId.substring(idx + prefix.length)
        if (suffix.isEmpty()) return null
        val digit = suffix.trim().toIntOrNull() ?: return null
        return if (digit in 1..4) digit else null
    }

    private fun isOpenButtonVisible(elements: List<FsNode>): Boolean {
        for (element in elements) {
            val viewId = element.nodeInfo.viewIdResourceName.orEmpty()
            if (listOf("launch", "open").any { viewId.contains(it, ignoreCase = true) }) return true
            if (isEnglishLocale()) {
                val t = element.text.lowercase()
                val d = element.nodeInfo.contentDescription?.toString()?.lowercase().orEmpty()
                if (t == "open" || d == "open") return true
            }
        }
        return false
    }

    private fun isEnglishLocale(): Boolean = Locale.getDefault().language.equals("en", ignoreCase = true)

    private fun findDialogPositiveButton(elements: List<FsNode>): FsNode? {
        val byId = findBestClickableById(elements, listOf("android:id/button1", "com.android.settings:id/button1"))
        if (byId != null) return byId
        val row = findDialogButtonRow(elements)
        val rightmost = row.maxByOrNull { it.rect.right } ?: return null
        val ancestor = if (rightmost.nodeInfo.isClickable) null else findClickableAncestor(rightmost)
        return ancestor ?: rightmost
    }

    private fun waitForUiAction(timeoutMs: Long, intervalMs: Long, action: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (action()) return true
            SystemClock.sleep(intervalMs)
        }
        return false
    }

    private fun findBestClickableMatch(elements: List<FsNode>, needles: List<String>): FsNode? {
        var best: FsNode? = null
        var bestScore = Int.MAX_VALUE
        for (element in elements) {
            if (!element.nodeInfo.isClickable) continue
            val t = element.text.lowercase()
            val d = element.nodeInfo.contentDescription?.toString()?.lowercase().orEmpty()
            for (needle in needles) {
                val score = scoreStringMatch(t, needle) ?: scoreStringMatch(d, needle)
                if (score != null && score < bestScore) { best = element; bestScore = score }
            }
        }
        return best
    }

    private fun findBestClickableById(elements: List<FsNode>, viewIdMatches: List<String>): FsNode? {
        for (element in elements) {
            if (!element.nodeInfo.isClickable) continue
            val viewId = element.nodeInfo.viewIdResourceName ?: continue
            if (viewIdMatches.any { viewId.equals(it, ignoreCase = true) || viewId.endsWith(it) }) return element
        }
        return null
    }

    private fun logUiSnapshot(reason: String) {
        val elements = scanCurrentTree()
        val sb = StringBuilder()
        var lines = 0
        for (element in elements) {
            val text = element.text.trim()
            val desc = element.nodeInfo.contentDescription?.toString()?.trim().orEmpty()
            val viewId = element.nodeInfo.viewIdResourceName?.trim().orEmpty()
            if (text.isEmpty() && desc.isEmpty() && viewId.isEmpty()) continue
            sb.append("[").append(element.className).append("] ")
            if (text.isNotEmpty()) sb.append("text='").append(text).append("' ")
            if (desc.isNotEmpty()) sb.append("desc='").append(desc).append("' ")
            if (viewId.isNotEmpty()) sb.append("id='").append(viewId).append("' ")
            sb.append("rect=").append(element.rect.toShortString()).append('\n')
            lines++
            if (lines >= 80) break
        }
        Log.d(TAG, "UI snapshot reason=$reason total=${elements.size} listed=$lines\n$sb")
    }

    private fun scoreStringMatch(haystack: String, needle: String): Int? {
        if (haystack.isEmpty()) return null
        if (haystack == needle) return 0
        if (haystack.contains(needle)) return 10 + (haystack.length - needle.length)
        return null
    }
}
