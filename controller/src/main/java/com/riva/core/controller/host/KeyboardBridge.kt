package com.riva.core.controller.host

interface KeyboardBridge {
    fun hasInputConnection(): Boolean
    fun isSelectedAsDefault(): Boolean
    fun commitText(text: String): Boolean
    fun clearText(): Boolean
    fun sendKeyEvent(keyCode: Int): Boolean
}
