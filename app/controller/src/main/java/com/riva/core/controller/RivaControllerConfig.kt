package com.riva.core.controller

data class RivaControllerConfig(
    val minElementSize: Int = 5,
    val refreshIntervalMs: Long = 250L,
    val overlayVisible: Boolean = true,
    val overlayOffsetY: Int = 0,
    val hideOverlayForScreenshots: Boolean = true,
    val screenshotTimeoutMs: Long = 5000L,
)
