package com.dallay.onyx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The primary action: the one filled control on the launcher.
 *
 * Compact on purpose — a 28 dp control with 14 dp of horizontal padding reads as a desktop button,
 * not as a mobile one. It takes the accent and gives it back the moment the pointer leaves, so the
 * accent stays a pointer at the one thing that is the way in.
 */
@Composable
internal fun OnyxPrimaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = Onyx.colors
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val background = when {
        !enabled -> colors.surfaceMuted
        pressed -> colors.accentPressed
        hovered -> colors.accentPressed
        else -> colors.accent
    }
    val labelColor = if (enabled) colors.onAccent else colors.textTertiary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(Onyx.radius.control))
            .background(background)
            .then(
                if (focused) {
                    Modifier.border(1.dp, colors.focusRing, RoundedCornerShape(Onyx.radius.control))
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Onyx.type.button,
            color = labelColor,
            maxLines = 1,
        )
    }
}

/**
 * The secondary action: a neutral control on the panel's own surface.
 *
 * It has the same size and shape as [OnyxPrimaryButton] and no accent at all — the border is what
 * says it is a button, which is how a desktop's own secondary buttons read.
 */
@Composable
internal fun OnyxSecondaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.control)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .clip(shape)
            .background(
                when {
                    !enabled -> colors.surface
                    pressed || hovered -> colors.selected
                    else -> colors.surfaceMuted
                },
            )
            .border(1.dp, if (focused) colors.focusRing else colors.borderStrong, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Onyx.type.button,
            color = if (enabled) colors.textPrimary else colors.textTertiary,
            maxLines = 1,
        )
    }
}

/**
 * A square, borderless control for a glyph that opens something: the actions menu of a vault row.
 *
 * It keeps the keyboard reachable: it is focusable, so the menu it opens is available without a
 * pointer, which is the only way a right-click menu is usable on a keyboard-first desktop.
 */
@Composable
internal fun OnyxGlyphButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    enabled: Boolean = true,
    content: @Composable (Color) -> Unit,
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.chip)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(if (hovered || pressed) colors.hover else Color.Transparent)
            .then(if (focused) Modifier.border(1.dp, colors.focusRing, shape) else Modifier)
            .semantics { contentDescription = description }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content(if (!enabled) colors.textTertiary else if (hovered || pressed) colors.textPrimary else colors.textSecondary)
    }
}

/**
 * [content], with [text] on a small surface under the pointer after a short delay.
 *
 * A tooltip is how a truncated path is still readable in full without widening the row, so the
 * delay is short enough to feel like part of the row rather than a separate interaction.
 *
 * What a tooltip *is* belongs to the host: a hover surface is a thing a desktop has and a touch
 * screen does not, so this delegates instead of drawing one itself. Nothing on the screen depends
 * on a tooltip to be usable — every tooltip repeats a sentence the screen also says in full.
 */
@Composable
internal fun WithTooltip(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    host.Tooltip(text = text, modifier = modifier, content = content)
}

/** A short state label: "Missing", "Unreadable". Never a shape the eye reads as an action. */
@Composable
internal fun OnyxBadge(
    text: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colors = Onyx.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(Onyx.radius.chip))
            .background(if (danger) colors.dangerSurface else colors.surfaceMuted)
            .then(
                if (onClick == null) {
                    Modifier
                } else {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                },
            )
            .padding(horizontal = Onyx.space.sm, vertical = Onyx.space.xxs),
    ) {
        Text(
            text = text,
            style = Onyx.type.badge,
            // A badge with an action behind it is a link, so it carries the accent: that is the one
            // difference between a value and something that opens.
            color = when {
                danger -> colors.dangerText
                onClick != null -> colors.accent
                else -> colors.textTertiary
            },
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

/** A hairline between two rows of the same panel. */
@Composable
internal fun OnyxDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Onyx.colors.border))
}

/**
 * A choice between a few views of one pane: a connected row of labels with the active one on the
 * accent.
 *
 * It is the shape a mode switch takes on a desktop — not a menu, not a checkbox — and it is built
 * from the same tokens as every other control, so the note pane's two views need no new visual
 * vocabulary. Each label is one focus target of its own, so Tab moves between them and the ring
 * says which one the keyboard is on.
 *
 * [descriptions], when supplied, become each label's accessible name: a mode switch whose labels are
 * verbs to a screen reader rather than nouns on a strip.
 */
