package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.TreeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EmbedsTest {
    @Test
    fun `embed block ids resolve against the note before attachments`() {
        val note = NoteRef(title = "Alpha", kind = "Note", path = "Alpha.md")

        assertEquals(
            EmbedTarget.Note(note, blockId = "target"),
            resolveEmbedTarget(listOf(TreeEntry(kind = "note", path = "Alpha.md")), listOf(note), "Alpha^target"),
        )
    }


    @Test
    fun `block embed returns its marked paragraph without the marker`() {
        val body = "First.\n\nSecond line.\ncontinued ^target\n\nThird.\n"

        assertEquals("Second line.\ncontinued", markdownBlockSlice(body, "target"))
    }

    @Test
    fun `block markers inside code fences are not resolvable`() {
        assertNull(markdownBlockSlice("```md\nHidden ^target\n```\n", "target"))
    }

    @Test
    fun `common audio extensions classify as audio media`() {
        assertEquals(EmbedFileClass.Audio, embedFileClass("Audio/voice.wav"))
        assertEquals(EmbedFileClass.Audio, embedFileClass("Audio/voice.MP3"))
    }

    @Test
    fun `common video extensions classify as video media`() {
        assertEquals(EmbedFileClass.Video, embedFileClass("Clips/intro.mp4"))
        assertEquals(EmbedFileClass.Video, embedFileClass("Clips/intro.MOV"))
    }
}