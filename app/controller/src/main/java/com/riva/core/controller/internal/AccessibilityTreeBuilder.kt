package com.riva.core.controller.internal

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds comprehensive JSON representations of the full accessibility tree.
 * Moved from app module's accessibility/ package.
 */
internal object AccessibilityTreeBuilder {

    private const val VISIBILITY_THRESHOLD = 0.01f

    fun buildFullAccessibilityTreeJson(
        node: AccessibilityNodeInfo,
        screenBounds: Rect? = null,
    ): JSONObject? {
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val nodePassesFilter = if (screenBounds != null) {
            getVisiblePercentage(rect, screenBounds) >= VISIBILITY_THRESHOLD
        } else {
            true
        }

        // Process children FIRST (before deciding on this node)
        val childrenArray = JSONArray()
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val childJson = buildFullAccessibilityTreeJson(child, screenBounds)
                if (childJson != null) {
                    childrenArray.put(childJson)
                }
            } catch (e: Exception) {
                try { child.recycle() } catch (_: Exception) {}
            }
        }

        // Parent preservation: keep if passes filter OR has valid children
        if (!nodePassesFilter && childrenArray.length() == 0) {
            node.recycle()
            return null
        }

        val result = JSONObject().apply {
            put("resourceId", node.viewIdResourceName ?: "")
            put("className", node.className?.toString() ?: "")
            put("packageName", node.packageName?.toString() ?: "")

            put("text", node.text?.toString() ?: "")
            put("contentDescription", node.contentDescription?.toString() ?: "")
            put("hint", node.hintText?.toString() ?: "")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                put("stateDescription", node.stateDescription?.toString() ?: "")
            }
            put("tooltipText", node.tooltipText?.toString() ?: "")
            put("paneTitle", node.paneTitle?.toString() ?: "")
            put("error", node.error?.toString() ?: "")

            put("boundsInScreen", JSONObject().apply {
                put("left", rect.left)
                put("top", rect.top)
                put("right", rect.right)
                put("bottom", rect.bottom)
            })

            val boundsInParent = Rect()
            node.getBoundsInParent(boundsInParent)
            put("boundsInParent", JSONObject().apply {
                put("left", boundsInParent.left)
                put("top", boundsInParent.top)
                put("right", boundsInParent.right)
                put("bottom", boundsInParent.bottom)
            })

            put("isClickable", node.isClickable)
            put("isLongClickable", node.isLongClickable)
            put("isContextClickable", node.isContextClickable)
            put("isFocusable", node.isFocusable)
            put("isFocused", node.isFocused)
            put("isAccessibilityFocused", node.isAccessibilityFocused)
            put("isSelected", node.isSelected)
            put("isCheckable", node.isCheckable)
            put("isChecked", node.isChecked)
            put("isEnabled", node.isEnabled)
            put("isVisibleToUser", node.isVisibleToUser)
            put("isEditable", node.isEditable)
            put("isPassword", node.isPassword)
            put("isShowingHintText", node.isShowingHintText)
            put("isScrollable", node.isScrollable)
            put("isDismissable", node.isDismissable)
            put("isMultiLine", node.isMultiLine)
            put("isImportantForAccessibility", node.isImportantForAccessibility)
            put("isScreenReaderFocusable", node.isScreenReaderFocusable)
            put("isHeading", node.isHeading)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                put("isTextSelectable", node.isTextSelectable)
            }

            if (node.text != null) {
                put("textSelectionStart", node.textSelectionStart)
                put("textSelectionEnd", node.textSelectionEnd)
            }

            put("inputType", node.inputType)
            put("liveRegion", node.liveRegion)
            put("windowId", node.windowId)
            put("drawingOrder", node.drawingOrder)
            put("maxTextLength", node.maxTextLength)
            put("movementGranularities", node.movementGranularities)
            put("childCount", node.childCount)
            put("actionCount", node.actionList?.size ?: 0)

            node.rangeInfo?.let { range ->
                put("rangeInfo", JSONObject().apply {
                    put("type", range.type)
                    put("min", range.min.toDouble())
                    put("max", range.max.toDouble())
                    put("current", range.current.toDouble())
                })
            }

            node.collectionInfo?.let { collection ->
                put("collectionInfo", JSONObject().apply {
                    put("rowCount", collection.rowCount)
                    put("columnCount", collection.columnCount)
                    put("isHierarchical", collection.isHierarchical)
                    put("selectionMode", collection.selectionMode)
                })
            }

            node.collectionItemInfo?.let { item ->
                put("collectionItemInfo", JSONObject().apply {
                    put("rowIndex", item.rowIndex)
                    put("rowSpan", item.rowSpan)
                    put("columnIndex", item.columnIndex)
                    put("columnSpan", item.columnSpan)
                    put("isHeading", item.isHeading)
                    put("isSelected", item.isSelected)
                })
            }

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                node.touchDelegateInfo?.let { touchDelegate ->
                    put("hasTouchDelegate", true)
                    put("touchDelegateRegionCount", touchDelegate.regionCount)
                }
            }

            val extras = node.extras
            if (extras != null && !extras.isEmpty) {
                val extrasJson = JSONObject()
                for (key in extras.keySet()) {
                    try {
                        val value = extras.get(key)
                        when (value) {
                            is String -> extrasJson.put(key, value)
                            is Int -> extrasJson.put(key, value)
                            is Long -> extrasJson.put(key, value)
                            is Boolean -> extrasJson.put(key, value)
                            is Double -> extrasJson.put(key, value)
                            is Float -> extrasJson.put(key, value)
                            else -> extrasJson.put(key, value.toString())
                        }
                    } catch (_: Exception) {}
                }
                put("extras", extrasJson)
            }

            val actionsArray = JSONArray()
            node.actionList?.sortedBy { it.id }?.forEach { action ->
                val actionObj = JSONObject().apply {
                    put("id", action.id)
                    put("label", action.label?.toString() ?: "")
                    val actionName = when (action.id) {
                        AccessibilityNodeInfo.ACTION_CLICK -> "CLICK"
                        AccessibilityNodeInfo.ACTION_LONG_CLICK -> "LONG_CLICK"
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "SCROLL_FORWARD"
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "SCROLL_BACKWARD"
                        AccessibilityNodeInfo.ACTION_FOCUS -> "FOCUS"
                        AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "CLEAR_FOCUS"
                        AccessibilityNodeInfo.ACTION_SELECT -> "SELECT"
                        AccessibilityNodeInfo.ACTION_CLEAR_SELECTION -> "CLEAR_SELECTION"
                        AccessibilityNodeInfo.ACTION_SET_TEXT -> "SET_TEXT"
                        AccessibilityNodeInfo.ACTION_COPY -> "COPY"
                        AccessibilityNodeInfo.ACTION_PASTE -> "PASTE"
                        AccessibilityNodeInfo.ACTION_CUT -> "CUT"
                        else -> "UNKNOWN_${action.id}"
                    }
                    put("name", actionName)
                }
                actionsArray.put(actionObj)
            }
            put("actionList", actionsArray)

            node.labelFor?.let { it.recycle(); put("hasLabelFor", true) }
            node.labeledBy?.let { it.recycle(); put("hasLabeledBy", true) }
            node.traversalBefore?.let { it.recycle(); put("hasTraversalBefore", true) }
            node.traversalAfter?.let { it.recycle(); put("hasTraversalAfter", true) }

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                node.uniqueId?.let { put("uniqueId", it) }
            }

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                node.containerTitle?.let { put("containerTitle", it.toString()) }
            }

            put("children", childrenArray)
        }

        node.recycle()
        return result
    }

    private fun getVisiblePercentage(rect: Rect, screenBounds: Rect): Float {
        val width = rect.width()
        val height = rect.height()
        val totalArea = width.toLong() * height.toLong()

        if (totalArea <= 0) return 0f

        if (rect.left <= 0 && rect.top <= 0 &&
            rect.right >= screenBounds.right && rect.bottom >= screenBounds.bottom
        ) {
            return 1f
        }

        val visibleLeft = maxOf(rect.left, screenBounds.left)
        val visibleTop = maxOf(rect.top, screenBounds.top)
        val visibleRight = minOf(rect.right, screenBounds.right)
        val visibleBottom = minOf(rect.bottom, screenBounds.bottom)

        val visibleWidth = maxOf(0, visibleRight - visibleLeft).toLong()
        val visibleHeight = maxOf(0, visibleBottom - visibleTop).toLong()
        val visibleArea = visibleWidth * visibleHeight

        return visibleArea.toFloat() / totalArea.toFloat()
    }
}
