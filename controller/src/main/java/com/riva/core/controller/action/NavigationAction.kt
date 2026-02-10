package com.riva.core.controller.action

import android.accessibilityservice.AccessibilityService

enum class NavigationAction(val globalAction: Int) {
    BACK(AccessibilityService.GLOBAL_ACTION_BACK),
    HOME(AccessibilityService.GLOBAL_ACTION_HOME),
    RECENTS(AccessibilityService.GLOBAL_ACTION_RECENTS),
    NOTIFICATIONS(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS),
    QUICK_SETTINGS(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS),
    POWER_DIALOG(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG),
}
