package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EditorFormatCommandsTest {
    @Test
    fun `editor command adapts UTF-16 selection and maps the slash command id`() {
        assertEquals(
            EditorTextEdit(text = "h**ell**o", selectionStart = 3, selectionLength = 3),
            editorFormatCommand(
                text = "hello",
                selectionStart = 1,
                selectionLength = 3,
                commandId = "editor.bold",
            ),
        )
        assertNull(editorFormatCommand("hello", 0, 0, "draft.save"))
    }
}