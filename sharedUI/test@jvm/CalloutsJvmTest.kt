package com.dallay.onyx

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The callout type table, pinned as data.
 *
 * Obsidian's core callout families each draw with their own color and a chip that names them; the
 * aliases resolve to their family, a type is matched without case, and a type the table does not
 * know falls back to the note's look while showing the name exactly as it was written.
 */
class CalloutsJvmTest {
    @Test
    fun `every core callout type draws its family look`() {
        assertEquals(CalloutLook("note", Color(0xFF4E90E0)), calloutLook("note"))
        assertEquals(CalloutLook("abstract", Color(0xFF00BFBC)), calloutLook("abstract"))
        assertEquals(CalloutLook("info", Color(0xFF5B8DEF)), calloutLook("info"))
        assertEquals(CalloutLook("todo", Color(0xFF4E90E0)), calloutLook("todo"))
        assertEquals(CalloutLook("tip", Color(0xFF00C6A7)), calloutLook("tip"))
        assertEquals(CalloutLook("success", Color(0xFF22B05E)), calloutLook("success"))
        assertEquals(CalloutLook("question", Color(0xFFD6A213)), calloutLook("question"))
        assertEquals(CalloutLook("warning", Color(0xFFE0A23C)), calloutLook("warning"))
        assertEquals(CalloutLook("failure", Color(0xFFE05656)), calloutLook("failure"))
        assertEquals(CalloutLook("danger", Color(0xFFE14A4A)), calloutLook("danger"))
        assertEquals(CalloutLook("bug", Color(0xFFE14A4A)), calloutLook("bug"))
        assertEquals(CalloutLook("example", Color(0xFF9A6FF0)), calloutLook("example"))
        assertEquals(CalloutLook("quote", Color(0xFF9E9E9E)), calloutLook("quote"))
    }

    @Test
    fun `an alias draws the look of the family it names`() {
        for (alias in listOf("summary", "tldr")) {
            assertEquals(calloutLook("abstract"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("hint", "important")) {
            assertEquals(calloutLook("tip"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("check", "done")) {
            assertEquals(calloutLook("success"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("help", "faq")) {
            assertEquals(calloutLook("question"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("caution", "attention")) {
            assertEquals(calloutLook("warning"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("fail", "missing")) {
            assertEquals(calloutLook("failure"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("error")) {
            assertEquals(calloutLook("danger"), calloutLook(alias), "alias: $alias")
        }
        for (alias in listOf("cite")) {
            assertEquals(calloutLook("quote"), calloutLook(alias), "alias: $alias")
        }
    }

    @Test
    fun `a type is matched without case`() {
        assertEquals(calloutLook("note"), calloutLook("NOTE"))
        assertEquals(calloutLook("warning"), calloutLook("Warning"))
    }

    @Test
    fun `an unknown type keeps the note look and shows its raw name`() {
        assertEquals(CalloutLook("mystery", calloutLook("note").color), calloutLook("mystery"))
        assertEquals(CalloutLook("My Type", calloutLook("note").color), calloutLook("My Type"))
    }

    @Test
    fun `the fold marker decides what a callout starts as`() {
        assertFalse(calloutStartsExpanded(CalloutFold.CollapsedByDefault))
        assertTrue(calloutStartsExpanded(CalloutFold.ExpandedByDefault))
        assertTrue(calloutStartsExpanded(CalloutFold.NotFoldable))
    }

    @Test
    fun `a callout without a title is titled with its capitalized type`() {
        assertEquals("Note", calloutFallbackTitle("note"))
        assertEquals("Tldr", calloutFallbackTitle("tldr"))
        assertEquals("Mystery", calloutFallbackTitle("mystery"))
    }
}
