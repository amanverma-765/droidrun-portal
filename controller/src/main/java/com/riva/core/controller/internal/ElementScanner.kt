package com.riva.core.controller.internal

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.riva.core.controller.model.Bounds
import com.riva.core.controller.model.ElementType
import com.riva.core.controller.model.UiElement

/**
 * Walks the accessibility tree producing a flat scan result:
 * - List<UiElement> for public consumption (pure data, no nodeInfo)
 * - List<AccessibilityNodeInfo> raw copies for NodePool lifecycle
 * - indexMap: overlay-index → position in rawNodes list
 */
internal class ElementScanner(private val minElementSize: Int) {

    companion object {
        private const val TAG = "ElementScanner"
    }

    internal data class ScanResult(
        val elements: List<UiElement>,
        val rawNodes: List<AccessibilityNodeInfo>,
        val indexMap: Map<Int, Int>,
    )

    fun scan(root: AccessibilityNodeInfo?, screenBounds: Rect): ScanResult {
        if (root == null) return ScanResult(emptyList(), emptyList(), emptyMap())

        val rawNodes = mutableListOf<AccessibilityNodeInfo>()
        val indexMap = mutableMapOf<Int, Int>()
        val indexCounter = IndexCounter(1)

        try {
            val rootElement = walkTree(root, screenBounds, null, indexCounter, rawNodes, indexMap)
            val elements = if (rootElement != null) listOf(rootElement) else emptyList()
            return ScanResult(elements, rawNodes, indexMap)
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning tree: ${e.message}", e)
            // Clean up nodes on error
            rawNodes.forEach { try { it.recycle() } catch (_: Exception) {} }
            return ScanResult(emptyList(), emptyList(), emptyMap())
        } finally {
            root.recycle()
        }
    }

    private fun walkTree(
        node: AccessibilityNodeInfo,
        screenBounds: Rect,
        parent: UiElementBuilder?,
        indexCounter: IndexCounter,
        rawNodes: MutableList<AccessibilityNodeInfo>,
        indexMap: MutableMap<Int, Int>,
    ): UiElement? {
        try {
            val rect = Rect()
            node.getBoundsInScreen(rect)

            val isInScreen = Rect.intersects(rect, screenBounds)
            val hasSize = rect.width() > minElementSize && rect.height() > minElementSize

            var currentBuilder: UiElementBuilder? = null

            if (isInScreen && hasSize) {
                val text = node.text?.toString() ?: ""
                val contentDesc = node.contentDescription?.toString() ?: ""
                val className = node.className?.toString() ?: ""
                val viewId = node.viewIdResourceName ?: ""
                val hintText = node.hintText?.toString() ?: ""

                val displayText = when {
                    text.isNotEmpty() -> text
                    contentDesc.isNotEmpty() -> contentDesc
                    viewId.isNotEmpty() -> viewId.substringAfterLast('/')
                    else -> className.substringAfterLast('.')
                }

                val elementType = when {
                    node.isClickable -> ElementType.CLICKABLE
                    node.isCheckable -> ElementType.CHECKABLE
                    node.isEditable -> ElementType.INPUT
                    text.isNotEmpty() -> ElementType.TEXT
                    node.isScrollable -> ElementType.SCROLLABLE
                    else -> ElementType.VIEW
                }

                val index = indexCounter.getNext()

                // Store a copy of the raw node for NodePool
                val nodeCopy = AccessibilityNodeInfo(node)
                val nodePosition = rawNodes.size
                rawNodes.add(nodeCopy)
                indexMap[index] = nodePosition

                currentBuilder = UiElementBuilder(
                    index = index,
                    bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom),
                    text = displayText,
                    className = className.substringAfterLast('.'),
                    resourceId = viewId,
                    type = elementType,
                    isClickable = node.isClickable,
                    isCheckable = node.isCheckable,
                    isChecked = node.isChecked,
                    isEditable = node.isEditable,
                    isScrollable = node.isScrollable,
                    isEnabled = node.isEnabled,
                    isFocused = node.isFocused,
                    isSelected = node.isSelected,
                    contentDescription = contentDesc,
                    hintText = hintText,
                )
            }

            // Recursively process children
            val orphans = mutableListOf<UiElement>()
            for (i in 0 until node.childCount) {
                val childNode = node.getChild(i) ?: continue
                try {
                    val childElement = walkTree(
                        childNode, screenBounds,
                        currentBuilder ?: parent,
                        indexCounter, rawNodes, indexMap,
                    )
                    if (childElement != null) {
                        if (currentBuilder != null) {
                            currentBuilder.children.add(childElement)
                        } else if (parent == null) {
                            orphans.add(childElement)
                        }
                        // If currentBuilder is null but parent is non-null,
                        // the child was already passed as parent param so it attaches to grandparent
                    }
                } finally {
                    childNode.recycle()
                }
            }

            return currentBuilder?.build() ?: orphans.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Error in walkTree: ${e.message}", e)
            return null
        }
    }

    private class IndexCounter(private var current: Int = 1) {
        fun getNext(): Int = current++
    }

    private class UiElementBuilder(
        val index: Int,
        val bounds: Bounds,
        val text: String,
        val className: String,
        val resourceId: String,
        val type: ElementType,
        val isClickable: Boolean,
        val isCheckable: Boolean,
        val isChecked: Boolean,
        val isEditable: Boolean,
        val isScrollable: Boolean,
        val isEnabled: Boolean,
        val isFocused: Boolean,
        val isSelected: Boolean,
        val contentDescription: String,
        val hintText: String,
        val children: MutableList<UiElement> = mutableListOf(),
    ) {
        fun build(): UiElement = UiElement(
            index = index,
            bounds = bounds,
            text = text,
            className = className,
            resourceId = resourceId,
            type = type,
            isClickable = isClickable,
            isCheckable = isCheckable,
            isChecked = isChecked,
            isEditable = isEditable,
            isScrollable = isScrollable,
            isEnabled = isEnabled,
            isFocused = isFocused,
            isSelected = isSelected,
            contentDescription = contentDescription,
            hintText = hintText,
            children = children.toList(),
        )
    }
}
