package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Obsidian-style editor format commands as pure text edits, before anything is drawn: wrap
 * toggles (bold, italic, strikethrough, highlight, inline code, the two link kinds), line-prefix
 * toggles (blockquote, bullet, numbered, task checkbox) and headings.
 *
 * Every expectation is the whole [EditorEdit] — text and selection together — because where the
 * cursor or selection lands is part of the command's behaviour, the part a broken toggle hides
 * from nobody. The selection convention everywhere is a character range `first..last` inclusive,
 * where `first == last` is the caret sitting between the characters.
 */
class EditorFormatsJvmTest {
    // -- Wrap toggles: bold ---------------------------------------------------------------

    @Test
    fun `bold wraps the selection and the selection covers the inner text`() {
        assertEquals(
            EditorEdit("**hello** world", 2..6),
            toggleBold("hello world", 0..4),
        )
    }

    @Test
    fun `bold unwraps when the markers already surround the selection`() {
        assertEquals(
            EditorEdit("hello world", 0..4),
            toggleBold("**hello** world", 2..6),
        )
    }

    @Test
    fun `bold unwraps when the selected text itself carries the markers`() {
        assertEquals(
            EditorEdit("hello world", 0..4),
            toggleBold("**hello** world", 0..8),
        )
    }

    @Test
    fun `bold unwraps around a caret inside the bold text and keeps the caret in the word`() {
        assertEquals(
            EditorEdit("bold rest", 2..2),
            toggleBold("**bold** rest", 4..4),
        )
    }

    @Test
    fun `bold unwraps between empty markers and leaves the caret where the markers were`() {
        assertEquals(
            EditorEdit("a  b", 2..2),
            toggleBold("a **** b", 4..4),
        )
    }

    @Test
    fun `bold with a bare caret inserts both markers and puts the caret between them`() {
        assertEquals(
            EditorEdit("a****b", 3..3),
            toggleBold("ab", 1..1),
        )
    }

    @Test
    fun `bold wraps a selection that spans a line break`() {
        assertEquals(
            EditorEdit("**a\nb**", 2..4),
            toggleBold("a\nb", 0..2),
        )
    }

    @Test
    fun `bold does not double-wrap a selection inside already bold text`() {
        // Selecting part of bold text and toggling again removes the whole region, the way
        // Obsidian does, rather than nesting a second pair of markers.
        assertEquals(
            EditorEdit("say hello loudly", 6..8),
            toggleBold("say **hello** loudly", 8..10),
        )
    }

    // -- Wrap toggles: italic, strikethrough, highlight, inline code -----------------------

    @Test
    fun `italic wraps and unwraps the selection`() {
        assertEquals(
            EditorEdit("a *word* b", 3..6),
            toggleItalic("a word b", 2..5),
        )
        assertEquals(
            EditorEdit("a word b", 2..5),
            toggleItalic("a *word* b", 3..6),
        )
    }

    @Test
    fun `strikethrough wraps and unwraps the selection`() {
        assertEquals(
            EditorEdit("~~gone~~", 2..5),
            toggleStrikethrough("gone", 0..3),
        )
        assertEquals(
            EditorEdit("gone", 0..3),
            toggleStrikethrough("~~gone~~", 2..5),
        )
    }

    @Test
    fun `highlight wraps and unwraps the selection`() {
        assertEquals(
            EditorEdit("==mark==", 2..5),
            toggleHighlight("mark", 0..3),
        )
        assertEquals(
            EditorEdit("mark", 0..3),
            toggleHighlight("==mark==", 2..5),
        )
    }

    @Test
    fun `inline code wraps and unwraps the selection`() {
        assertEquals(
            EditorEdit("use `name` here", 5..8),
            toggleInlineCode("use name here", 4..7),
        )
        assertEquals(
            EditorEdit("use name here", 4..7),
            toggleInlineCode("use `name` here", 5..8),
        )
    }

    // -- Wikilink ---------------------------------------------------------------------------

    @Test
    fun `wikilink wraps the selection in double brackets`() {
        assertEquals(
            EditorEdit("see [[hello]] now", 6..10),
            toggleWikiLink("see hello now", 4..8),
        )
    }

