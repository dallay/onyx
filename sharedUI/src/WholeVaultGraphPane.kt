package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphcanvas.GraphCanvas
import com.dallay.onyx.graphcanvas.GraphCanvasState
import com.dallay.onyx.graphcanvas.GraphStyle
import com.dallay.onyx.graphmodel.GRAPH_ZOOM_STEP
import com.dallay.onyx.graphmodel.WholeVaultColorGroup
import com.dallay.onyx.graphmodel.WholeVaultFilters
import com.dallay.onyx.graphmodel.WHOLE_VAULT_NODE_CAP
import com.dallay.onyx.graphmodel.WholeVaultPicture
import com.dallay.onyx.graphmodel.zoomCompensatedDotScale
import java.util.UUID

/**
 * How many layout iterations the whole-vault picture may ask the engine for.
 *
 * The engine's own default, restated here because the view is what decides how much time a picture is
 * worth: six hundred iterations is the measured default in `engine/README.md`, and the simulation
 * stops before that whenever it settles.
 */
internal const val WHOLE_VAULT_LAYOUT_BUDGET: Int = 600

/**
 * How many iterations one chunk of the layout asks for.
 *
 * The whole run is a sequence of these, so each engine call is short, the picture is redrawn as it
 * comes to rest, and the pane reports real progress. A chunk is one call on the IO dispatcher: no
 * frame waits for it, and the UI thread only ever sees a published picture.
 */
internal const val WHOLE_VAULT_LAYOUT_CHUNK: Int = 100

/**
 * The seed the view lays a whole vault out with.
 *
 * A fixed seed is what makes the picture the same one on every visit and on every host; the engine is
 * deterministic for a given seed and vault, so two runs draw the same graph. It stays a positive
 * number because the protocol's `seed` is an unsigned integer.
 */
internal const val WHOLE_VAULT_LAYOUT_SEED: Long = 0x5EED_0001L

/**
 * How big a dot is drawn in the whole-vault picture, as a fraction of the neighbourhood's.
 *
 * At thirteen thousand notes a pane holds one note per few square pixels, and a seven-pixel dot hides
 * the lines around it: the first picture of a real vault looked like a cloud of dots with no
 * relationships in it at all. Shrinking only the dots — the labels, the zoom gate, the chips and the
 * culling rules are untouched — is what lets the structure be seen.
 */
internal const val WHOLE_VAULT_DOT_SCALE: Float = 0.45f

/**
 * How much coarser the name grid is than the neighbourhood's, in multiples of its cell.
 *
 * A whole vault has thousands of notes and no room for thousands of names, and text is the drawing's
 * most expensive element: a coarser grid keeps a few dozen readable names instead of a field of
 * overlapping ones, and it is measurably cheaper to draw.
 */
internal const val WHOLE_VAULT_LABEL_CELL_SCALE: Float = 3f

/**
 * The whole vault as one picture: notes laid out by the engine, with attached graph nodes drawn by
 * the same canvas the neighbourhood uses.
 *
 * This is an adapter and nothing else, like [NoteGraphPane]. The data is the engine's compact
 * `graph-all`, the positions are the engine's layout, the cap and the fitting are
 * `graphModel`'s, and the drawing — culling, the zoom gate on names, the predicate chips, the
 * hover card, pan and zoom — is `graphCanvas`. Nothing per node is composed: a picture of thirteen
 * thousand graph nodes is one canvas.
 *
 * What the pane adds is the part that is about being a *whole vault* rather than a neighbourhood:
 *
 * - It says what it is doing while the engine works, with the iteration count it has reached, and
 *   it draws the graph nodes as they arrive rather than waiting for the whole layout.
 * - It says how much of a large vault it is drawing, and how much it is not, instead of quietly
 *   truncating the picture.
 * - It is not about the selected note, so clicking one opens it and leaves this view; the picture
 *   itself is kept, so coming back costs nothing.
 */
