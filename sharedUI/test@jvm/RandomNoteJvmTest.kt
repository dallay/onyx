package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class RandomNoteJvmTest {
    @Test
    fun `chooser maps every injected index to the corresponding note`() {
        val notes = listOf(
            NoteRef("one", "First", "Note", "first.md"),
            NoteRef("two", "Second", "Note", "second.md"),
            NoteRef("three", "Third", "Note", "third.md"),
        )

        for (index in notes.indices) {
            assertEquals(notes[index], chooseRandomNote(notes) { bound ->
                assertEquals(notes.size, bound)
                index
            })
        }
    }

    @Test
    fun `chooser returns no note and does not request an index for an empty vault`() {
        var indexRequested = false

        val selected = chooseRandomNote(emptyList<NoteRef>()) {
            indexRequested = true
            0
        }

        assertNull(selected)
        assertFalse(indexRequested)
    }
}