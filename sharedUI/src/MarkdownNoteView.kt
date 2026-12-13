package com.dallay.onyx

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
 *
 * The embeds — `![[…]]` and `![alt](path)` — are drawn through [embeds]: an image inline, an audio
 * or a PDF as a card with an open-externally action, a note as a transclusion rendered right here,
 * and a target the vault cannot name as a dashed placeholder. Without [embeds] an embed stays on
 * the page as the target it names, the way any other unmodelled markup does. [chain] is the chain
 * of notes already being rendered above this body, the page's own note included, which is what a
 * transclusion checks before it renders another note inside this one.
 *
 * The Obsidian constructs T8 adds draw here too: a `> [!type]` quote as a callout with its chip,
 * title and fold control, `[^name]` references as small markers with the document's definitions
 * collected into a Footnotes section at the end, and a `- [ ]` item as a checkbox. The checkbox
 * toggles through [onTaskToggle] — supplied for the note the user has open, never for a body
 * drawn inside another — and only there does the box do anything when clicked.
 */
@Composable
internal fun MarkdownBody(
    document: MarkdownDocument,
    exists: (String) -> Boolean,
    onWikilink: (String) -> Unit,
    modifier: Modifier = Modifier,
    embeds: EmbedViews? = null,
    chain: List<String> = emptyList(),
    onTaskToggle: ((line: Int) -> Unit)? = null,
    preview: LinkPreview? = null,
    headingJump: OutlineJumpRequest? = null,
) {
    val colors = MaterialTheme.colorScheme
    var highlightedFootnote by remember { mutableStateOf<String?>(null) }
    val style = InlineStyle(
        link = colors.primary,
        missing = colors.onSurfaceVariant,
        codeBackground = colors.surfaceVariant.copy(alpha = 0.6f),
        exists = exists,
        onWikilink = onWikilink,
        embeds = embeds,
        chain = chain,
        onTaskToggle = onTaskToggle,
        footnoteNames = definedFootnoteNames(document),
        onFootnoteRef = { name -> highlightedFootnote = name },
        highlightedFootnote = highlightedFootnote,
        preview = preview,
    )

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_SPACING)) {
        bodyBlocks(document).forEach { block -> MarkdownBlockView(block, style, headingJump) }
        FootnotesSection(document, style)
    }
}

/**
 * What the renderer needs to draw the embeds of one document, supplied by the note pane.
 *
 * [resolve] answers what a `![[target]]` names in the open vault, or `null` when nothing does.
 * [noteBody] reads a note's body without frontmatter, for a transclusion to render. [loadImage]
 * decodes an attachment image no wider than the pixels it will be drawn at, off the frame.
 * [open] hands a file to the system handler and answers the sentence to show when it could not.
 * [resolveMedia] verifies a vault-relative media file before the host receives its real path.
 *
 * The vault paths in every answer are vault-relative, exactly as the `tree` answer writes them.
 */
internal class EmbedViews(
    val resolve: (target: String) -> EmbedTarget?,
    val noteBody: suspend (path: String) -> String?,
    val loadImage: suspend (path: String, targetWidthPx: Int) -> ImageBitmap?,
    val loadRemoteImage: suspend (address: String, targetWidthPx: Int) -> ImageBitmap?,
    val open: (path: String) -> String?,
    val resolveMedia: suspend (path: String) -> Path?,
)

/** The colors, callbacks and embed context one parsed body needs, resolved once per recomposition. */
private class InlineStyle(
    val link: Color,
    val missing: Color,
    val codeBackground: Color,
    val exists: (String) -> Boolean,
    val onWikilink: (String) -> Unit,
    val embeds: EmbedViews?,
    /** The notes already being rendered above this body, outermost first. */
    val chain: List<String>,
    /**
     * Toggles the task checkbox of one body line, or `null` when this body is not editable.
     *
     * The note pane supplies it for the note the user has open, and nothing else does: a note
     * drawn inside another as a transclusion renders read-only, which is the pinned meaning of
     * "not editable" here — a checkbox is drawn either way, but only the note's own body carries
     * the write path. The state itself refuses further cases (an open draft, a stale line).
     */
    val onTaskToggle: ((line: Int) -> Unit)?,
    /** The footnote names the document defines, which a reference links against. */
    val footnoteNames: Set<String>,
    /** Marks [highlightedFootnote]'s definition, when a reference to it is clicked. */
    val onFootnoteRef: (String) -> Unit,
    /** The footnote definition the reader last jumped to, highlighted until another is. */
    val highlightedFootnote: String?,
    /**
     * The page-preview hosting, or `null` when this body is not the note pane's own document —
     * a transclusion and a preview popover never host a nested preview of their own.
     */
    val preview: LinkPreview?,
)