@Composable
internal fun OnyxSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    descriptions: List<String> = emptyList(),
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.control)
    Row(modifier.clip(shape).border(1.dp, colors.borderStrong, shape)) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val interaction = remember(index) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val focused by interaction.collectIsFocusedAsState()
            Box(
                modifier = Modifier
                    .background(
                        when {
                            selected -> colors.accent
                            hovered -> colors.hover
                            else -> Color.Transparent
                        },
                    )
                    .then(if (focused) Modifier.border(1.dp, colors.focusRing, shape) else Modifier)
                    .semantics { descriptions.getOrNull(index)?.let { contentDescription = it } }
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = { onSelect(index) },
                    )
                    .padding(horizontal = Onyx.space.md, vertical = Onyx.space.xs),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = Onyx.type.button,
                    color = if (selected) colors.onAccent else colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A 1 dp vertical rule between two columns; the sidebar's edge. */
@Composable
internal fun OnyxVerticalRule() {
    Box(Modifier.fillMaxHeight().width(1.dp).background(Onyx.colors.border))
}

/**
 * The mark: a tile with the three nodes a vault's links make between them.
 *
 * Drawn rather than loaded, so the launcher needs no image at any density, and built only from
 * tokens: the tile is a surface, its edge the border colour, and the nodes the one accent.
 */
@Composable
internal fun OnyxMark(size: Dp, modifier: Modifier = Modifier) {
    val colors = Onyx.colors
    Canvas(modifier.size(size)) {
        val shape = CornerRadius(this.size.width * 0.24f)
        drawRoundRect(color = colors.surfaceMuted, cornerRadius = shape)
        drawRoundRect(
            color = colors.border,
            cornerRadius = shape,
            style = Stroke(width = this.size.width * 0.025f),
        )
        val nodes = listOf(
            Offset(this.size.width * 0.30f, this.size.height * 0.68f),
            Offset(this.size.width * 0.70f, this.size.height * 0.68f),
            Offset(this.size.width * 0.50f, this.size.height * 0.32f),
        )
        val stroke = this.size.width * 0.028f
        drawLine(colors.borderStrong, nodes[0], nodes[1], strokeWidth = stroke)
        drawLine(colors.borderStrong, nodes[1], nodes[2], strokeWidth = stroke)
        drawLine(colors.borderStrong, nodes[2], nodes[0], strokeWidth = stroke)
        nodes.forEach { node ->
            drawCircle(colors.accent, this.size.width * 0.065f, node)
        }
    }
}

/** A small folder, for the vault rows: filled, so it still reads at 18 dp. */
@Composable
internal fun VaultGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val tabWidth = this.size.width * 0.40f
        val tabHeight = this.size.height * 0.16f
        drawRoundRect(
            color = color,
            topLeft = Offset(this.size.width * 0.06f, this.size.height * 0.22f),
            size = Size(tabWidth, tabHeight + this.size.height * 0.10f),
            cornerRadius = CornerRadius(this.size.width * 0.06f),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(this.size.width * 0.02f, this.size.height * 0.34f),
            size = Size(this.size.width * 0.96f, this.size.height * 0.52f),
            cornerRadius = CornerRadius(this.size.width * 0.10f),
        )
    }
}

/**
 * A chevron: the disclosure control of a folder in the notes tree, pointing right while the folder
 * is closed and down while it is open.
 *
 * Drawn from the same shapes as the other glyphs rather than loaded, so it reads at 10 dp and needs
 * no asset at any density.
 */