    @Test
    fun `wikilink unwraps around a caret inside the link`() {
        assertEquals(
            EditorEdit("see hello now", 6..6),
            toggleWikiLink("see [[hello]] now", 8..8),
        )
    }

    @Test
    fun `wikilink with a bare caret inserts empty brackets with the caret inside`() {
        assertEquals(
            EditorEdit("a[[]]b", 3..3),
            toggleWikiLink("ab", 1..1),
        )
    }

    @Test
    fun `wikilink unwraps between empty brackets`() {
        assertEquals(
            EditorEdit("", 0..0),
            toggleWikiLink("[[]]", 2..2),
        )
    }

    // -- Markdown link ----------------------------------------------------------------------

    @Test
    fun `markdown link wraps the selection and selects the url placeholder`() {
        assertEquals(
            EditorEdit("[hello](url)", 7..9),
            toggleMarkdownLink("hello", 0..4),
        )
    }

    @Test
    fun `markdown link with a bare caret inserts the template with the caret for the text`() {
        assertEquals(
            EditorEdit("[](url)", 1..1),
            toggleMarkdownLink("", 0..0),
        )
    }

    @Test
    fun `markdown link unwraps around a caret inside the link text`() {
        assertEquals(
            EditorEdit("hello", 3..3),
            toggleMarkdownLink("[hello](docs/x.md)", 4..4),
        )
    }

    @Test
    fun `markdown link unwraps a selection covering only the link text`() {
        assertEquals(
            EditorEdit("hello", 0..4),
            toggleMarkdownLink("[hello](url)", 1..5),
        )
    }

    @Test
    fun `markdown link unwraps the whole link including its url`() {
        assertEquals(
            EditorEdit("hello", 0..4),
            toggleMarkdownLink("[hello](url)", 0..11),
        )
    }

    @Test
    fun `markdown link unwraps between empty brackets`() {
        assertEquals(
            EditorEdit("", 0..0),
            toggleMarkdownLink("[](url)", 1..1),
        )
    }

    // -- Line toggles: blockquote -----------------------------------------------------------

    @Test
    fun `blockquote prefixes the caret's line and moves the caret after the prefix`() {
        assertEquals(
            EditorEdit("> note", 4..4),
            toggleBlockquote("note", 2..2),
        )
    }

    @Test
    fun `blockquote removes an existing prefix and moves the caret back`() {
        assertEquals(
            EditorEdit("note", 2..2),
            toggleBlockquote("> note", 4..4),
        )
    }

    @Test
    fun `blockquote prefixes every selected line`() {
        assertEquals(
            EditorEdit("one\n> two\n> three", 6..16),
            toggleBlockquote("one\ntwo\nthree", 4..12),
        )
    }

    @Test
    fun `blockquote removes the prefix from every selected line`() {
        assertEquals(
            EditorEdit("one\ntwo\nthree", 4..12),
            toggleBlockquote("one\n> two\n> three", 6..16),
        )
    }

    @Test
    fun `blockquote only prefixes the lines that lack it`() {
        assertEquals(
            EditorEdit("> one\n> two", 2..10),
            toggleBlockquote("> one\ntwo", 2..8),
        )
    }

    // -- Line toggles: bullet list ----------------------------------------------------------

    @Test
    fun `bullet prefixes the caret's line`() {
        assertEquals(
            EditorEdit("- item", 4..4),
            toggleBulletList("item", 2..2),
        )
    }

    @Test
    fun `bullet removes its own prefix`() {
        assertEquals(
            EditorEdit("item", 2..2),
            toggleBulletList("- item", 4..4),
        )
    }

    @Test
    fun `bullet prefixes every selected line and keeps the selection over the text`() {
        assertEquals(
            EditorEdit("- one\n- two", 2..10),
            toggleBulletList("one\ntwo", 0..6),
        )
    }

    @Test
    fun `bullet only prefixes the lines that lack it`() {
        assertEquals(
            EditorEdit("- a\n- b", 2..6),
            toggleBulletList("a\n- b", 0..4),
        )
    }