@Composable
private fun MarkdownBlockView(block: MarkdownBlock, style: InlineStyle, headingJump: OutlineJumpRequest? = null) {
    when (block) {
        is MarkdownBlock.Heading -> {
            val requester = remember(block.line) { BringIntoViewRequester() }
            LaunchedEffect(headingJump?.sequence, block.line) {
                if (headingJump?.line == block.line) requester.bringIntoView()
            }
            BlockTextView(
                spans = block.spans,
                style = style,
                textStyle = headingStyle(block.level),
                modifier = Modifier
                    .bringIntoViewRequester(requester)
                    .padding(top = if (block.level <= 2) 10.dp else 2.dp),
            )
        }

        is MarkdownBlock.Paragraph -> BlockTextView(
            spans = block.spans,
            style = style,
            textStyle = MaterialTheme.typography.bodyLarge,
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
                ListItemView("${block.start + index}.", item, style, numberStart = block.start)
            }
        }

        is MarkdownBlock.CodeBlock -> CodeBlockView(block)

        is MarkdownBlock.Blockquote -> BlockquoteView(block, style)

        is MarkdownBlock.Callout -> CalloutView(block, style)

        // A definition is never drawn here: it moves to the Footnotes section the body closes
        // with, so an empty branch is all this arm needs to stay exhaustive.
        is MarkdownBlock.FootnoteDefinition -> Unit

        is MarkdownBlock.Table -> TableView(block, style)

        MarkdownBlock.ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
    }
}

/** How far one nesting level of list items shifts to the right. */
private val NESTED_ITEM_INDENT = 18.dp

@Composable
private fun ListItemView(
    marker: String,
    item: MarkdownListItem,
    style: InlineStyle,
    depth: Int = 0,
    numberStart: Int? = null,
) {
    Row(Modifier.fillMaxWidth().padding(start = NESTED_ITEM_INDENT * depth)) {
        if (item.checkbox == null) {
            Text(
                text = marker,
                modifier = Modifier.width(LIST_MARKER_WIDTH).padding(end = 6.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
            )
        } else {
            TaskCheckboxView(item, style, Modifier.width(LIST_MARKER_WIDTH))
        }
        Column(Modifier.weight(1f)) {
            BlockTextView(
                spans = item.spans,
                style = style,
                textStyle = MaterialTheme.typography.bodyLarge,
                lineHeight = BODY_LINE_HEIGHT,
                modifier = Modifier.fillMaxWidth(),
            )
            item.children.forEachIndexed { index, child ->
                // The kind of marker a child was written with is not kept, so nested items draw
                // as bullets; a nested ordered list keeps counting from its parent's number.
                val childMarker = if (numberStart != null) "${numberStart + index}." else "•"
                ListItemView(
                    marker = childMarker,
                    item = child,
                    style = style,
                    depth = depth + 1,
                    numberStart = numberStart?.let { it + index },
                )
            }
        }
    }
}

/**
 * One task's checkbox, drawn by hand so it sits where the bullet sat: a small rounded square the
 * row can carry, checked or not.
 *
 * A click toggles the box through [InlineStyle.onTaskToggle], which edits exactly the line the
 * item was written on and saves the note; without that path the box draws disabled — the read-only
 * meaning is the renderer's own — and only the appearance says it.
 */
@Composable
private fun TaskCheckboxView(item: MarkdownListItem, style: InlineStyle, modifier: Modifier) {
    val colors = Onyx.colors
    val checked = item.checkbox == true
    Box(
        modifier = modifier
            .padding(end = 6.dp)
            .size(18.dp)
            .clip(RoundedCornerShape(Onyx.radius.chip))
            .background(if (checked) colors.accent.copy(alpha = 0.85f) else Color.Transparent)
            .border(1.dp, colors.borderStrong, RoundedCornerShape(Onyx.radius.chip))
            .clickable(enabled = style.onTaskToggle != null) {
                style.onTaskToggle?.invoke(item.line)
            }
            .semantics {
                role = Role.Checkbox
                contentDescription =
                    "Task: ${spansPlainText(item.spans)}, ${if (checked) "done" else "not done"}"
            },
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Text(text = "✓", style = Onyx.type.badge, color = colors.onAccent)
        }
    }
}

