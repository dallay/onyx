package com.dallay.onyx

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownEditorVisualTransformationJvmTest {
    @Test
    fun `live preview transforms visible text and maps selection offsets`() {
        val source = "**bold** "
        val presentation = markdownEditorPresentation(
            source,
            selectionStart = source.length,
            selectionEndExclusive = source.length,
        )
        val transformation = MarkdownEditorVisualTransformation(presentation, Color.Blue, Color.Gray)

        val transformed = transformation.filter(AnnotatedString(source))

        assertEquals("bold ", transformed.text.text)
        assertEquals(2, transformed.offsetMapping.transformedToOriginal(0))
        assertEquals(6, transformed.offsetMapping.transformedToOriginal(4))
        assertEquals(9, transformed.offsetMapping.transformedToOriginal(5))
        assertEquals(0, transformed.offsetMapping.originalToTransformed(0))
        assertEquals(5, transformed.offsetMapping.originalToTransformed(9))
    }

    @Test
    fun `source mode keeps text and offsets unchanged`() {
        val source = "**bold**"
        val presentation = markdownEditorPresentation(
            source,
            selectionStart = 0,
            selectionEndExclusive = 0,
            livePreview = false,
        )
        val transformation = MarkdownEditorVisualTransformation(presentation, Color.Blue, Color.Gray)

        val transformed = transformation.filter(AnnotatedString(source))

        assertEquals(source, transformed.text.text)
        assertEquals(4, transformed.offsetMapping.transformedToOriginal(4))
        assertEquals(4, transformed.offsetMapping.originalToTransformed(4))
    }
}