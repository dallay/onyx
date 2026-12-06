package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [noteBody] is what the window renders, so the frontmatter cases that reach it are pinned here
 * instead of relying on a manual session with the real vault.
 */
class NoteTextJvmTest {
    @Test
    fun `the frontmatter block is stripped and the body is kept verbatim`() {
        val source = """
            ---
            id: alpine
            title: Alpine
            type: Note
            tags: [draft, geology]
            ---

            # Alpine

            See [[Boreal]]. Kimberlite is the marker.
        """.trimIndent() + "\n"

        assertEquals(
            "# Alpine\n\nSee [[Boreal]]. Kimberlite is the marker.\n",
            noteBody(source),
        )
    }

    @Test
    fun `a CRLF file is stripped and normalized to plain newlines`() {
        val source = "---\r\nid: alpine\r\ntitle: Alpine\r\n---\r\n\r\nFirst line.\r\nSecond line.\r\n"

        assertEquals("First line.\nSecond line.\n", noteBody(source))
    }

    @Test
    fun `a byte order mark before the frontmatter does not stop the strip`() {
        val source = "\uFEFF---\nid: alpine\n---\n\nBom body.\n"

        assertEquals("Bom body.\n", noteBody(source))
    }

    @Test
    fun `a three dot fence closes the frontmatter too`() {
        val source = "---\nid: alpine\n...\n\nDots body.\n"

        assertEquals("Dots body.\n", noteBody(source))
    }

    @Test
    fun `an unterminated frontmatter block is returned unchanged`() {
        val source = "---\nid: alpine\n\nNo closing fence.\n"

        assertEquals(source, noteBody(source))
    }

    @Test
    fun `a fence in the middle of a note is not frontmatter`() {
        val source = "# Title\n\n---\n\nA horizontal rule, not frontmatter.\n"

        assertEquals(source, noteBody(source))
    }

    @Test
    fun `a note that is only frontmatter has no body`() {
        assertEquals("", noteBody("---\nid: alpine\ntitle: Alpine\n---\n"))
    }

    @Test
    fun `a single line without a fence is the whole body`() {
        assertEquals("Just one line", noteBody("Just one line"))
    }
}