/** The text a run of spans reads as, for a description a screen reader or a test can match. */
private fun spansPlainText(spans: List<MarkdownSpan>): String = spans.joinToString("") { span ->
    when (span) {
        is MarkdownSpan.Text -> span.text
        is MarkdownSpan.Strong -> spansPlainText(span.spans)
        is MarkdownSpan.Emphasis -> spansPlainText(span.spans)
        is MarkdownSpan.Code -> span.text
        is MarkdownSpan.WikiLink -> span.label
        is MarkdownSpan.Link -> span.label
        else -> ""
    }
}

/**
 * The callout a `> [!type] title` quote draws as: a bar and a tint in the type's color, a chip
 * with the type's name, the title row, and the body — foldable when the marker asked for it.
 *
 * The title row is the fold control when the callout folds: clicking it shows or hides the body,
 * and the chevron beside the title says which way it goes. The body renders the same blocks any
 * other part of the note does, so nested markup inside a callout renders as usual.
 */
@Composable
private fun CalloutView(block: MarkdownBlock.Callout, style: InlineStyle) {
    val colors = Onyx.colors
    val look = calloutLook(block.type)
    var expanded by remember(block) { mutableStateOf(calloutStartsExpanded(block.fold)) }
    val foldable = block.fold != CalloutFold.NotFoldable
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Onyx.radius.control))
            .background(look.color.copy(alpha = 0.10f))
            .drawBehind {
                drawRect(color = look.color, size = Size(QUOTE_BAR_WIDTH.toPx(), size.height))
            }
            .semantics { contentDescription = "Callout: ${calloutTitleText(block)}" }
            .padding(start = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (foldable) Modifier.clickable { expanded = !expanded } else Modifier)
                .padding(top = 8.dp, bottom = if (expanded) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
        ) {
            OnyxBadge(text = look.label)
            BlockTextView(
                spans = block.title ?: listOf(MarkdownSpan.Text(calloutFallbackTitle(block.type))),
                style = style,
                textStyle = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (foldable) {
                val (glyph, description) =
                    if (expanded) "▾" to "Fold callout" else "▸" to "Expand callout"
                Text(
                    text = glyph,
                    modifier = Modifier.semantics { contentDescription = description },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textSecondary,
                )
            }
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                block.blocks.forEach { inner -> MarkdownBlockView(inner, style) }
            }
        }
    }
}

/** The plain text a callout's title reads as, its fallback included. */
private fun calloutTitleText(block: MarkdownBlock.Callout): String =
    block.title?.let(::spansPlainText) ?: calloutFallbackTitle(block.type)

/**
 * The Footnotes section the body closes with: every definition the document carries, the way
 * Obsidian shows them.
 *
 * Clicking a reference highlights the definition it names here — the in-page jump a small note
 * body needs; nothing scrolls.
 */
