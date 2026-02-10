package com.droidrun.portal.state

import com.riva.core.controller.RivaController
import com.riva.core.controller.model.DeviceState
import com.riva.core.controller.model.UiElement
import com.riva.core.controller.screenshot.ScreenshotResult
import org.json.JSONObject
import java.util.concurrent.CompletableFuture

class StateRepository(private val controller: RivaController) {

    fun getVisibleElements(): List<UiElement> = controller.getElements()

    fun getFullTree(filter: Boolean): JSONObject? = controller.getFullTree(filter)

    fun getDeviceState(): DeviceState = controller.getDeviceState()

    fun setOverlayOffset(offset: Int): Boolean = controller.setOverlayOffsetY(offset).isSuccess

    fun setOverlayVisible(visible: Boolean): Boolean = controller.setOverlayVisible(visible).isSuccess

    fun isOverlayVisible(): Boolean = controller.isOverlayVisible()

    fun takeScreenshot(hideOverlay: Boolean): CompletableFuture<ScreenshotResult> =
        controller.takeScreenshot(hideOverlay)

    fun updateSocketServerPort(port: Int): Boolean {
        val service = com.droidrun.portal.service.DroidrunAccessibilityService.getInstance()
        return service?.updateSocketServerPort(port) ?: false
    }

    fun inputText(text: String, clear: Boolean): Boolean =
        controller.typeText(text, clear).isSuccess

    fun getDeviceContext(): JSONObject {
        val state = controller.getDeviceState()
        return JSONObject().apply {
            put("screen_bounds", JSONObject().apply {
                put("width", state.screen.widthPx)
                put("height", state.screen.heightPx)
            })
            put("filtering_params", JSONObject().apply {
                put("min_element_size", 5)
                put("overlay_offset", controller.getOverlayOffsetY())
            })
            put("display_metrics", JSONObject().apply {
                put("density", state.screen.density.toDouble())
                put("densityDpi", state.screen.densityDpi)
                put("scaledDensity", state.screen.scaledDensity.toDouble())
                put("widthPixels", state.screen.displayWidthPx)
                put("heightPixels", state.screen.displayHeightPx)
            })
        }
    }
}
