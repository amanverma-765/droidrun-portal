package com.riva.core.controller.util

import com.riva.core.controller.model.DeviceState
import com.riva.core.controller.model.UiElement
import org.json.JSONArray
import org.json.JSONObject

object JsonBuilders {

    fun uiElementToJson(element: UiElement): JSONObject {
        return JSONObject().apply {
            put("index", element.index)
            put("resourceId", element.resourceId)
            put("className", element.className)
            put("text", element.text)
            put(
                "bounds",
                "${element.bounds.left}, ${element.bounds.top}, ${element.bounds.right}, ${element.bounds.bottom}",
            )

            val childrenArray = JSONArray()
            element.children.forEach { child ->
                childrenArray.put(uiElementToJson(child))
            }
            put("children", childrenArray)
        }
    }

    fun deviceStateToJson(state: DeviceState): JSONObject {
        return JSONObject().apply {
            put("currentApp", state.foregroundApp)
            put("packageName", state.foregroundPackage)
            put("activityName", state.currentActivity ?: "")
            put("keyboardVisible", state.keyboardVisible)
            put("isEditable", state.isEditable)
            put("focusedElement", JSONObject().apply {
                put("text", state.focusedText)
                put("className", state.focusedClassName)
                put("resourceId", state.focusedResourceId ?: "")
            })
        }
    }
}
