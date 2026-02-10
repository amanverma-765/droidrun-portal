package com.riva.core.controller.overlay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.riva.core.controller.model.Bounds
import com.riva.core.controller.model.UiElement

/**
 * Public overlay control: show/hide, offset, and drawing enable/disable.
 * Delegates actual rendering to OverlayRenderer.
 */
class OverlayController(context: Context) {

    companion object {
        private const val TAG = "OverlayController"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val renderer = OverlayRenderer(context)
    private var visible = false
    private var offsetY = 0

    fun show() {
        handler.post {
            renderer.show()
            visible = true
        }
    }

    fun hide() {
        handler.post {
            renderer.hide()
            visible = false
        }
    }

    fun isVisible(): Boolean = visible

    fun setVisible(visible: Boolean) {
        if (visible) show() else hide()
    }

    fun setOffsetY(offset: Int) {
        this.offsetY = offset
        handler.post {
            renderer.setOffsetY(offset)
        }
    }

    fun getOffsetY(): Int = offsetY

    fun setDrawingEnabled(enabled: Boolean) {
        renderer.setDrawingEnabled(enabled)
    }

    fun isDrawingEnabled(): Boolean = renderer.isDrawingEnabled()

    /**
     * Update the overlay with a new set of elements.
     */
    fun update(elements: List<UiElement>) {
        handler.post {
            renderer.clearElements()
            addElementsRecursively(elements)
            renderer.refresh()
        }
    }

    fun clear() {
        handler.post {
            renderer.clearElements()
            renderer.refresh()
        }
    }

    private fun addElementsRecursively(elements: List<UiElement>) {
        for (element in elements) {
            renderer.addElement(
                left = element.bounds.left,
                top = element.bounds.top,
                right = element.bounds.right,
                bottom = element.bounds.bottom,
                type = element.className,
                text = element.text,
                index = element.index,
            )
            addElementsRecursively(element.children)
        }
    }
}