@Composable
private fun FootnotesSection(document: MarkdownDocument, style: InlineStyle) {
    val definitions = footnoteDefinitions(document)
    if (definitions.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ITEM_SPACING)) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text(
            text = "Footnotes",
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurfaceVariant,
        )
        definitions.forEach { definition ->
            val highlighted = style.highlightedFootnote == definition.name
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (highlighted) colors.surfaceVariant.copy(alpha = 0.9f) else Color.Transparent,
                        RoundedCornerShape(Onyx.radius.chip),
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .semantics { contentDescription = "Footnote definition ${definition.name}" },
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
            ) {
                Text(
                    text = "[^${definition.name}]:",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant,
                )
                BlockTextView(
                    spans = definition.spans,
                    style = style,
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * One stretch of a block's spans: a run of styled text, or an embed on its own.
 *
 * An embed cannot live inside a `Text` — it draws a picture, a card or another note — so the spans
 * of a block are split into runs, the text runs drawn as they always were and each embed drawn as
 * the block it needs to be.
 */
private sealed interface SpanRun {
    data class Text(val spans: List<MarkdownSpan>) : SpanRun

    data class Embed(val span: MarkdownSpan.Embed) : SpanRun

    data class Image(val span: MarkdownSpan.Image) : SpanRun
}

private fun spanRuns(spans: List<MarkdownSpan>): List<SpanRun> {
    val runs = mutableListOf<SpanRun>()
    val text = mutableListOf<MarkdownSpan>()

    fun flush() {
        if (text.isNotEmpty()) {
            runs += SpanRun.Text(text.toList())
            text.clear()
        }
    }

    for (span in spans) {
        when (span) {
            is MarkdownSpan.Embed -> {
                flush()
                runs += SpanRun.Embed(span)
            }

            is MarkdownSpan.Image -> {
                flush()
                runs += SpanRun.Image(span)
            }

            else -> text += span
        }
    }
    flush()
    return runs
}

/**
 * A heading, a paragraph or a list item: the text it is made of, with every embed drawn after it.
 *
 * The one run is the common case — a block with no embed is exactly the `Text` it always was — and
 * the shared shape keeps a block's own style and spacing in one place.
 */
@Composable
private fun BlockTextView(
    spans: List<MarkdownSpan>,
    style: InlineStyle,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    val runs = if (style.embeds == null) listOf(SpanRun.Text(spans)) else spanRuns(spans)
    if (runs.singleOrNull() is SpanRun.Text) {
        WikiLinkAwareText(
            text = annotated((runs.single() as SpanRun.Text).spans, style),
            style = style,
            textStyle = textStyle,
            lineHeight = lineHeight,
            modifier = modifier,
        )
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ITEM_SPACING)) {
        runs.forEach { run ->
            when (run) {
                is SpanRun.Text -> WikiLinkAwareText(
                    text = annotated(run.spans, style),
                    style = style,
                    textStyle = textStyle,
                    lineHeight = lineHeight,
                )

                is SpanRun.Embed -> EmbedSpanView(
                    target = run.span.target,
                    heading = run.span.heading,
                    width = run.span.width,
                    style = style,
                )

                is SpanRun.Image -> EmbedSpanView(
                    target = run.span.target,
                    heading = null,
                    width = null,
                    style = style,
                    remoteImageAlt = run.span.alt,
                )
            }
        }
    }
}

/** The annotation a resolved wikilink carries, so a pointer position can name the link under it. */
private const val WIKI_LINK_TARGET = "onyx-wikilink-target"

/** How long a press has to be held before it opens the link's own context menu. */
private const val LINK_LONG_PRESS_MS = 500L

/**
 * One block of text, with the wikilink-aware pointer handling the page preview needs.
 *
 * Without a preview host this is exactly the `Text` the block always drew. With one, the pointer's
 * position is mapped onto the text layout: an offset inside a resolved wikilink's span reports that
 * link as entered, an offset in plain text or code reports the link left, and a long press — or a
 * secondary click, where the pointer has one — at a link opens the link's own context menu, whose
 * Preview item shows the same popover a hover would. Nothing is consumed, so selection, the
 * click-through and every other handler keep working as they always did.
 */
@Composable
private fun WikiLinkAwareText(
    text: AnnotatedString,
    style: InlineStyle,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    val preview = style.preview
    if (preview == null) {
        Text(text = text, modifier = modifier, style = textStyle, lineHeight = lineHeight)
        return
    }
    // Keyed on the text: a note switch may reuse this composable's slot, and a layout measured for
    // the previous note's body would map every pointer position onto the wrong characters.
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    // The block's identity as a preview host: the machine records who is showing, so a second span
    // of the same target in another block moves the popover there instead of duplicating it.
    val hostId = remember { Any() }
    var hoverPosition by remember { mutableStateOf(Offset.Zero) }
    var menuTarget by remember { mutableStateOf<String?>(null) }
    var menuPosition by remember { mutableStateOf(Offset.Zero) }

    fun targetAt(position: Offset): String? {
        val current = layout ?: return null
        val offset = current.getOffsetForPosition(position)
        return text.getStringAnnotations(WIKI_LINK_TARGET, offset, offset)
            .firstOrNull()
            ?.item
            ?.takeIf { style.exists(it) }
    }

    Box(modifier) {
        Text(
            text = text,
            onTextLayout = { layout = it },
            modifier = Modifier
                .pointerInput(text) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            when (event.type) {
                                PointerEventType.Move -> {
                                    val target = targetAt(event.changes.first().position)
                                    hoverPosition = event.changes.first().position
                                    if (target != null) {
                                        preview.machine.hoverStarted(target, host = hostId)
                                    } else {
                                        preview.machine.hoverEnded()
                                    }
                                }

                                PointerEventType.Exit -> {
                                    preview.machine.hoverEnded()
                                }
                            }
                        }
                    }
                }
                .pointerInput(text) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                targetAt(event.changes.first().position)?.let { target ->
                                    menuTarget = target
                                    menuPosition = event.changes.first().position
                                }
                            }
                        }
                    }
                }
                .pointerInput(text) {
                    // A hold that outlasts the platform's long-press timeout is a touch's context
                    // menu, the same one a secondary click opens where the pointer has buttons.
                    // Watched by hand rather than through awaitLongPressOrCancellation, whose
                    // answer a gesture the link's own click consumes — the menu must survive it.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = System.currentTimeMillis()
                        var timedOut = true
                        while (true) {
                            val remaining = LINK_LONG_PRESS_MS - (System.currentTimeMillis() - start)
                            if (remaining <= 0) break
                            val event = withTimeoutOrNull(remaining) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                            if (event == null) {
                                timedOut = true
                                break
                            }
                            if (event.changes.any { it.changedToUp() }) {
                                timedOut = false
                                break
                            }
                            if (event.changes.none { it.pressed }) {
                                timedOut = false
                                break
                            }
                        }
                        // The menu opens when the hold ends, not while the finger is still down:
                        // a popup that opens under a pressed pointer is dismissed by that pointer's
                        // own release, so the menu would never survive it.
                        if (timedOut) {
                            // A hold is not a click: consume the release at the initial pass so the
                            // link's own tap gesture sees a consumed up and does not navigate, and
                            // only then open the menu.
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.changedToUp() }) {
                                    event.changes.forEach { if (it.changedToUp()) it.consume() }
                                }
                                if (event.changes.none { it.pressed }) break
                            }
                            targetAt(down.position)?.let { target ->
                                menuTarget = target
                                menuPosition = down.position
                            }
                        }
                    }
                },
            style = textStyle,
            lineHeight = lineHeight,
        )
        // The popover rides inside the block that hosts it, so its offset is the pointer's own
        // position within this text and the preview opens where the hover happened.
        // The machine's host is the block the pointer entered last, so one preview is on the page
        // and it is drawn by the block that owns it; a second span of the same target in another
        // block takes the popover over when the pointer moves to it.
        preview.machine.previewTarget
            ?.takeIf { preview.machine.host === hostId }
            ?.let { target ->
                preview.content(target, hoverPosition)
            }
        menuTarget?.let { target ->
            DropdownMenu(
                expanded = true,
                onDismissRequest = { menuTarget = null },
                offset = DpOffset(menuPosition.x.dp, menuPosition.y.dp),
            ) {
                DropdownMenuItem(
                    text = { Text("Preview") },
                    onClick = {
                        menuTarget = null
                        preview.machine.showNow(target, host = hostId)
                    },
                )
            }
        }
    }
}

