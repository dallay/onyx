package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DailyNotesCommandJvmTest {
    @Test
    fun `daily note command is available in an empty vault but not while editing`() {
        val command = commandPaletteSpecs().single { it.id == "note.daily" }
        val openEmptyVault = PaletteContext(
            vaultOpen = true,
            hasNotes = false,
            editing = false,
            hasSelection = false,
            hasNote = false,
            showingGraph = false,
            hasTabs = false,
        )

        assertEquals("Open today's note", command.title)
        assertTrue(command.available(openEmptyVault))
        assertFalse(command.available(openEmptyVault.copy(editing = true)))
    }
}