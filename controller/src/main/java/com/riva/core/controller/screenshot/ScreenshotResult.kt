package com.riva.core.controller.screenshot

sealed class ScreenshotResult {
    data class Success(val base64Png: String) : ScreenshotResult()
    data class Failure(val reason: String) : ScreenshotResult()
}
