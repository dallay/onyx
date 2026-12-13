package com.dallay.onyx

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration

internal class MarkdownEditorVisualTransformation(
    private val presentation: MarkdownEditorPresentation,
    private val linkColor: Color,
    private val codeBackground: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (text.text != presentation.sourceText) return TransformedText(text, OffsetMapping.Identity)

        val displayed = AnnotatedString.Builder(presentation.displayText)
        presentation.styledRanges.forEach { styledRange ->
            val start = presentation.sourceOffsetToDisplay(styledRange.range.start)
            val end = presentation.sourceOffsetToDisplay(styledRange.range.endExclusive)
            if (start < end) displayed.addStyle(styledRange.style.toSpanStyle(), start, end)
        }
        return TransformedText(
            text = displayed.toAnnotatedString(),
            offsetMapping = object : OffsetMapping {
                override fun originalToTransformed(offset: Int): Int = presentation.sourceOffsetToDisplay(offset)

                override fun transformedToOriginal(offset: Int): Int = presentation.displayOffsetToSource(offset)
            },
        )
    }

    private fun MarkdownEditorStyle.toSpanStyle(): SpanStyle = when (this) {
        MarkdownEditorStyle.Strong -> SpanStyle(fontWeight = FontWeight.Bold)
        MarkdownEditorStyle.Emphasis -> SpanStyle(fontStyle = FontStyle.Italic)
        MarkdownEditorStyle.Code -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
        MarkdownEditorStyle.Link -> SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
    }
}