/**
 * Draws one embed: the target, already resolved against the vault the note was written in.
 *
 * A remote address is a link, because fetching from the network is not something a note pane does.
 * A target the vault cannot name is a dashed placeholder that still says what was written. A note
 * is a transclusion rendered right here, inside the chain of notes already on the page. A file is
 * an image inline, media through the host player, or a card with an open-externally action, by the
 * extension it was written with.
 */
@Composable
private fun EmbedSpanView(
    target: String,
    heading: String?,
    width: Int?,
    style: InlineStyle,
    remoteImageAlt: String? = null,
) {
    val embeds = style.embeds ?: return
    when {
        isRemoteEmbedTarget(target) -> {
            if (remoteImageAlt != null || isRemoteImageAddress(target)) {
                RemoteEmbedImageView(target, remoteImageAlt, width, embeds)
            } else {
                RemoteEmbedLink(target, style)
            }
        }

        else -> when (val resolved = embeds.resolve(target)) {
            null -> MissingEmbedView(target)

            is EmbedTarget.Note -> TransclusionView(resolved, heading, style)

            is EmbedTarget.File -> when (embedFileClass(resolved.path)) {
                EmbedFileClass.InlineImage -> EmbedImageView(resolved.path, width, embeds)
                EmbedFileClass.Audio, EmbedFileClass.Video ->
                    EmbedMediaView(resolved.path, embedFileClass(resolved.path), embeds)
                EmbedFileClass.Card -> EmbedCardView(resolved.path, embeds)
            }
        }
    }
}

