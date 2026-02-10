package com.riva.core.controller.internal

import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Double-buffer nodeInfo lifecycle manager.
 * Keeps current cycle's raw nodes alive (for ACTION_CLICK etc.)
 * and recycles previous cycle's nodes on the next scan.
 */
internal class NodePool {

    companion object {
        private const val TAG = "NodePool"
    }

    private var current: List<AccessibilityNodeInfo> = emptyList()
    private var previous: List<AccessibilityNodeInfo> = emptyList()

    @Synchronized
    fun recyclePrevious() {
        for (node in previous) {
            try {
                node.recycle()
            } catch (e: Exception) {
                Log.e(TAG, "Error recycling node: ${e.message}")
            }
        }
        previous = emptyList()
    }

    @Synchronized
    fun setCurrent(newNodes: List<AccessibilityNodeInfo>) {
        previous = current
        current = newNodes
    }

    @Synchronized
    fun findNodeByIndex(index: Int, indexMap: Map<Int, Int>): AccessibilityNodeInfo? {
        val nodeIndex = indexMap[index] ?: return null
        return current.getOrNull(nodeIndex)
    }

    @Synchronized
    fun recycleAll() {
        for (node in current) {
            try {
                node.recycle()
            } catch (e: Exception) {
                Log.e(TAG, "Error recycling current node: ${e.message}")
            }
        }
        for (node in previous) {
            try {
                node.recycle()
            } catch (e: Exception) {
                Log.e(TAG, "Error recycling previous node: ${e.message}")
            }
        }
        current = emptyList()
        previous = emptyList()
    }
}
