package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [parseMarkdown] is what the note pane draws, so every construct the pane promises is pinned here
 * as data. Nothing in this file touches Compose: the model is compared whole, which also catches a
 * span that the parser would silently drop.
 */
class MarkdownJvmTest {
    @Test
    fun `headings carry their level from one to six`() {
        val document = parseMarkdown(
            """
            # One
            ## Two
            ### Three
            #### Four
            ##### Five
            ###### Six
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                MarkdownBlock.Heading(1, listOf(MarkdownSpan.Text("One"))),
                MarkdownBlock.Heading(2, listOf(MarkdownSpan.Text("Two"))),
                MarkdownBlock.Heading(3, listOf(MarkdownSpan.Text("Three"))),
                MarkdownBlock.Heading(4, listOf(MarkdownSpan.Text("Four"))),
                MarkdownBlock.Heading(5, listOf(MarkdownSpan.Text("Five"))),
                MarkdownBlock.Heading(6, listOf(MarkdownSpan.Text("Six"))),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a paragraph is a run of lines and blank lines split paragraphs`() {
        val document = parseMarkdown("First line\nsecond line.\n\nAnother paragraph.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("First line second line."))),
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("Another paragraph."))),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a dash and a star bullet start one unordered list`() {
        val document = parseMarkdown("- Apis\n* Mellifera\n+ Trigona\n")

        assertEquals(
            listOf(
                MarkdownBlock.BulletList(
                    listOf(
                        MarkdownListItem(listOf(MarkdownSpan.Text("Apis"))),
                        MarkdownListItem(listOf(MarkdownSpan.Text("Mellifera"))),
                        MarkdownListItem(listOf(MarkdownSpan.Text("Trigona"))),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `numbered lines form an ordered list that keeps its first number`() {
        val document = parseMarkdown("3. جمع\n4. Earth\n")

        assertEquals(
            listOf(
                MarkdownBlock.OrderedList(
                    start = 3,
                    items = listOf(
                        MarkdownListItem(listOf(MarkdownSpan.Text("جمع"))),
                        MarkdownListItem(listOf(MarkdownSpan.Text("Earth"))),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a fenced block keeps its info string and its lines`() {
        val document = parseMarkdown("```kotlin\nval x = 1\n```\n\n```\nplain\n```\n")

        assertEquals(
            listOf(
                MarkdownBlock.CodeBlock(info = "kotlin", code = "val x = 1"),
                MarkdownBlock.CodeBlock(info = "", code = "plain"),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a blockquote wraps the blocks it holds`() {
        val document = parseMarkdown("> quoted **bold**\n> second line\n\nAfter.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Blockquote(
                    listOf(
                        MarkdownBlock.Paragraph(
                            listOf(
                                MarkdownSpan.Text("quoted "),
                                MarkdownSpan.Strong(listOf(MarkdownSpan.Text("bold"))),
                                MarkdownSpan.Text(" second line"),
                            ),
                        ),
                    ),
                ),
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("After."))),
            ),
            document.blocks,
        )
    }

    @Test
    fun `three dashes on their own line are a thematic break`() {
        val document = parseMarkdown("Above.\n\n---\n\nBelow.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("Above."))),
                MarkdownBlock.ThematicBreak,
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text("Below."))),
            ),
            document.blocks,
        )
    }

    @Test
    fun `double asterisks are bold`() {
        val document = parseMarkdown("**bold**\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(listOf(MarkdownSpan.Strong(listOf(MarkdownSpan.Text("bold"))))),
            ),
            document.blocks,
        )
    }

    @Test
    fun `single asterisks and single underscores are italic`() {
        val document = parseMarkdown("*italic* and _also italic_\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Emphasis(listOf(MarkdownSpan.Text("italic"))),
                        MarkdownSpan.Text(" and "),
                        MarkdownSpan.Emphasis(listOf(MarkdownSpan.Text("also italic"))),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `backticks are inline code`() {
        val document = parseMarkdown("Use `noteBody` here.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Text("Use "),
                        MarkdownSpan.Code("noteBody"),
                        MarkdownSpan.Text(" here."),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a wikilink without a label is labelled by its target`() {
        val document = parseMarkdown("See [[Kotlin]].\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Text("See "),
                        MarkdownSpan.WikiLink(target = "Kotlin", label = "Kotlin"),
                        MarkdownSpan.Text("."),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a wikilink with a pipe keeps target and label apart`() {
        val document = parseMarkdown("[[Kotlin|el lenguaje]]\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(MarkdownSpan.WikiLink(target = "Kotlin", label = "el lenguaje")),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a heading or block suffix stays inside the wikilink target`() {
        val document = parseMarkdown("[[Kotlin#Syntax]] and [[Alpine^block]]\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.WikiLink(target = "Kotlin#Syntax", label = "Kotlin#Syntax"),
                        MarkdownSpan.Text(" and "),
                        MarkdownSpan.WikiLink(target = "Alpine^block", label = "Alpine^block"),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `a plain link keeps its text and its target`() {
        val document = parseMarkdown("Read [the docs](https://example.com) now.\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Text("Read "),
                        MarkdownSpan.Link(label = "the docs", target = "https://example.com"),
                        MarkdownSpan.Text(" now."),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `one line can mix every inline construct`() {
        val document = parseMarkdown(
            "See **bold**, *italic*, `code`, [[Kotlin|el lenguaje]] and [docs](https://example.com).\n",
        )

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Text("See "),
                        MarkdownSpan.Strong(listOf(MarkdownSpan.Text("bold"))),
                        MarkdownSpan.Text(", "),
                        MarkdownSpan.Emphasis(listOf(MarkdownSpan.Text("italic"))),
                        MarkdownSpan.Text(", "),
                        MarkdownSpan.Code("code"),
                        MarkdownSpan.Text(", "),
                        MarkdownSpan.WikiLink(target = "Kotlin", label = "el lenguaje"),
                        MarkdownSpan.Text(" and "),
                        MarkdownSpan.Link(label = "docs", target = "https://example.com"),
                        MarkdownSpan.Text("."),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `emphasis nested inside a bold run keeps every character`() {
        val document = parseMarkdown("**bold *inner* end**\n")

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph(
                    listOf(
                        MarkdownSpan.Strong(
                            listOf(
                                MarkdownSpan.Text("bold "),
                                MarkdownSpan.Emphasis(listOf(MarkdownSpan.Text("inner"))),
                                MarkdownSpan.Text(" end"),
                            ),
                        ),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `unmatched markers stay literal text and never crash`() {
        val cases = listOf(
            "A **bold that never closes",
            "A single *star",
            "An `unclosed code span",
            "A [[wikilink that never closes",
            "A [label without a target](",
            "**",
            "[[",
            "`",
        )

        for (case in cases) {
            assertEquals(
                listOf(MarkdownBlock.Paragraph(listOf(MarkdownSpan.Text(case)))),
                parseMarkdown(case).blocks,
                "case: $case",
            )
        }
    }

    @Test
    fun `a pipe table keeps its header and its rows`() {
        val document = parseMarkdown("| Name | Value |\n| --- | --- |\n| Alpha | **1** |\n")

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    header = listOf(
                        listOf(MarkdownSpan.Text("Name")),
                        listOf(MarkdownSpan.Text("Value")),
                    ),
                    rows = listOf(
                        listOf(
                            listOf(MarkdownSpan.Text("Alpha")),
                            listOf(MarkdownSpan.Strong(listOf(MarkdownSpan.Text("1")))),
                        ),
                    ),
                ),
            ),
            document.blocks,
        )
    }

    @Test
    fun `CRLF and a byte order mark parse like plain LF`() {
        val lf = "# Title\n\nA **bold** line with [[Kotlin|el lenguaje]].\n\n- item\n\n```\ncode\n```\n"
        val crlf = "\uFEFF" + lf.replace("\n", "\r\n")

        val document = parseMarkdown(lf)

        assertTrue(document.blocks.isNotEmpty())
        assertEquals(document, parseMarkdown(crlf))
        assertEquals(document, parseMarkdown("\uFEFF$lf"))
    }

    @Test
    fun `an empty body is an empty document`() {
        assertEquals(MarkdownDocument(emptyList()), parseMarkdown(""))
        assertEquals(MarkdownDocument(emptyList()), parseMarkdown("   \n\n\t\n"))
        assertEquals(MarkdownDocument(emptyList()), parseMarkdown("\uFEFF"))
    }
}