/**
 * A remote image as the plain link it stays as: inline fetching from the network is deliberately
 * out of scope, so the address is all the pane shows.
 */
@Composable
private fun RemoteEmbedLink(target: String, style: InlineStyle) {
    Text(
        text = buildAnnotatedString {
            withLink(
                LinkAnnotation.Url(
                    url = target,
                    styles = TextLinkStyles(
                        SpanStyle(color = style.link, textDecoration = TextDecoration.Underline),
                    ),
                ),
            ) { append(target) }
        },
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** A remote image is fetched only after a click, with bounded bytes and request time. */
@Composable
private fun RemoteEmbedImageView(
    address: String,
    alt: String?,
    width: Int?,
    embeds: EmbedViews,
) {
    val density = LocalDensity.current
    val targetWidthPx = width?.let { with(density) { it.dp.toPx() }.toInt() } ?: EMBED_IMAGE_DEFAULT_WIDTH_PX
    var requested by remember(address, targetWidthPx) { mutableStateOf(false) }
    var loading by remember(address, targetWidthPx) { mutableStateOf(false) }
    var failed by remember(address, targetWidthPx) { mutableStateOf(false) }
    var bitmap by remember(address, targetWidthPx) { mutableStateOf<ImageBitmap?>(null) }

    if (!requested) {
        TextButton(onClick = { requested = true }) {
            Text(alt?.takeIf(String::isNotBlank) ?: "Load remote image")
        }
    } else {
        LaunchedEffect(address, targetWidthPx, requested) {
            loading = true
            failed = false
            bitmap = embeds.loadRemoteImage(address, targetWidthPx)
            failed = bitmap == null
            loading = false
        }
        when {
            bitmap != null -> Image(
                bitmap = bitmap!!,
                contentDescription = alt?.takeIf(String::isNotBlank) ?: address,
                modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp),
                contentScale = ContentScale.Fit,
            )

            loading -> EmbedNotice("Loading remote image…")
            failed -> TextButton(onClick = { requested = false }) {
                Text("Remote image could not be loaded. Tap to retry.")
            }
        }
    }
}

/**
 * The dashed placeholder an unresolvable target draws: what was written, and the fact it is not in
 * the vault — Obsidian's own missing-embed shape, drawn here by hand so the pane stays honest.
 */
@Composable
private fun MissingEmbedView(target: String) {
    val colors = Onyx.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                drawRoundRect(
                    color = colors.borderStrong,
                    cornerRadius = CornerRadius(Onyx.radius.control.toPx()),
                    style = DrawStroke(width = 1.dp.toPx(), pathEffect = dash),
                )
            }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics { contentDescription = "Missing embed: $target" },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = target,
            style = Onyx.type.body,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(text = "Missing embed", style = Onyx.type.badge, color = colors.textTertiary)
    }
}

