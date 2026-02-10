package com.riva.core.controller.util

import com.riva.core.controller.model.Bounds
import com.riva.core.controller.model.DeviceState
import com.riva.core.controller.model.ElementType
import com.riva.core.controller.model.ScreenInfo
import com.riva.core.controller.model.UiElement
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonBuildersTest {

    @Test
    fun uiElementToJson_basicFields() {
        val element = UiElement(
            index = 5,
            bounds = Bounds(10, 20, 100, 200),
            text = "Click me",
            className = "Button",
            resourceId = "com.example:id/btn",
            type = ElementType.CLICKABLE,
            isClickable = true, isCheckable = false, isChecked = false,
            isEditable = false, isScrollable = false, isEnabled = true,
            isFocused = false, isSelected = false,
            contentDescription = "", hintText = "",
            children = emptyList(),
        )

        val json = JsonBuilders.uiElementToJson(element)
        assertEquals(5, json.getInt("index"))
        assertEquals("com.example:id/btn", json.getString("resourceId"))
        assertEquals("Button", json.getString("className"))
        assertEquals("Click me", json.getString("text"))
        assertEquals("10, 20, 100, 200", json.getString("bounds"))
        assertEquals(0, json.getJSONArray("children").length())
    }

    @Test
    fun uiElementToJson_withChildren() {
        val child = UiElement(
            index = 1, bounds = Bounds(0, 0, 50, 50), text = "child",
            className = "TextView", resourceId = "", type = ElementType.TEXT,
            isClickable = false, isCheckable = false, isChecked = false,
            isEditable = false, isScrollable = false, isEnabled = true,
            isFocused = false, isSelected = false,
            contentDescription = "", hintText = "",
            children = emptyList(),
        )
        val parent = UiElement(
            index = 0, bounds = Bounds(0, 0, 100, 100), text = "parent",
            className = "LinearLayout", resourceId = "", type = ElementType.CONTAINER,
            isClickable = false, isCheckable = false, isChecked = false,
            isEditable = false, isScrollable = false, isEnabled = true,
            isFocused = false, isSelected = false,
            contentDescription = "", hintText = "",
            children = listOf(child),
        )

        val json = JsonBuilders.uiElementToJson(parent)
        val children = json.getJSONArray("children")
        assertEquals(1, children.length())
        assertEquals("child", children.getJSONObject(0).getString("text"))
    }

    @Test
    fun deviceStateToJson_allFields() {
        val state = DeviceState(
            foregroundApp = "My App",
            foregroundPackage = "com.example.app",
            currentActivity = ".MainActivity",
            keyboardVisible = true,
            isEditable = true,
            focusedText = "hello",
            focusedClassName = "EditText",
            focusedResourceId = "com.example:id/input",
            focusedHintText = "Type here",
            screen = ScreenInfo(1080, 1920, 2.0f, 2.0f, 320, 1080, 1920),
        )

        val json = JsonBuilders.deviceStateToJson(state)
        assertEquals("My App", json.getString("currentApp"))
        assertEquals("com.example.app", json.getString("packageName"))
        assertEquals(".MainActivity", json.getString("activityName"))
        assertTrue(json.getBoolean("keyboardVisible"))
        assertTrue(json.getBoolean("isEditable"))

        val focused = json.getJSONObject("focusedElement")
        assertEquals("hello", focused.getString("text"))
        assertEquals("EditText", focused.getString("className"))
        assertEquals("com.example:id/input", focused.getString("resourceId"))
    }

    @Test
    fun deviceStateToJson_nullFields() {
        val state = DeviceState(
            foregroundApp = null,
            foregroundPackage = null,
            currentActivity = null,
            keyboardVisible = false,
            isEditable = false,
            focusedText = null,
            focusedClassName = null,
            focusedResourceId = null,
            focusedHintText = null,
            screen = ScreenInfo(720, 1280, 1.5f, 1.5f, 240, 720, 1280),
        )

        val json = JsonBuilders.deviceStateToJson(state)
        assertEquals("", json.getString("activityName"))

        val focused = json.getJSONObject("focusedElement")
        assertEquals("", focused.getString("resourceId"))
    }
}
