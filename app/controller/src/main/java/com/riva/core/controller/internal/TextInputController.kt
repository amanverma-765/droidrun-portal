package com.riva.core.controller.internal

import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.riva.core.controller.action.ActionResult
import com.riva.core.controller.host.AccessibilityServiceBridge
import com.riva.core.controller.host.KeyboardBridge

/**
 * Handles text input: tries KeyboardBridge first (if available and selected),
 * falls back to accessibility ACTION_SET_TEXT.
 */
internal class TextInputController(
    private val bridge: AccessibilityServiceBridge,
    private val keyboard: KeyboardBridge?,
) {

    companion object {
        private const val TAG = "TextInputController"

        /**
         * Pure function for calculating the final text to set on a field.
         * Exposed as static for testability.
         */
        fun calculateInputText(
            currentText: String?,
            hintText: String?,
            newText: String,
            clear: Boolean,
        ): String {
            if (clear) return newText
            val safeCurrentText = currentText.orEmpty()
            if (hintText != null && safeCurrentText == hintText) return newText
            return safeCurrentText + newText
        }
    }

    fun typeText(text: String, clear: Boolean): ActionResult {
        // Strategy 1: Use KeyboardBridge if available, has input connection, and is selected
        val kb = keyboard
        if (kb != null && kb.hasInputConnection() && kb.isSelectedAsDefault()) {
            if (clear) kb.clearText()
            return if (kb.commitText(text)) {
                ActionResult.Success("Text typed via keyboard")
            } else {
                ActionResult.Failure("Keyboard commitText failed")
            }
        }

        // Strategy 2: Accessibility ACTION_SET_TEXT
        return setTextViaAccessibility(text, clear)
    }

    fun clearText(): ActionResult {
        val kb = keyboard
        if (kb != null && kb.hasInputConnection() && kb.isSelectedAsDefault()) {
            return if (kb.clearText()) {
                ActionResult.Success("Text cleared via keyboard")
            } else {
                ActionResult.Failure("Keyboard clearText failed")
            }
        }
        return setTextViaAccessibility("", true)
    }

    fun deleteText(count: Int, forward: Boolean): ActionResult {
        val root = bridge.getRootInActiveWindow() ?: return ActionResult.Failure("No active window")

        var targetNode = bridge.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (targetNode == null) {
            targetNode = findEditableNode(root)
        }
        if (targetNode == null) {
            root.recycle()
            return ActionResult.Failure("No editable field found")
        }

        try {
            val currentText = targetNode.text?.toString()
                ?: run {
                    return ActionResult.Failure("No text to delete")
                }
            val hintText = targetNode.hintText?.toString()
            if (hintText != null && currentText == hintText) return ActionResult.Failure("Field is empty (showing hint)")
            if (currentText.isEmpty()) return ActionResult.Failure("Field is empty")

            val newText = if (forward) {
                if (count >= currentText.length) "" else currentText.substring(count)
            } else {
                if (count >= currentText.length) "" else currentText.dropLast(count)
            }

            val arguments = Bundle()
            arguments.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                newText,
            )
            return if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                ActionResult.Success("Deleted $count chars")
            } else {
                ActionResult.Failure("ACTION_SET_TEXT failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting text: ${e.message}")
            return ActionResult.Failure("Delete error: ${e.message}")
        } finally {
            try {
                if (targetNode != root) targetNode.recycle()
                root.recycle()
            } catch (_: Exception) {}
        }
    }

    fun pressEnter(): ActionResult {
        val kb = keyboard
        if (kb != null && kb.hasInputConnection() && kb.isSelectedAsDefault()) {
            return if (kb.sendKeyEvent(android.view.KeyEvent.KEYCODE_ENTER)) {
                ActionResult.Success("Enter pressed via keyboard")
            } else {
                ActionResult.Failure("Keyboard sendKeyEvent ENTER failed")
            }
        }
        // Fallback: try performing IME action on focused node
        val focusedNode = bridge.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedNode != null) {
            try {
                val result = focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return if (result) ActionResult.Success("Enter performed") else ActionResult.Failure("IME enter failed")
            } finally {
                focusedNode.recycle()
            }
        }
        return ActionResult.Failure("No focused input for enter")
    }

    fun pressKey(keyCode: Int): ActionResult {
        val kb = keyboard
        if (kb != null && kb.hasInputConnection() && kb.isSelectedAsDefault()) {
            return if (kb.sendKeyEvent(keyCode)) {
                ActionResult.Success("Key $keyCode pressed")
            } else {
                ActionResult.Failure("Key $keyCode failed")
            }
        }
        return ActionResult.Failure("No keyboard bridge for key events")
    }

    private fun setTextViaAccessibility(text: String, clear: Boolean): ActionResult {
        val root = bridge.getRootInActiveWindow() ?: return ActionResult.Failure("No active window")

        var targetNode = bridge.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (targetNode == null) {
            targetNode = findEditableNode(root)
        }
        if (targetNode == null) {
            root.recycle()
            return ActionResult.Failure("No editable field found")
        }

        try {
            val currentText = targetNode.text?.toString()
            val hintText = targetNode.hintText?.toString()
            val finalText = calculateInputText(currentText, hintText, text, clear)

            val arguments = Bundle()
            arguments.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                finalText,
            )
            return if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                ActionResult.Success("Text set via accessibility")
            } else {
                ActionResult.Failure("ACTION_SET_TEXT failed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error setting text: ${e.message}")
            return ActionResult.Failure("Set text error: ${e.message}")
        } finally {
            try {
                if (targetNode != root) targetNode.recycle()
                root.recycle()
            } catch (_: Exception) {}
        }
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) {
                if (found != child) child.recycle()
                return found
            }
            child.recycle()
        }
        return null
    }
}