/** A quiet one-line sentence about an embed: what it is doing, or why it drew nothing. */
@Composable
private fun EmbedNotice(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** How wide an embed without a width of its own decodes at, in pixels, so a huge picture never arrives whole. */
private val EMBED_IMAGE_DEFAULT_WIDTH_PX = 1200

/**
 * The attachment image [path] names, decoded off the frame and drawn at the width the embed asked
 * for, or at the pane's own width when it did not.
 *
 * The decode runs on [Dispatchers.IO] with the target width already resolved from the density, so
 * a huge picture never becomes a bitmap at its full resolution on its way in. While it is on its
 * way the embed holds the line it will need, and a file that will not decode names itself in an
 * error rather than leaving a hole.
 */
@Composable
private fun EmbedImageView(path: String, width: Int?, embeds: EmbedViews) {
    val density = LocalDensity.current
    val targetWidthPx = width?.let { with(density) { it.dp.toPx() }.toInt() } ?: EMBED_IMAGE_DEFAULT_WIDTH_PX
    var bitmap by remember(path, targetWidthPx) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(path) { mutableStateOf(false) }

    LaunchedEffect(path, targetWidthPx) {
        failed = false
        bitmap = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching { embeds.loadImage(path, targetWidthPx) }.getOrNull()
        }
        if (loaded == null) failed = true else bitmap = loaded
    }

    val image = bitmap
    when {
        image != null -> {
            val aspect = image.width.toFloat() / image.height.toFloat()
            Image(
                bitmap = image,
                contentDescription = "Embedded image ${path.substringAfterLast('/')}",
                modifier = Modifier
                    .then(if (width != null) Modifier.width(width.dp) else Modifier.fillMaxWidth())
                    .aspectRatio(aspect, matchHeightConstraintsFirst = false),
                contentScale = ContentScale.FillWidth,
            )
        }

        failed -> MissingEmbedView(path)

        else -> EmbedNotice("Loading ${path.substringAfterLast('/')}…")
    }
}

/**
 * The card a file that is not an image or playable media draws: its name, extension chip and the way
 * to open it with whatever the system opens such files with.
 *
 * A host that cannot open files says so in the card, where the button that offered the action sits,
 * instead of the click doing nothing and nothing saying why.
 */
@Composable
private fun EmbedCardView(path: String, embeds: EmbedViews) {
    val colors = Onyx.colors
    val name = path.substringAfterLast('/')
    val extension = name.substringAfterLast('.', "")
    var openMessage by remember(path) { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted, RoundedCornerShape(Onyx.radius.control))
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.md),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            DocumentGlyph(size = 15.dp, color = colors.textSecondary)
            Text(
                text = name,
                modifier = Modifier.weight(1f),
                style = Onyx.type.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (extension.isNotEmpty() && extension != name) {
                OnyxBadge(text = extension)
            }
            TextButton(onClick = { openMessage = embeds.open(path) }) {
                Text("Open externally", style = Onyx.type.button, color = colors.textSecondary)
            }
        }
        openMessage?.let { message ->
            Text(text = message, style = Onyx.type.caption, color = colors.dangerText)
        }
    }
}

/** Resolves a local media file off the frame, then delegates playback to a capable host. */
@Composable
private fun EmbedMediaView(path: String, mediaClass: EmbedFileClass, embeds: EmbedViews) {
    val services = host
    if (!services.supportsEmbeddedMediaPlayback) {
        EmbedCardView(path, embeds)
        return
    }

    var mediaPath by remember(path) { mutableStateOf<Path?>(null) }
    var resolved by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path) {
        resolved = false
        mediaPath = embeds.resolveMedia(path)
        resolved = true
    }

    val resolvedPath = mediaPath
    when {
        !resolved -> EmbedNotice("Preparing ${path.substringAfterLast('/')}…")
        resolvedPath == null -> EmbedNotice("This media file is unavailable inside the vault.")
        else -> services.EmbeddedMediaPlayer(resolvedPath, mediaClass, Modifier.fillMaxWidth())
    }
}

/**
 * The transclusion `![[note]]` or `![[note#heading]]` draws: the target's own rendered body, right
 * here, sliced to the section the embed named when it named one.
 *
 * The verdict is checked before anything is read — a note the page already holds, or a chain at the
 * depth cap, draws a sentence instead of another page — and the body is read and parsed off the
 * frame, the way the note pane's own body is.
 */
