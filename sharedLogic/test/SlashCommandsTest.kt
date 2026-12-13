package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlashCommandsTest {
    @Test
    fun `slash query starts only at a whitespace boundary and requires a caret`() {
        assertEquals(
            SlashCommandContext(slashStart = 6, cursor = 10, query = "scf"),
            slashCommandContext("Hello /scf", selectionStart = 10, selectionEnd = 10),
        )
        assertEquals(
            SlashCommandContext(slashStart = 0, cursor = 1, query = ""),
            slashCommandContext("/", selectionStart = 1, selectionEnd = 1),
        )
        assertNull(slashCommandContext("word/slash", selectionStart = 10, selectionEnd = 10))
        assertNull(slashCommandContext("/save draft", selectionStart = 11, selectionEnd = 11))
        assertNull(slashCommandContext("/save", selectionStart = 2, selectionEnd = 4))
    }

    @Test
    fun `slash command search uses case-insensitive fuzzy matching`() {
        assertTrue(fuzzyMatches("scf", "Save current file"))
        assertTrue(fuzzyMatches("tbo", "Toggle bold"))
        assertFalse(fuzzyMatches("sfc", "Save current file"))
        assertTrue(fuzzyMatches("   ", "Any command"))
    }

    @Test
    fun `slash results expose editor commands and recognize the documented save initials`() {
        assertEquals(listOf("draft.save"), slashCommandResults("SCF").map { it.id })
        assertTrue(slashCommandResults("tbo").any { it.id == "editor.bold" })
    }

    @Test
    fun `accepting a slash command removes only its token and leaves the caret there`() {
        val text = "Before /scf"
        val context = slashCommandContext(text, selectionStart = text.length, selectionEnd = text.length)
        assertEquals(
            SlashCommandEdit(text = "Before ", selection = 7),
            removeSlashCommandInput(text, requireNotNull(context)),
        )
        assertNull(removeSlashCommandInput("Changed /scf", requireNotNull(context)))
    }
}