@Composable
internal fun DisclosureGlyph(
    size: Dp,
    expanded: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(size)) {
        val stroke = this.size.width * 0.14f
        val points = if (expanded) {
            listOf(
                Offset(this.size.width * 0.26f, this.size.height * 0.38f),
                Offset(this.size.width * 0.50f, this.size.height * 0.62f),
                Offset(this.size.width * 0.74f, this.size.height * 0.38f),
            )
        } else {
            listOf(
                Offset(this.size.width * 0.38f, this.size.height * 0.26f),
                Offset(this.size.width * 0.62f, this.size.height * 0.50f),
                Offset(this.size.width * 0.38f, this.size.height * 0.74f),
            )
        }
        drawLine(color, points[0], points[1], strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, points[1], points[2], strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/**
 * A cross: the close control of a note tab.
 *
 * Drawn from two lines like the other glyphs, so it reads at 8 dp and needs no asset, and so a tab
 * strip is built from [OnyxGlyphButton] rather than from a second kind of button.
 */
@Composable
internal fun CloseGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val stroke = this.size.width * 0.16f
        val inset = this.size.width * 0.22f
        drawLine(
            color,
            Offset(inset, inset),
            Offset(this.size.width - inset, this.size.height - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color,
            Offset(this.size.width - inset, inset),
            Offset(inset, this.size.height - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** Three dots: the vault row's actions, in the place a desktop puts them. */
@Composable
internal fun MoreGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val radius = this.size.width * 0.085f
        val centerY = this.size.height * 0.5f
        listOf(0.24f, 0.5f, 0.76f).forEach { fraction ->
            drawCircle(color, radius, Offset(this.size.width * fraction, centerY))
        }
    }
}

/** A magnifying glass for the vault's global-search action. */
@Composable
internal fun SearchGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val stroke = this.size.width * 0.1f
        val center = Offset(this.size.width * 0.42f, this.size.height * 0.42f)
        val radius = this.size.width * 0.25f
        drawCircle(color, radius, center, style = Stroke(width = stroke))
        drawLine(
            color,
            Offset(center.x + radius * 0.68f, center.y + radius * 0.68f),
            Offset(this.size.width * 0.9f, this.size.height * 0.9f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * A command prompt: the chevron and underscore of a line waiting for a command.
 *
 * The command palette's glyph, drawn from the same shapes as the other glyphs so it reads at 14 dp
 * and needs no asset at any density.
 */
@Composable
internal fun CommandPaletteGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val stroke = this.size.width * 0.14f
        val chevronTop = Offset(this.size.width * 0.18f, this.size.height * 0.26f)
        val chevronTip = Offset(this.size.width * 0.44f, this.size.height * 0.46f)
        val chevronBottom = Offset(this.size.width * 0.18f, this.size.height * 0.66f)
        drawLine(color, chevronTop, chevronTip, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, chevronTip, chevronBottom, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(
            color,
            Offset(this.size.width * 0.58f, this.size.height * 0.72f),
            Offset(this.size.width * 0.86f, this.size.height * 0.72f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * A page with a folded corner: the generic file, for attachment rows in the tree and for the embed
 * card a file that is not an image draws.
 *
 * Drawn from the same shapes as the other glyphs rather than loaded, so it reads at 15 dp and needs
 * no asset at any density.
 */
@Composable
internal fun DocumentGlyph(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val stroke = this.size.width * 0.085f
        val width = this.size.width
        val height = this.size.height
        val page = Path().apply {
            moveTo(width * 0.20f, height * 0.06f)
            lineTo(width * 0.62f, height * 0.06f)
            lineTo(width * 0.80f, height * 0.24f)
            lineTo(width * 0.80f, height * 0.94f)
            lineTo(width * 0.20f, height * 0.94f)
            close()
        }
        drawPath(page, color, style = Stroke(width = stroke, join = StrokeJoin.Round))
        drawLine(
            color,
            Offset(width * 0.62f, height * 0.06f),
            Offset(width * 0.62f, height * 0.24f),
            strokeWidth = stroke,
        )
        drawLine(
            color,
            Offset(width * 0.62f, height * 0.24f),
            Offset(width * 0.80f, height * 0.24f),
            strokeWidth = stroke,
        )
    }
}

/** A filled dot, used as a separator before the footer note. */
@Composable
internal fun OnyxDot(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        drawCircle(color, this.size.width * 0.5f)
    }
}

/**
 * Draws a ring of nodes for empty states: the same three links as the mark, at a quieter volume.
 *
 * A separate function from [OnyxMark] because an empty sidebar wants a hint of the same shape rather
 * than the app's badge repeated three times.
 */
@Composable
internal fun EmptyStateGlyph(size: Dp, modifier: Modifier = Modifier) {
    val colors = Onyx.colors
    Canvas(modifier.size(size)) {
        drawGlyph(colors.border, colors.borderStrong)
    }
}

private fun DrawScope.drawGlyph(outer: Color, inner: Color) {
    val stroke = size.width * 0.03f
    drawRoundRect(
        color = inner,
        cornerRadius = CornerRadius(size.width * 0.14f),
        style = Stroke(width = stroke),
    )
    val points = listOf(
        Offset(size.width * 0.32f, size.height * 0.66f),
        Offset(size.width * 0.68f, size.height * 0.66f),
        Offset(size.width * 0.50f, size.height * 0.36f),
    )
    drawLine(inner, points[0], points[1], strokeWidth = stroke)
    drawLine(inner, points[1], points[2], strokeWidth = stroke)
    drawLine(inner, points[2], points[0], strokeWidth = stroke)
    points.forEach { drawCircle(outer, size.width * 0.05f, it) }
}