@Composable
private fun TransclusionView(target: EmbedTarget.Note, heading: String?, style: InlineStyle) {
    val embeds = style.embeds ?: return
    val path = target.note.path
    val blockId = target.blockId
    when (transclusionVerdict(style.chain, path)) {
        TransclusionVerdict.Cycle -> EmbedNotice(
            "This embed would show ${target.note.title} again, already on the page.",
        )

        TransclusionVerdict.TooDeep -> EmbedNotice(
            "This embed is nested too deep to show.",
        )

        TransclusionVerdict.Render -> {
            var body by remember(path) { mutableStateOf<String?>(null) }
            var failed by remember(path) { mutableStateOf(false) }
            var missingBlock by remember(path, target.blockId) { mutableStateOf(false) }

            LaunchedEffect(path) {
                failed = false
                val loaded = embeds.noteBody(path)
                if (loaded == null) failed = true else body = loaded
            }

            val bodyText = body
            when {
                failed -> MissingEmbedView(target = target.note.path)
                bodyText == null -> EmbedNotice("Embedding ${target.note.title}…")
                else -> {
                    val scope = rememberCoroutineScope()
                    val loader = remember(path, heading, blockId) {
                        NoteBodyLoader(
                            scope = scope,
                            // The slice is part of the parse: the document the pane draws is the
                            // section the embed named, or the whole note when it named none.
                            parse = { source ->
                                val parsed = parseMarkdown(source)
                                when {
                                    blockId != null -> markdownBlockSlice(source, blockId)
                                        ?.let(::parseMarkdown)
                                        ?: MarkdownDocument(emptyList())
                                    heading == null -> parsed
                                    else -> sliceToSection(parsed, heading)
                                }
                            },
                        )
                    }
                    LaunchedEffect(bodyText, heading, blockId) {
                        missingBlock = blockId != null && markdownBlockSlice(bodyText, blockId) == null
                        if (!missingBlock) loader.load(bodyText)
                    }
                    val document = loader.document
                    if (document == null) {
                        EmbedNotice("Formatting ${target.note.title}…")
                    } else if (missingBlock) {
                        MissingEmbedView(target = "${target.note.path}#^${target.blockId}")
                    } else {
                        MarkdownBody(
                            document = document,
                            exists = style.exists,
                            onWikilink = style.onWikilink,
                            modifier = Modifier.fillMaxWidth(),
                            embeds = embeds,
                            chain = style.chain + path,
                        )
                    }
                }
            }
        }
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

            is MarkdownSpan.Embed -> embedAsText(span.target, style)

            is MarkdownSpan.Image -> embedAsText(span.alt.ifBlank { span.target }, style)

            is MarkdownSpan.FootnoteRef -> appendFootnoteRef(span, style)
        }
    }
}

/**
 * Appends a footnote reference: the name, small and raised, as a click that highlights the
 * definition it names in the Footnotes section.
 *
 * A reference the document never defines stays the text it was written as — `[^name]`, dulled —
 * because a marker with nothing to jump to is not a link.
 */
private fun AnnotatedString.Builder.appendFootnoteRef(span: MarkdownSpan.FootnoteRef, style: InlineStyle) {
    if (span.name !in style.footnoteNames) {
        withStyle(SpanStyle(color = style.missing)) { append("[^") ; append(span.name) ; append("]") }
        return
    }
    withLink(
        LinkAnnotation.Clickable(
            tag = "footnote-${span.name}",
            styles = TextLinkStyles(
                SpanStyle(
                    color = style.link,
                    fontSize = 11.sp,
                    baselineShift = BaselineShift.Superscript,
                ),
            ),
            linkInteractionListener = object : LinkInteractionListener {
                override fun onClick(link: LinkAnnotation) {
                    style.onFootnoteRef(span.name)
                }
            },
        ),
    ) { append(span.name) }
}

/**
 * An embed inside a `Text`, which is where a table cell ends up: the target it names, dulled, the
 * way unmodelled markup always stays on the page. A block context draws the embed itself instead
 * (see [BlockTextView]); a cell has no block of its own to give it.
 */
private fun AnnotatedString.Builder.embedAsText(text: String, style: InlineStyle) {
    withStyle(SpanStyle(color = style.missing, background = style.codeBackground)) {
        append(text)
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
    // The annotation rides beside the link so the pointer's position can name it: this is what the
    // page preview's hover and its context menu read, and it carries the target the link was
    // written with, exactly what the click-through navigates by.
    pushStringAnnotation(WIKI_LINK_TARGET, span.target)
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
    pop()
}
