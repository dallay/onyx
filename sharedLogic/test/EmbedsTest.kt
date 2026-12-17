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
    fun `audio attachment resolves by its vault path`() {
        val path = "Audio/junie-smoke-tone-20s-2026-12-13.wav"

        assertEquals(
            EmbedTarget.File(path),
            resolveEmbedTarget(
                entries = listOf(TreeEntry(kind = "file", path = path)),
                notes = emptyList(),
                target = path,
            ),
        )
    }

    @Test
    fun `exact file paths disambiguate duplicate file names`() {
        val entries = listOf(
            TreeEntry(kind = "file", path = "smpte-bars.mp4"),
            TreeEntry(kind = "file", path = "notes/smpte-bars.mp4"),
        )

        assertEquals(
            EmbedTarget.File("smpte-bars.mp4"),
            resolveEmbedTarget(entries, notes = emptyList(), target = "smpte-bars.mp4"),
        )
        assertEquals(
            EmbedTarget.File("notes/smpte-bars.mp4"),
            resolveEmbedTarget(entries, notes = emptyList(), target = "notes/smpte-bars.mp4"),
        )
    }

    @Test
    fun `common video extensions classify as video media`() {
        assertEquals(EmbedFileClass.Video, embedFileClass("Clips/intro.mp4"))
        assertEquals(EmbedFileClass.Video, embedFileClass("Clips/intro.MOV"))
    }

    @Test
    fun `native renderers receive stable file class names`() {
        assertEquals("image", markdownEmbedFileClass("Images/cover.png"))
        assertEquals("audio", markdownEmbedFileClass("Audio/voice.wav"))
        assertEquals("video", markdownEmbedFileClass("Clips/intro.mp4"))
        assertEquals("card", markdownEmbedFileClass("Documents/guide.pdf"))
    }
}