@Composable
internal fun WholeVaultGraphPane(state: OnyxDesktopState, modifier: Modifier) {
    val picture = state.wholeVault
    val progress = state.wholeVaultProgress
    val failure = state.wholeVaultError
    Column(modifier) {
        when {
            failure != null -> Column {
                PaneMessage("The whole vault could not be drawn: $failure")
                Box(Modifier.padding(horizontal = Onyx.space.xxl)) {
                    OnyxSecondaryButton(label = "Try again", onClick = state::reloadWholeVault)
                }
            }

            picture == null && progress != null -> WholeVaultLoading(progress)

            picture == null -> PaneMessage("Opening the whole vault…")

            else -> WholeVaultBody(picture, progress, state)
        }
    }
}

/**
 * What a picture that is still being computed says: the vault's size, then the layout's progress.
 *
 * Two phases, because they are two costs: reading the vault is a query with no progress to report, and
 * the layout reports exactly how far its cooling schedule has come. The bar is determinate in the
 * second phase, so nothing animates on its own while the user waits — and once the picture is settled
 * there is no bar at all.
 */
@Composable
private fun WholeVaultLoading(progress: WholeVaultProgress) {
    val colors = Onyx.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = Onyx.space.xxl, vertical = Onyx.space.md)) {
        Text(
            text = if (progress.reading) {
                "Reading the whole vault…"
            } else {
                "Laying out ${progress.notes} notes and ${progress.edges} relationships… " +
                    "${progress.done} of ${progress.total} iterations."
            },
            style = Onyx.type.caption,
            color = colors.textSecondary,
        )
        if (!progress.reading) {
            Box(Modifier.fillMaxWidth().padding(top = Onyx.space.xs)) {
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** The picture itself: its legend, the caption that says how much of the vault is on screen, and the canvas. */
@Composable
private fun WholeVaultBody(
    picture: WholeVaultPicture,
    progress: WholeVaultProgress?,
    state: OnyxDesktopState,
) {
    // The picture is the view's identity: a new layout starts from the framing the layout chose, and
    // a refresh keeps the view the user panned to. Keyed on the vault, not on every published chunk,
    // so the notes settle in place instead of snapping back to the middle as they move.
    val view = remember(state.openedVault) { GraphCanvasState() }
    val style = wholeVaultStyle(picture)
    Column(Modifier.fillMaxSize()) {
        WholeVaultToolbar(picture = picture, view = view, busy = progress != null, state = state)
        if (picture.isEmpty) {
            val message = when {
                state.wholeVaultTimelapseVisibleNoteIndices?.isEmpty() == true -> "No notes revealed yet."
                state.notes.isEmpty() -> "This vault has no notes to draw."
                else -> "No graph nodes match these filters."
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(text = message, style = Onyx.type.body, color = Onyx.colors.textSecondary)
            }
        } else {
            WholeVaultCaption(picture)
            GraphCanvas(
                nodes = picture.nodes,
                edges = picture.edges,
                style = style,
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = view,
                description = "Graph of the whole vault, ${picture.drawnNodes} nodes",
                nodeDescription = { node ->
                    if (state.notes.any { note -> note.path == node.id }) "Open ${node.label}"
                    else "${node.styleKey}: ${node.label}"
                },
                // The note is named by the path it was drawn from, so a click opens the note the picture
                // is of rather than one that happens to share a title.
                dotScale = zoomCompensatedDotScale(WHOLE_VAULT_DOT_SCALE, view.viewport.scale),
                labelCellScale = WHOLE_VAULT_LABEL_CELL_SCALE,
                onNodeActivate = { node ->
                    val note = state.notes.firstOrNull { listed -> listed.path == node.id }
                    if (note != null) state.select(note)
                },
            )
        }
    }
}

/**
 * The legend, graph filters and position controls for the whole-vault picture.
 *
 * The kinds are the ones *on screen*, so a capped picture names the kinds it drew; the palette is the
 * window's own, from [graphKindColors]. Reset is disabled while the view is where the layout put it,
 * which the renderer's state answers, so the control cannot disagree with the picture.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WholeVaultToolbar(
    picture: WholeVaultPicture,
    view: GraphCanvasState,
    busy: Boolean,
    state: OnyxDesktopState,
) {
    val colors = Onyx.colors
    val palette = remember(colors) { graphKindColors(colors) }
    val filters = state.wholeVaultFilters
    var groupQuery by remember(state.openedVault) { mutableStateOf("") }
    var groupColorIndex by remember(state.openedVault) { mutableStateOf(0) }
    val timelapseTotal = state.notes.size
    val timelapseStarted = state.wholeVaultTimelapseVisibleNoteIndices != null ||
        state.wholeVaultTimelapseElapsedMillis > 0L || state.wholeVaultTimelapseRevealCount > 0
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Onyx.space.xxl, vertical = Onyx.space.md),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
                verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
            ) {
                picture.kinds.forEach { kind ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xs),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (kind.startsWith("group:")) {
                                        wholeVaultGroupColor(kind.removePrefix("group:"), palette)
                                    } else {
                                        graphKindColor(kind, picture.kinds, palette)
                                    },
                                ),
                        )
                        Text(
                            text = kind,
                            style = Onyx.type.badge,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
            OnyxGlyphButton(
                description = "Zoom out of the whole vault",
                onClick = { view.zoom(1f / GRAPH_ZOOM_STEP) },
            ) { tint ->
                Text(text = "−", style = Onyx.type.button, color = tint)
            }
            OnyxGlyphButton(
                description = "Zoom into the whole vault",
                onClick = { view.zoom(GRAPH_ZOOM_STEP) },
            ) { tint ->
                Text(text = "+", style = Onyx.type.button, color = tint)
            }
            OnyxSecondaryButton(
                label = "Reset view",
                onClick = view::reset,
                enabled = view.isMoved && !busy,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
            verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        ) {
            BasicTextField(
                value = filters.searchQuery,
                onValueChange = { query -> state.updateWholeVaultFilters(filters.copy(searchQuery = query)) },
                modifier = Modifier
                    .width(240.dp)
                    .border(1.dp, Onyx.colors.borderStrong, RoundedCornerShape(Onyx.radius.chip))
                    .clip(RoundedCornerShape(Onyx.radius.chip))
                    .padding(horizontal = Onyx.space.sm, vertical = Onyx.space.sm)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Search notes; supports path:, tag:, line:, /regex/ and line:/regex/"
                        editableText = AnnotatedString(filters.searchQuery)
                        setText { value ->
                            state.updateWholeVaultFilters(filters.copy(searchQuery = value.text))
                            true
                        }
                    },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Onyx.colors.textPrimary),
                cursorBrush = SolidColor(Onyx.colors.accent),
                singleLine = true,
                decorationBox = { inner ->
                    Box {
                        if (filters.searchQuery.isEmpty()) {
                            Text(
                                text = "Search… (path:, tag:, line:, /regex/)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Onyx.colors.textTertiary,
                            )
                        }
                        inner()
                    }
                },
            )
            WholeVaultFilterToggle("Attachments", filters.showAttachments) { checked ->
                state.updateWholeVaultFilters(filters.copy(showAttachments = checked))
            }
            WholeVaultFilterToggle("Tags", filters.showTags) { checked ->
                state.updateWholeVaultFilters(filters.copy(showTags = checked))
            }
            WholeVaultFilterToggle("Orphans", filters.showOrphans) { checked ->
                state.updateWholeVaultFilters(filters.copy(showOrphans = checked))
            }
            WholeVaultFilterToggle("Unresolved", filters.showUnresolved) { checked ->
                state.updateWholeVaultFilters(filters.copy(showUnresolved = checked))
            }
            OnyxSecondaryButton(
                label = "Clear filters",
                onClick = { state.updateWholeVaultFilters(WholeVaultFilters()) },
                enabled = filters != WholeVaultFilters(),
            )
        }
        state.wholeVaultQueryErrors[filters.searchQuery]?.let { error ->
            Text(
                text = error,
                modifier = Modifier.fillMaxWidth(),
                style = Onyx.type.caption,
                color = colors.dangerText,
            )
        }
        if (filters.colorGroups.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.xs)) {
                filters.colorGroups.forEach { group ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                    ) {
                        Checkbox(
                            checked = group.visible,
                            onCheckedChange = { visible ->
                                state.updateWholeVaultFilters(
                                    filters.copy(
                                        colorGroups = filters.colorGroups.map { current ->
                                            if (current.id == group.id) current.copy(visible = visible) else current
                                        },
                                    ),
                                )
                            },
                            modifier = Modifier.semantics { contentDescription = "Show group ${group.query}" },
                        )
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(wholeVaultGroupColor(group.color, palette)),
                        )
                        Text(
                            text = group.query,
                            modifier = Modifier.weight(1f),
                            style = Onyx.type.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                        OnyxSecondaryButton(
                            label = "Remove group",
                            onClick = {
                                state.updateWholeVaultFilters(
                                    filters.copy(colorGroups = filters.colorGroups.filterNot { it.id == group.id }),
                                )
                            },
                        )
                    }
                    state.wholeVaultQueryErrors[group.query]?.let { error ->
                        Text(text = error, style = Onyx.type.caption, color = colors.dangerText)
                    }
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
            verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
        ) {
            BasicTextField(
                value = groupQuery,
                onValueChange = { groupQuery = it },
                modifier = Modifier
                    .width(220.dp)
                    .border(1.dp, Onyx.colors.borderStrong, RoundedCornerShape(Onyx.radius.chip))
                    .clip(RoundedCornerShape(Onyx.radius.chip))
                    .padding(horizontal = Onyx.space.sm, vertical = Onyx.space.sm)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Color group query"
                        editableText = AnnotatedString(groupQuery)
                        setText { value ->
                            groupQuery = value.text
                            true
                        }
                    },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                singleLine = true,
                decorationBox = { inner ->
                    Box {
                        if (groupQuery.isEmpty()) {
                            Text(
                                text = "Group query (path:, tag:, line:, /regex/)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textTertiary,
                            )
                        }
                        inner()
                    }
                },
            )
            palette.forEachIndexed { index, color ->
                val selected = index == groupColorIndex
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(color)
                        .clickable { groupColorIndex = index }
                        .semantics {
                            contentDescription = "Use color ${index + 1} for new group"
                            this.selected = selected
                        },
                )
            }
            OnyxSecondaryButton(
                label = "Add color group",
                onClick = {
                    val query = groupQuery.trim()
                    if (query.isNotEmpty()) {
                        state.updateWholeVaultFilters(
                            filters.copy(
                                colorGroups = filters.colorGroups + WholeVaultColorGroup(
                                    id = UUID.randomUUID().toString(),
                                    query = query,
                                    color = "palette-$groupColorIndex",
                                ),
                            ),
                        )
                        groupQuery = ""
                    }
                },
                enabled = groupQuery.isNotBlank() && !busy,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            Text(
                text = "Timelapse ${state.wholeVaultTimelapseRevealCount.coerceAtMost(timelapseTotal)} / $timelapseTotal notes",
                style = Onyx.type.caption,
                color = colors.textSecondary,
            )
            Box(Modifier.width(120.dp)) {
                LinearProgressIndicator(
                    progress = {
                        if (timelapseTotal == 0) 0f
                        else (state.wholeVaultTimelapseRevealCount.toFloat() / timelapseTotal).coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OnyxSecondaryButton(
                label = if (state.wholeVaultTimelapsePlaying) "Pause timelapse" else "Play timelapse",
                onClick = if (state.wholeVaultTimelapsePlaying) state::pauseWholeVaultTimelapse
                else state::playWholeVaultTimelapse,
                enabled = !busy && !state.wholeVaultQueryBusy &&
                    (state.wholeVaultTimelapsePlaying || state.wholeVaultTimelapseRevealCount < timelapseTotal),
            )
            OnyxSecondaryButton(
                label = "Restart timelapse",
                onClick = state::resetWholeVaultTimelapse,
                enabled = !busy && !state.wholeVaultQueryBusy && timelapseStarted,
            )
        }
    }
}

@Composable
private fun WholeVaultFilterToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = "Show $label" },
        )
        Text(text = label, style = Onyx.type.caption, color = Onyx.colors.textSecondary)
    }
}

/**
 * What the picture is: how many nodes and relationships it holds, and — when it could not draw them
 * all — how many it left out and why.
 *
 * A silently truncated graph would be a lie about the vault, so the count of what was left out is
 * drawn above the canvas rather than hidden in a tooltip. The rule that chose what to keep is the
 * model's (`WHOLE_VAULT_NODE_CAP`, best connected first), and it is said here in the words the reader
 * needs.
 */
@Composable
private fun WholeVaultCaption(picture: WholeVaultPicture) {
    val colors = Onyx.colors
    val nodes = if (picture.drawnNodes == 1) "1 node" else "${picture.drawnNodes} nodes"
    val edges = if (picture.drawnEdges == 1) "1 relationship" else "${picture.drawnEdges} relationships"
    val text = if (picture.truncated) {
        "Drawing $nodes of ${picture.totalNodes} and $edges of ${picture.totalEdges}: " +
            "${picture.hiddenNodes} nodes are not drawn, because a picture past " +
            "$WHOLE_VAULT_NODE_CAP nodes cannot be told apart at this zoom. The best connected " +
            "nodes are the ones kept."
    } else {
        "The whole vault: $nodes, $edges."
    }
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = Onyx.space.xxl, vertical = Onyx.space.xs),
        style = Onyx.type.caption,
        color = colors.textSecondary,
    )
}

/**
 * The renderer's look for the whole vault: the window's tokens, the same palette the neighbourhood
 * uses, and no focused node — nothing in this picture is the one in the middle.
 */
@Composable
private fun wholeVaultStyle(picture: WholeVaultPicture): GraphStyle {
    val colors = Onyx.colors
    val type = Onyx.type
    val kinds = picture.kinds
    val palette = remember(colors) { graphKindColors(colors) }
    return remember(colors, type, kinds) {
        GraphStyle(
            background = colors.window,
            colorOf = { kind ->
                if (kind.startsWith("group:")) {
                    wholeVaultGroupColor(kind.removePrefix("group:"), palette)
                } else {
                    graphKindColor(kind, kinds, palette)
                }
            },
            // A whole vault's lines are most of what the picture says, and the neighbourhood's own
            // hairline colour — quiet beside a dozen edges — is invisible beside seven thousand. The
            // stronger mix is still a hairline: structure, not decoration.
            edge = lerp(colors.borderStrong, colors.textSecondary, 0.6f),
            edgeRaised = colors.accent,
            focusNode = colors.accent,
            placeholderNode = colors.textTertiary,
            nodeRing = colors.textPrimary,
            focusRing = colors.focusRing,
            label = colors.textSecondary,
            labelRaised = colors.textPrimary,
            labelHover = colors.hover,
            chipText = colors.textTertiary,
            chipTextRaised = colors.textPrimary,
            cardSurface = colors.surface,
            cardBorder = colors.border,
            cardTitle = colors.textPrimary,
            cardDetail = colors.textTertiary,
            labelStyle = type.caption,
            chipStyle = type.badge,
            cardTitleStyle = type.title,
            cardDetailStyle = type.caption,
            labelRadius = Onyx.radius.chip,
            panelRadius = Onyx.radius.control,
        )
    }
}

private fun wholeVaultGroupColor(color: String, palette: List<Color>): Color {
    if (palette.isEmpty()) return Color.Unspecified
    val selectedIndex = color.removePrefix("palette-").toIntOrNull()
    val fallbackIndex = color.hashCode().ushr(1) % palette.size
    return palette.getOrNull(selectedIndex ?: fallbackIndex) ?: palette[fallbackIndex]
}
