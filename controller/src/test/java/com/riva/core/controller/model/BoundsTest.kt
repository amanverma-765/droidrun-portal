package com.riva.core.controller.model

import org.junit.Assert.assertEquals
import org.junit.Test

class BoundsTest {

    @Test
    fun width_calculatedCorrectly() {
        val bounds = Bounds(10, 20, 110, 80)
        assertEquals(100, bounds.width)
    }

    @Test
    fun height_calculatedCorrectly() {
        val bounds = Bounds(10, 20, 110, 80)
        assertEquals(60, bounds.height)
    }

    @Test
    fun centerX_calculatedCorrectly() {
        val bounds = Bounds(10, 20, 110, 80)
        assertEquals(60, bounds.centerX)
    }

    @Test
    fun centerY_calculatedCorrectly() {
        val bounds = Bounds(10, 20, 110, 80)
        assertEquals(50, bounds.centerY)
    }

    @Test
    fun zeroBounds_allZero() {
        val bounds = Bounds(0, 0, 0, 0)
        assertEquals(0, bounds.width)
        assertEquals(0, bounds.height)
        assertEquals(0, bounds.centerX)
        assertEquals(0, bounds.centerY)
    }

    @Test
    fun dataClassEquality() {
        val a = Bounds(1, 2, 3, 4)
        val b = Bounds(1, 2, 3, 4)
        assertEquals(a, b)
    }
}
