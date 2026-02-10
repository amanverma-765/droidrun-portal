package com.droidrun.portal.input

import com.riva.core.controller.host.KeyboardBridge

/**
 * Adapts DroidrunKeyboardIME to the SDK's KeyboardBridge interface.
 */
class DroidrunKeyboardHostAdapter : KeyboardBridge {

    private fun ime(): DroidrunKeyboardIME? = DroidrunKeyboardIME.getInstance()

    override fun hasInputConnection(): Boolean = ime()?.hasInputConnection() ?: false

    override fun isSelectedAsDefault(): Boolean {
        val ime = ime() ?: return false
        return DroidrunKeyboardIME.isSelected(ime)
    }

    override fun commitText(text: String): Boolean = ime()?.inputText(text, clear = false) ?: false

    override fun clearText(): Boolean = ime()?.clearText() ?: false

    override fun sendKeyEvent(keyCode: Int): Boolean = ime()?.sendKeyEventDirect(keyCode) ?: false
}
