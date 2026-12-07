package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val BLOCK_SPACING = 12.dp
private val ITEM_SPACING = 4.dp
private val QUOTE_BAR_WIDTH = 3.dp
private val LIST_MARKER_WIDTH = 26.dp
private val BODY_LINE_HEIGHT = 26.sp

/**
 * Draws the parsed body of a note.
 *
 * Every block of [MarkdownDocument] gets the shape it was written in: headings in the theme's
 * heading sizes, bullets and numbers in a gutter, a code block on its own surface, a quoted run
 * behind a vertical bar, and a rule for a thematic break. Inline spans become styled text, and a
 * `[[wikilink]]` becomes a click-through only when [exists] says the vault has the note: a missing
 * target stays on the page, visibly duller, and goes nowhere.
 */
@Composable
internal fun MarkdownBody(
    document: MarkdownDocument,
    exists: (String) -> Boolean,
    onWikilink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val style = InlineStyle(
        link = colors.primary,
        missing = colors.onSurfaceVariant,
        codeBackground = colors.surfaceVariant.copy(alpha = 0.6f),
        exists = exists,
        onWikilink = onWikilink,
    )

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_SPACING)) {
        document.blocks.forEach { block -> MarkdownBlockView(block, style) }
    }
}

/** The colors and callbacks one parsed body needs, resolved once per recomposition. */
private class InlineStyle(
    val link: Color,
    val missing: Color,
    val codeBackground: Color,
    val exists: (String) -> Boolean,
    val onWikilink: (String) -> Unit,
)

@Composable
private fun MarkdownBlockView(block: MarkdownBlock, style: InlineStyle) {
    when (block) {
        is MarkdownBlock.Heading -> Text(
            text = annotated(block.spans, style),
            modifier = Modifier.padding(top = if (block.level <= 2) 10.dp else 2.dp),
            style = headingStyle(block.level),
        )

        is MarkdownBlock.Paragraph -> Text(
            text = annotated(block.spans, style),
            style = MaterialTheme.typography.bodyLarge,
            lineHeight = BODY_LINE_HEIGHT,
        )

        is MarkdownBlock.BulletList -> Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ITEM_SPACING),
        ) {
            block.items.forEach { item -> ListItemView("•", item, style) }
        }

        is MarkdownBlock.OrderedList -> Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ITEM_SPACING),
        ) {
            block.items.forEachIndexed { index, item ->
                ListItemView("${block.start + index}.", item, style)
            }
        }

        is MarkdownBlock.CodeBlock -> CodeBlockView(block)

        is MarkdownBlock.Blockquote -> BlockquoteView(block, style)

        is MarkdownBlock.Table -> TableView(block, style)

        MarkdownBlock.ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun ListItemView(marker: String, item: MarkdownListItem, style: InlineStyle) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            text = marker,
            modifier = Modifier.width(LIST_MARKER_WIDTH).padding(end = 6.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
        Text(
            text = annotated(item.spans, style),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            lineHeight = BODY_LINE_HEIGHT,
        )
    }
}

@Composable
private fun CodeBlockView(block: MarkdownBlock.CodeBlock) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceVariant.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (block.info.isNotBlank()) {
            Text(
                text = block.info,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            text = block.code,
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            softWrap = false,
        )
    }
}

@Composable
private fun BlockquoteView(block: MarkdownBlock.Blockquote, style: InlineStyle) {
    val bar = MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                // A bar drawn here instead of a filled Box keeps the quote out of intrinsic sizing.
                drawRect(color = bar, size = Size(QUOTE_BAR_WIDTH.toPx(), size.height))
            }
            .padding(start = 14.dp, top = 2.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        block.blocks.forEach { inner -> MarkdownBlockView(inner, style) }
    }
}

@Composable
private fun TableView(block: MarkdownBlock.Table, style: InlineStyle) {
    Column(Modifier.fillMaxWidth()) {
        TableRowView(block.header, style, header = true)
        HorizontalDivider()
        block.rows.forEach { row -> TableRowView(row, style, header = false) }
    }
}

@Composable
private fun TableRowView(cells: List<List<MarkdownSpan>>, style: InlineStyle, header: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        cells.forEach { cell ->
            Text(
                text = annotated(cell, style),
                modifier = Modifier.weight(1f).padding(end = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle = when (level) {
    1 -> MaterialTheme.typography.headlineSmall
    2 -> MaterialTheme.typography.titleLarge
    3 -> MaterialTheme.typography.titleMedium
    4 -> MaterialTheme.typography.titleSmall
    else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
}

private fun annotated(spans: List<MarkdownSpan>, style: InlineStyle): AnnotatedString =
    buildAnnotatedString { appendSpans(spans, style) }

private fun AnnotatedString.Builder.appendSpans(spans: List<MarkdownSpan>, style: InlineStyle) {
    for (span in spans) {
        when (span) {
            is MarkdownSpan.Text -> append(span.text)

            is MarkdownSpan.Strong ->
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendSpans(span.spans, style) }

            is MarkdownSpan.Emphasis ->
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendSpans(span.spans, style) }

            is MarkdownSpan.Code -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = style.codeBackground),
            ) { append(span.text) }

            is MarkdownSpan.WikiLink -> appendWikiLink(span, style)

            is MarkdownSpan.Link -> withLink(
                // A plain link is an address outside the vault, so it opens in the system browser.
                LinkAnnotation.Url(
                    url = span.target,
                    styles = TextLinkStyles(
                        SpanStyle(color = style.link, textDecoration = TextDecoration.Underline),
                    ),
                ),
            ) { append(span.label) }
        }
    }
}

/**
 * Appends a wikilink as a click-through, or as plain dulled text when the vault has no such note.
 *
 * The click calls the callback the note pane hands in, which resolves the target against the open
 * vault and then selects it — the same path the `Links` section takes. A target that does not exist
 * gets no listener at all, so it stays on the page instead of navigating to nothing.
 */
private fun AnnotatedString.Builder.appendWikiLink(span: MarkdownSpan.WikiLink, style: InlineStyle) {
    if (!style.exists(span.target)) {
        withStyle(SpanStyle(color = style.missing, background = style.codeBackground)) {
            append(span.label)
        }
        return
    }
    withLink(
        LinkAnnotation.Clickable(
            tag = span.target,
            styles = TextLinkStyles(
                SpanStyle(color = style.link, textDecoration = TextDecoration.Underline),
            ),
            linkInteractionListener = object : LinkInteractionListener {
                override fun onClick(link: LinkAnnotation) {
                    style.onWikilink(span.target)
                }
            },
        ),
    ) { append(span.label) }
}
