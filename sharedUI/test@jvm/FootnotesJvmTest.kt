package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The pure footnote rules the renderer draws with: which blocks the body keeps, which move to the
 * Footnotes section, and which references have a definition to link to.
 */
class FootnotesJvmTest {
    @Test
    fun `definitions move out of the body into the section`() {
        val document = parseMarkdown("A [^1] ref.\n\n[^1]: the note\n\nEnd.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("A "), MarkdownSpan.FootnoteRef("1"), MarkdownSpan.Text(" ref."))),
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("End."))),
            ),
            bodyBlocks(document),
        )
        assertEquals(
            listOf(MarkdownBlock.FootnoteDefinition("1", listOf(MarkdownSpan.Text("the note")))),
            footnoteDefinitions(document),
        )
    }

    @Test
    fun `a document without definitions draws no section`() {
        val document = parseMarkdown("Plain text.\n")

        assertEquals(document.blocks, bodyBlocks(document))
        assertEquals(emptyList(), footnoteDefinitions(document))
    }

    @Test
    fun `a reference is linked exactly when the document defines its name`() {
        val document = parseMarkdown("A [^1] and [^2].\n\n[^1]: defined\n")

        assertEquals(setOf("1"), definedFootnoteNames(document))
    }
}
