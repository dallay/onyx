package com.dallay.onyx

import androidx.compose.ui.text.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals

class EditorPositionJvmTest {
    @Test
    fun `text start is line one column one`() {
        assertEquals("Ln 1, Col 1", editorPositionLabel("abc", TextRange(0)))
    }

    @Test
    fun `middle offset counts characters before the caret`() {
        assertEquals("Ln 1, Col 4", editorPositionLabel("abcdef", TextRange(3)))
    }

    @Test
    fun `offset after newline starts the next line`() {
        assertEquals("Ln 2, Col 1", editorPositionLabel("first\nsecond", TextRange(6)))
    }

    @Test
    fun `selection uses its end offset`() {
        assertEquals("Ln 1, Col 6", editorPositionLabel("abcdef", TextRange(2, 5)))
    }

    @Test
    fun `stale offsets are clamped to text bounds`() {
        assertEquals("Ln 1, Col 4", editorPositionLabel("abc", TextRange(99)))
    }

    @Test
    fun `unicode offsets use Compose UTF-16 code units`() {
        assertEquals("Ln 1, Col 4", editorPositionLabel("A😀B", TextRange(3)))
    }
}