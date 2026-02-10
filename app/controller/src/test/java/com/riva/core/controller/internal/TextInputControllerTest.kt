package com.riva.core.controller.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class TextInputControllerTest {

    @Test
    fun calculateInputText_clearTrue_returnsNewText() {
        val result = TextInputController.calculateInputText("old", "hint", "new", true)
        assertEquals("new", result)
    }

    @Test
    fun calculateInputText_clearFalse_appendsToExisting() {
        val result = TextInputController.calculateInputText("old", "hint", "new", false)
        assertEquals("oldnew", result)
    }

    @Test
    fun calculateInputText_nullCurrentAndHint_returnsNewText() {
        val result = TextInputController.calculateInputText(null, null, "new", false)
        assertEquals("new", result)
    }

    @Test
    fun calculateInputText_textEqualsHint_treatedAsEmpty() {
        val result = TextInputController.calculateInputText("Search", "Search", "query", false)
        assertEquals("query", result)
    }

    @Test
    fun calculateInputText_textDiffersFromHint_appendsNormally() {
        val result = TextInputController.calculateInputText("Existing", "Search", "query", false)
        assertEquals("Existingquery", result)
    }

    @Test
    fun calculateInputText_emptyCurrentText_returnsNewText() {
        val result = TextInputController.calculateInputText("", null, "hello", false)
        assertEquals("hello", result)
    }

    @Test
    fun calculateInputText_emptyNewText_returnsExisting() {
        val result = TextInputController.calculateInputText("existing", null, "", false)
        assertEquals("existing", result)
    }
}
