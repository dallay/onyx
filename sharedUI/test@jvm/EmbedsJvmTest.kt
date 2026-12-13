package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.TreeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules an embed span resolves by, before anything is drawn: what a target names in the open
 * vault — the engine's own stem rules, the tree and the listing as sources — how a resolved file
 * classifies between an inline image, playable media and an embed card, and whether a transclusion may be rendered
 * inside the chain of notes already on the page.
 *
 * These are the pure halves of the embed feature; the drawing itself is the renderer's and is
 * verified live against the running app. Every rule is asserted by whole expectations, the way the
 * tree tests pin the explorer.
 */
class EmbedsJvmTest {
    // -- Resolution: the engine's stem rules -----------------------------------------------

    @Test
    fun `a note resolves by its full path with the md extension`() {
        val target = resolve("projects/plan.md", entries = noteEntries("projects/plan.md"))

        assertEquals(EmbedTarget.Note(PLAN), target)
    }

    @Test
    fun `a note resolves by its full path without the md extension`() {
        val target = resolve("projects/plan", entries = noteEntries("projects/plan.md"))

        assertEquals(EmbedTarget.Note(PLAN), target)
    }

    @Test
    fun `a note resolves by its bare stem`() {
        val target = resolve("plan", entries = noteEntries("projects/plan.md"))

        assertEquals(EmbedTarget.Note(PLAN), target)
    }

    @Test
    fun `a note resolves by its title, without case`() {
        val target = resolve("PLAN", entries = noteEntries("projects/plan.md"))

        assertEquals(EmbedTarget.Note(PLAN), target)
    }

    @Test
    fun `a bare stem that names two notes is ambiguous and resolves to nothing`() {
        val target = resolve(
            "plan",
            entries = noteEntries("projects/plan.md", "archive/plan.md"),
        )

        assertNull(target, "the engine refuses an ambiguous link, and so does an embed")
    }

    @Test
    fun `a target the vault has no note or file for is missing`() {
        assertNull(resolve("nowhere", entries = noteEntries("projects/plan.md")))
    }

    @Test
    fun `a blank target is missing`() {
        assertNull(resolve("   "))
    }

    @Test
    fun `a file resolves by its full path, with and without its extension`() {
        val withExtension = resolve("projects/img.png", entries = fileEntries("projects/img.png"))
        val withoutExtension = resolve("projects/img", entries = fileEntries("projects/img.png"))

        assertEquals(EmbedTarget.File("projects/img.png"), withExtension)
        assertEquals(EmbedTarget.File("projects/img.png"), withoutExtension)
    }

    @Test
    fun `a file resolves by its bare name, with and without its extension`() {
        val withExtension = resolve("img.png", entries = fileEntries("projects/img.png"))
        val stemOnly = resolve("img", entries = fileEntries("projects/img.png"))

        assertEquals(EmbedTarget.File("projects/img.png"), withExtension)
        assertEquals(EmbedTarget.File("projects/img.png"), stemOnly)
    }

    @Test
    fun `a name both a note and a file could claim names the note`() {
        val target = resolve(
            "memo",
            entries = noteEntries("projects/memo.md") + fileEntries("projects/memo.txt"),
        )

        assertEquals(EmbedTarget.Note(MEMO), target, "a transclusion is a note unless it can only be a file")
    }

    @Test
    fun `a file the listing has not caught up with still resolves through the tree`() {
        // No listing entries at all: the structure alone is the source, as the explorer draws it.
        val target = resolve("projects/img.png", notes = emptyList(), entries = fileEntries("projects/img.png"))

        assertEquals(EmbedTarget.File("projects/img.png"), target)
    }

    private fun resolve(
        target: String,
        notes: List<NoteRef> = listOf(PLAN, MEMO),
        entries: List<TreeEntry> = emptyList(),
    ): EmbedTarget? = resolveEmbedTarget(entries, notes, target)

    // -- Classification: inline image, playable media or embed card -------------------------

    @Test
    fun `an image extension draws inline`() {
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.png"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.JPG"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.jpeg"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.gif"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.webp"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("img.bmp"))
        assertEquals(EmbedFileClass.InlineImage, embedFileClass("projects/pic.jpeg"))
    }

    @Test
    fun `audio and video extensions classify as playable media`() {
        assertEquals(EmbedFileClass.Audio, embedFileClass("song.mp3"))
        assertEquals(EmbedFileClass.Audio, embedFileClass("voice.WAV"))
        assertEquals(EmbedFileClass.Video, embedFileClass("video.mp4"))
        assertEquals(EmbedFileClass.Video, embedFileClass("video.MOV"))
    }

    @Test
    fun `unsupported attachments draw as embed cards`() {
        assertEquals(EmbedFileClass.Card, embedFileClass("doc.pdf"))
        assertEquals(EmbedFileClass.Card, embedFileClass("drawing.svg"))
        assertEquals(EmbedFileClass.Card, embedFileClass("no-extension"))
        assertEquals(EmbedFileClass.Card, embedFileClass("archive.tar.gz"))
    }

    @Test
    fun `a remote address is not resolved against the vault`() {
        assertTrue(isRemoteEmbedTarget("https://example.com/logo.png"))
        assertTrue(isRemoteEmbedTarget("http://example.com/logo.png"))
        assertTrue(isRemoteEmbedTarget("HTTPS://example.com/logo.png"))
        assertFalse(isRemoteEmbedTarget("projects/logo.png"))
        assertFalse(isRemoteEmbedTarget("ftp://example.com/logo.png"))
    }

    // -- Transclusion chain: self-embed and depth cap ---------------------------------------

    @Test
    fun `a note the page does not already hold may be embedded`() {
        assertEquals(TransclusionVerdict.Render, transclusionVerdict(chainOf("plan.md"), "other.md"))
        assertEquals(TransclusionVerdict.Render, transclusionVerdict(chainOf(), "plan.md"))
    }

    @Test
    fun `a note that embeds itself stops before repeating`() {
        assertEquals(TransclusionVerdict.Cycle, transclusionVerdict(chainOf("plan.md"), "plan.md"))
        assertEquals(
            TransclusionVerdict.Cycle,
            transclusionVerdict(chainOf("plan.md", "other.md", "plan.md"), "plan.md"),
            "a cycle anywhere in the chain stops, not only a direct self-embed",
        )
    }

    @Test
    fun `a chain at the depth cap embeds no further`() {
        val full = (1..MAX_EMBED_DEPTH).map { "note $it.md" }
        assertEquals(TransclusionVerdict.TooDeep, transclusionVerdict(full, "one more.md"))
        assertEquals(
            TransclusionVerdict.Render,
            transclusionVerdict(full.dropLast(1), "one more.md"),
            "one embed short of the cap still renders",
        )
    }

    private fun chainOf(vararg paths: String): List<String> = paths.toList()

    private fun noteEntries(vararg paths: String): List<TreeEntry> =
        paths.map { TreeEntry(kind = "note", path = it) }

    private fun fileEntries(vararg paths: String): List<TreeEntry> =
        paths.map { TreeEntry(kind = "file", path = it) }

    private companion object {
        val PLAN = NoteRef(id = "plan", title = "Plan", kind = "Note", path = "projects/plan.md")
        val MEMO = NoteRef(id = "memo", title = "Memo", kind = "Note", path = "projects/memo.md")
    }
}