    @Test
    fun `bullet converts a numbered line`() {
        assertEquals(
            EditorEdit("- x", 2..2),
            toggleBulletList("1. x", 3..3),
        )
    }

    @Test
    fun `bullet on a task line removes the whole checkbox`() {
        assertEquals(
            EditorEdit("task", 0..0),
            toggleBulletList("- [ ] task", 6..6),
        )
    }

    // -- Line toggles: numbered list --------------------------------------------------------

    @Test
    fun `numbered list numbers the selected lines from one`() {
        assertEquals(
            EditorEdit("1. a\n2. b\n3. c", 3..13),
            toggleNumberedList("a\nb\nc", 0..4),
        )
    }

    @Test
    fun `numbered list removes its own prefix from every selected line`() {
        assertEquals(
            EditorEdit("a\nb", 0..2),
            toggleNumberedList("1. a\n2. b", 3..8),
        )
    }

    @Test
    fun `numbered list converts a bullet line`() {
        assertEquals(
            EditorEdit("1. x", 3..3),
            toggleNumberedList("- x", 2..2),
        )
    }

    // -- Line toggles: task checkbox --------------------------------------------------------

    @Test
    fun `task checkbox prefixes the caret's line`() {
        assertEquals(
            EditorEdit("- [ ] todo", 8..8),
            toggleTaskCheckbox("todo", 2..2),
        )
    }

    @Test
    fun `task checkbox removes its whole prefix`() {
        assertEquals(
            EditorEdit("done", 0..0),
            toggleTaskCheckbox("- [ ] done", 6..6),
        )
    }

    @Test
    fun `task checkbox removes a checked box as well`() {
        assertEquals(
            EditorEdit("done", 0..0),
            toggleTaskCheckbox("- [x] done", 6..6),
        )
    }

    @Test
    fun `task checkbox turns a bullet line into a task`() {
        assertEquals(
            EditorEdit("- [ ] item", 8..8),
            toggleTaskCheckbox("- item", 4..4),
        )
    }

    @Test
    fun `task checkbox turns on for every selected line`() {
        assertEquals(
            EditorEdit("- [ ] a\n- [ ] b", 6..14),
            toggleTaskCheckbox("a\n- b", 0..4),
        )
    }

    // -- Headings ---------------------------------------------------------------------------

    @Test
    fun `heading two prefixes plain text`() {
        assertEquals(
            EditorEdit("## Title", 3..7),
            applyHeading("Title", 0..4, 2),
        )
    }

    @Test
    fun `heading one becomes heading two by replacing the prefix`() {
        assertEquals(
            EditorEdit("## Title", 0..7),
            applyHeading("# Title", 0..6, 2),
        )
    }

    @Test
    fun `heading three becomes heading one`() {
        assertEquals(
            EditorEdit("# Title", 0..6),
            applyHeading("### Title", 0..8, 1),
        )
    }

    @Test
    fun `removing the heading keeps the text and moves the selection with it`() {
        assertEquals(
            EditorEdit("Title", 0..4),
            applyHeading("## Title", 0..7, null),
        )
    }

    @Test
    fun `the same heading level leaves the line and the selection unchanged`() {
        assertEquals(
            EditorEdit("## Title", 0..6),
            applyHeading("## Title", 0..6, 2),
        )
    }

    @Test
    fun `heading applies to every selected line`() {
        assertEquals(
            EditorEdit("## a\n## b", 3..8),
            applyHeading("a\nb", 0..2, 2),
        )
    }

    @Test
    fun `removing the heading applies to every selected line`() {
        assertEquals(
            EditorEdit("a\nb", 0..2),
            applyHeading("# a\n## b", 0..7, null),
        )
    }

    // -- The named level helpers ------------------------------------------------------------

    @Test
    fun `the named heading helpers apply their level`() {
        assertEquals(EditorEdit("# T", 2..2), heading1("T", 0..0))
        assertEquals(EditorEdit("### T", 4..4), heading3("T", 0..0))
        assertEquals(EditorEdit("###### T", 7..7), heading6("T", 0..0))
        assertEquals(EditorEdit("T", 0..0), removeHeading("# T", 0..2))
    }
}
