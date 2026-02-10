package com.riva.core.controller.model

data class DeviceState(
    val foregroundApp: String?,
    val foregroundPackage: String?,
    val currentActivity: String?,
    val keyboardVisible: Boolean,
    val isEditable: Boolean,
    val focusedText: String?,
    val focusedClassName: String?,
    val focusedResourceId: String?,
    val focusedHintText: String?,
    val screen: ScreenInfo,
)
