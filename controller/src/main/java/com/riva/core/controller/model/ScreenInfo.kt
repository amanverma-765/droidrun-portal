package com.riva.core.controller.model

data class ScreenInfo(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val scaledDensity: Float,
    val densityDpi: Int,
    val displayWidthPx: Int,
    val displayHeightPx: Int,
)
