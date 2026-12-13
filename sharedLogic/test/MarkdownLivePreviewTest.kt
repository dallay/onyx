package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownLivePreviewTest {
    @Test
    fun `bold markup keeps source offsets and hides delimiters away from the caret`() {
        val source = "A **bold** text"

        val presentation = markdownEditorPresentation(source, selectionStart = 0, selectionEndExclusive = 0)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(4, 8), MarkdownEditorStyle.Strong)),
            presentation.styledRanges,
        )
        assertEquals(
            listOf(MarkdownEditorRange(2, 4), MarkdownEditorRange(8, 10)),
            presentation.hiddenSyntax,
        )
        assertEquals("A bold text", presentation.displayText)
        assertEquals(source, presentation.sourceText)
        assertEquals(2, presentation.sourceOffsetToDisplay(2))
        assertEquals(6, presentation.sourceOffsetToDisplay(10))
        assertEquals(0, presentation.displayOffsetToSource(0))
        assertEquals(4, presentation.displayOffsetToSource(2))
        assertEquals(15, presentation.displayOffsetToSource(11))
    }

    @Test
    fun `caret inside formatted text reveals its markup`() {
        val presentation = markdownEditorPresentation("**bold**", selectionStart = 4, selectionEndExclusive = 4)

        assertEquals(emptyList(), presentation.hiddenSyntax)
        assertEquals("**bold**", presentation.displayText)
    }

    @Test
    fun `replacing formatted content preserves its surrounding syntax`() {
        val source = "**bold** "
        val presentation = markdownEditorPresentation(
            source,
            selectionStart = source.length,
            selectionEndExclusive = source.length,
        )
        val sourceStart = presentation.displayOffsetToSource(0)
        val sourceEnd = presentation.displayOffsetToSource(4)

        val updated = source.substring(0, sourceStart) + "new" + source.substring(sourceEnd)

        assertEquals(2, sourceStart)
        assertEquals(6, sourceEnd)
        assertEquals("**new** ", updated)
    }

    @Test
    fun `italic markup is styled and removed from the visible text`() {
        val source = "*italic* "
        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(1, 7), MarkdownEditorStyle.Emphasis)),
            presentation.styledRanges,
        )
        assertEquals(listOf(MarkdownEditorRange(0, 1), MarkdownEditorRange(7, 8)), presentation.hiddenSyntax)
        assertEquals("italic ", presentation.displayText)
    }

    @Test
    fun `inline code is styled and removed from the visible text`() {
        val source = "`code` "
        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(1, 5), MarkdownEditorStyle.Code)),
            presentation.styledRanges,
        )
        assertEquals(listOf(MarkdownEditorRange(0, 1), MarkdownEditorRange(5, 6)), presentation.hiddenSyntax)
        assertEquals("code ", presentation.displayText)
    }

    @Test
    fun `nested emphasis keeps both styles and source marker ranges`() {
        val source = "***bold italic*** "
        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(
            listOf(
                MarkdownEditorStyledRange(MarkdownEditorRange(3, 14), MarkdownEditorStyle.Strong),
                MarkdownEditorStyledRange(MarkdownEditorRange(3, 14), MarkdownEditorStyle.Emphasis),
            ),
            presentation.styledRanges,
        )
        assertEquals(
            listOf(MarkdownEditorRange(0, 3), MarkdownEditorRange(14, 17)),
            presentation.hiddenSyntax,
        )
        assertEquals("bold italic ", presentation.displayText)
    }

    @Test
    fun `markdown links display the label and hide delimiters and destination`() {
        val source = "[label](target) "
        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(1, 6), MarkdownEditorStyle.Link)),
            presentation.styledRanges,
        )
        assertEquals(listOf(MarkdownEditorRange(0, 1), MarkdownEditorRange(6, 15)), presentation.hiddenSyntax)
        assertEquals("label ", presentation.displayText)
        assertEquals(1, presentation.displayOffsetToSource(0))
        assertEquals(6, presentation.displayOffsetToSource(5))
    }

    @Test
    fun `wikilink aliases display their label and hide target syntax`() {
        val source = "[[target|label]] "
        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(9, 14), MarkdownEditorStyle.Link)),
            presentation.styledRanges,
        )
        assertEquals(listOf(MarkdownEditorRange(0, 9), MarkdownEditorRange(14, 16)), presentation.hiddenSyntax)
        assertEquals("label ", presentation.displayText)
    }

    @Test
    fun `source ranges use utf16 offsets with unicode and crlf`() {
        val source = "😀\r\n**é**"

        val presentation = markdownEditorPresentation(source, selectionStart = 0, selectionEndExclusive = 0)

        assertEquals(
            listOf(MarkdownEditorStyledRange(MarkdownEditorRange(6, 7), MarkdownEditorStyle.Strong)),
            presentation.styledRanges,
        )
        assertEquals(listOf(MarkdownEditorRange(4, 6), MarkdownEditorRange(7, 9)), presentation.hiddenSyntax)
        assertEquals("😀\r\né", presentation.displayText)
        assertEquals(6, presentation.displayOffsetToSource(4))
        assertEquals(7, presentation.displayOffsetToSource(5))
    }

    @Test
    fun `unclosed markup remains visible and receives no formatting`() {
        val presentation = markdownEditorPresentation("unfinished **bold", selectionStart = 0, selectionEndExclusive = 0)

        assertEquals(emptyList(), presentation.styledRanges)
        assertEquals(emptyList(), presentation.hiddenSyntax)
    }

    @Test
    fun `inline syntax inside fenced code remains source`() {
        val source = "```\n**bold**\n```"

        val presentation = markdownEditorPresentation(source, selectionStart = source.length, selectionEndExclusive = source.length)

        assertEquals(source, presentation.displayText)
        assertEquals(emptyList(), presentation.styledRanges)
        assertEquals(emptyList(), presentation.hiddenSyntax)
    }

    @Test
    fun `source mode leaves markdown unchanged and uses identity offsets`() {
        val source = "**bold**"

        val presentation = markdownEditorPresentation(
            source,
            selectionStart = 0,
            selectionEndExclusive = 0,
            livePreview = false,
        )

        assertEquals(source, presentation.displayText)
        assertEquals(emptyList(), presentation.styledRanges)
        assertEquals(emptyList(), presentation.hiddenSyntax)
        assertEquals(4, presentation.sourceOffsetToDisplay(4))
        assertEquals(4, presentation.displayOffsetToSource(4))
    }
}