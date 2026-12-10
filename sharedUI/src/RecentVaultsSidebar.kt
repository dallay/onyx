package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.nio.file.Path

/** Wide enough for a long vault name and its path, narrow enough to leave the launcher the window. */
internal val SIDEBAR_WIDTH = 296.dp

/** How far below its row the actions menu hangs when the keyboard or the ⋯ control opens it. */
private val MENU_ANCHOR_Y = 42.dp

/** The padding inside a row, kept in one place so the divider under it can match. */
private val ROW_PADDING_START = 10.dp
private val ROW_PADDING_END = 6.dp

/**
 * The left column: the vaults this user opened before, as a panel that manages them.
 *
 * Each row is one vault: a folder glyph, the display name, and the path elided in the middle so
 * the tail — the part that tells two similarly named vaults apart — stays readable, with the whole
 * path on a tooltip. Clicking selects, double-clicking opens, and Enter opens the focused row.
 *
 * The same four actions are reachable three ways — right-click, the row's ⋯ control, and
 * Shift+F10 on the focused row — because a right-click menu nobody can reach from the keyboard is
 * a feature half the users cannot use. Renaming and removing both open a dialog; neither touches
 * the filesystem, and the removal dialog says so.
 */
@Composable
internal fun RecentVaultsSidebar(
    state: OnyxDesktopState,
    modifier: Modifier = Modifier,
) {
    val chrome = host.chrome
    val services = host
    val colors = Onyx.colors
    val vaults = state.recentVaults
    var selectedPath by remember { mutableStateOf<Path?>(null) }
    var renaming by remember { mutableStateOf<RecentVault?>(null) }
    var removing by remember { mutableStateOf<RecentVault?>(null) }
    // One requester per vault, kept by path: the list is short (MAX_RECENT_VAULTS), so every row
    // is composed and arrow keys can move real focus instead of guessing where the platform would
    // send it. Keying by path keeps a requester attached to its row when the order changes.
    val requesters = remember { mutableMapOf<Path, FocusRequester>() }
    fun requesterFor(path: Path): FocusRequester = requesters.getOrPut(path) { FocusRequester() }
    // A desktop draws a focus ring for the keyboard and not for the pointer; this is what tells the
    // two apart, since Compose reports focus without saying where it came from.
    var keyboardDriven by remember { mutableStateOf(false) }
    // The first row starts selected, so the panel is never a list with nothing in it to act on.
    LaunchedEffect(vaults.map { it.path }) {
        if (vaults.none { it.path == selectedPath }) selectedPath = vaults.firstOrNull()?.path
    }
    // …and it starts focused, so a key press is navigation rather than a no-op in a window with no
    // focus owner. The ring stays off until a key is actually pressed.
    LaunchedEffect(vaults.firstOrNull()?.path) {
        val first = vaults.firstOrNull() ?: return@LaunchedEffect
        requesterFor(first.path).requestFocus()
    }

    fun move(from: Int, delta: Int) {
        if (vaults.isEmpty()) return
        val next = (from + delta).coerceIn(0, vaults.lastIndex)
        selectedPath = vaults[next].path
        requesters[vaults[next].path]?.requestFocus()
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.sidebar)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) keyboardDriven = true
                false
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = Onyx.space.xl,
                    end = Onyx.space.xl,
                    top = chrome.sidebarTopInset,
                    bottom = Onyx.space.md,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RECENT VAULTS",
                style = Onyx.type.sectionHeader,
                color = colors.textTertiary,
                modifier = Modifier.weight(1f),
            )
            if (vaults.isNotEmpty()) {
                Text(
                    text = vaults.size.toString(),
                    style = Onyx.type.badge,
                    color = colors.textTertiary,
                )
            }
        }

        if (vaults.isEmpty()) {
            EmptyRecents(Modifier.padding(horizontal = Onyx.space.xl, vertical = Onyx.space.lg))
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Onyx.space.md),
            ) {
                vaults.forEachIndexed { index, vault ->
                    VaultRow(
                        vault = vault,
                        availability = state.recentAvailability[vault.path],
                        revealLabel = revealActionLabel(host),
                        selected = vault.path == selectedPath,
                        showFocusRing = keyboardDriven,
                        modifier = Modifier.fillMaxWidth(),
                        focusRequester = requesterFor(vault.path),
                        onSelect = {
                            selectedPath = vault.path
                            requesterFor(vault.path).requestFocus()
                        },
                        onOpen = { state.openVaultAt(vault.path) },
                        onReveal = { services.revealInFileManager(state.revealTarget(vault.path)) },
                        onRename = { renaming = vault },
                        onRemove = { removing = vault },
                        onMove = { delta -> move(index, delta) },
                        onPointerInteraction = { keyboardDriven = false },
                    )
                }
            }
        }
    }

    renaming?.let { vault ->
        RenameVaultDialog(
            vault = vault,
            onDismiss = { renaming = null },
            onRename = { name ->
                state.renameRecent(vault.path, name)
                renaming = null
            },
        )
    }

    removing?.let { vault ->
        RemoveVaultDialog(
            vault = vault,
            onDismiss = { removing = null },
            onRemove = {
                state.removeRecent(vault.path)
                removing = null
            },
        )
    }
}

/**
 * The recent vaults as a section of one scrolling column, for a host too narrow for the sidebar.
 *
 * It is the same rows the sidebar draws — the same menu, the same unavailable states, the same
 * removal that says it touches nothing on disk — minus the keyboard focus machinery, because it sits
 * inside a column that scrolls and a tap is the only way into it. Tapping a row opens that vault: on
 * a phone the list is the way in, not a selection to act on afterwards.
 */
@Composable
internal fun RecentVaultsSection(state: OnyxDesktopState, modifier: Modifier = Modifier) {
    val colors = Onyx.colors
    val vaults = state.recentVaults
    var renaming by remember { mutableStateOf<RecentVault?>(null) }
    var removing by remember { mutableStateOf<RecentVault?>(null) }
    val services = host
    val revealLabel = revealActionLabel(services)

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = Onyx.space.lg, bottom = Onyx.space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RECENT VAULTS",
                style = Onyx.type.sectionHeader,
                color = colors.textTertiary,
                modifier = Modifier.weight(1f),
            )
            if (vaults.isNotEmpty()) {
                Text(
                    text = vaults.size.toString(),
                    style = Onyx.type.badge,
                    color = colors.textTertiary,
                )
            }
        }
        if (vaults.isEmpty()) {
            EmptyRecents(Modifier.padding(vertical = Onyx.space.sm))
        } else {
            vaults.forEach { vault ->
                VaultRow(
                    vault = vault,
                    availability = state.recentAvailability[vault.path],
                    revealLabel = revealLabel,
                    selected = false,
                    showFocusRing = false,
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = remember(vault.path) { FocusRequester() },
                    onSelect = { state.openVaultAt(vault.path) },
                    onOpen = { state.openVaultAt(vault.path) },
                    onReveal = { services.revealInFileManager(state.revealTarget(vault.path)) },
                    onRename = { renaming = vault },
                    onRemove = { removing = vault },
                    onMove = {},
                    onPointerInteraction = {},
                )
            }
        }
    }

    renaming?.let { vault ->
        RenameVaultDialog(
            vault = vault,
            onDismiss = { renaming = null },
            onRename = { name ->
                state.renameRecent(vault.path, name)
                renaming = null
            },
        )
    }

    removing?.let { vault ->
        RemoveVaultDialog(
            vault = vault,
            onDismiss = { removing = null },
            onRemove = {
                state.removeRecent(vault.path)
                removing = null
            },
        )
    }
}

/** What the sidebar says before anything has been opened. */
@Composable
private fun EmptyRecents(modifier: Modifier = Modifier) {
    val colors = Onyx.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Onyx.space.sm)) {
        EmptyStateGlyph(28.dp, Modifier.padding(bottom = Onyx.space.xs))
        Text(text = "No vaults yet", style = Onyx.type.title, color = colors.textSecondary)
        Text(
            text = "A vault you open is remembered here, with its path and whatever name you give it.",
            style = Onyx.type.caption,
            color = colors.textTertiary,
        )
    }
}

/**
 * One vault, in the four states it can be in: at rest, under the pointer, selected, keyboard
 * focused. A vault that cannot be opened adds a fifth: it keeps its row, loses its emphasis and
 * says why in the danger colour.
 */
@Composable
private fun VaultRow(
    vault: RecentVault,
    availability: RecentVaultAvailability?,
    revealLabel: String?,
    selected: Boolean,
    showFocusRing: Boolean,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
    onOpen: () -> Unit,
    onReveal: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onMove: (delta: Int) -> Unit,
    onPointerInteraction: () -> Unit,
) {
    val colors = Onyx.colors
    val density = LocalDensity.current
    val shape = RoundedCornerShape(Onyx.radius.control)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    // Where the pointer asked for the menu; null means it is closed. The row itself is the menu's
    // anchor, so a right-click opens the menu where the click was and the ⋯ where the row starts.
    var menuAt by remember { mutableStateOf<DpOffset?>(null) }
    val unavailableLabel = when (availability) {
        RecentVaultAvailability.Missing -> "Missing"
        RecentVaultAvailability.Unreadable -> "Unreadable"
        else -> null
    }
    val unavailable = unavailableLabel != null

    Box(modifier.padding(horizontal = Onyx.space.sm, vertical = 1.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(
                    when {
                        selected -> colors.selected
                        hovered -> colors.hover
                        else -> Color.Transparent
                    },
                )
                .then(
                    if (focused && showFocusRing) {
                        Modifier.border(1.dp, colors.focusRing, shape)
                    } else {
                        Modifier
                    },
                )
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onSelect,
                    onDoubleClick = onOpen,
                )
                .pointerInput(vault.path) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Press) continue
                            onPointerInteraction()
                            if (event.buttons.isSecondaryPressed) {
                                val press = event.changes.firstOrNull() ?: continue
                                press.consume()
                                menuAt = with(density) {
                                    DpOffset(press.position.x.toDp(), press.position.y.toDp())
                                }
                            }
                        }
                    }
                }
                // The requester comes before the focus target it drives: the row itself is the
                // focusable node, not the ⋯ button inside it, so arrow keys land on the vault.
                .focusRequester(focusRequester)
                .onFocusChanged { focused = it.isFocused }
                .focusable(interactionSource = interaction)
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when {
                        event.key == Key.DirectionDown -> {
                            onMove(1)
                            true
                        }

                        event.key == Key.DirectionUp -> {
                            onMove(-1)
                            true
                        }

                        event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                            onOpen()
                            true
                        }

                        event.key == Key.Menu || (event.isShiftPressed && event.key == Key.F10) -> {
                            menuAt = DpOffset(Onyx.space.sm, MENU_ANCHOR_Y)
                            true
                        }

                        else -> false
                    }
                }
                .padding(
                    start = ROW_PADDING_START,
                    end = ROW_PADDING_END,
                    top = Onyx.space.md,
                    bottom = Onyx.space.md,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        ) {
            VaultGlyph(
                size = 18.dp,
                color = if (unavailable) colors.dangerText else colors.textSecondary,
            )
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                ) {
                    Text(
                        text = vault.name,
                        style = Onyx.type.title,
                        color = if (unavailable) colors.textSecondary else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    unavailableLabel?.let { label -> OnyxBadge(text = label, danger = true) }
                }
                PathLine(
                    path = vault.path.toString(),
                    unavailable = unavailable,
                )
            }
            OnyxGlyphButton(
                description = "Actions for ${vault.name}",
                onClick = { menuAt = DpOffset(Onyx.space.sm, MENU_ANCHOR_Y) },
            ) { tint -> MoreGlyph(14.dp, tint) }
        }

        // The selected row is marked, not only tinted: a 2 dp accent bar at its edge is what makes
        // "this is the one the keyboard is on" readable at a glance, hover or not.
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(width = 2.dp, height = 18.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(colors.accent),
            )
        }

        VaultMenu(
            vault = vault,
            revealLabel = revealLabel,
            expanded = menuAt != null,
            offset = menuAt ?: DpOffset.Zero,
            onDismiss = { menuAt = null },
            onOpen = {
                menuAt = null
                onOpen()
            },
            onReveal = {
                menuAt = null
                onReveal()
            },
            onRename = {
                menuAt = null
                onRename()
            },
            onRemove = {
                menuAt = null
                onRemove()
            },
        )
    }
}

/**
 * The vault's path, elided in the middle.
 *
 * A path ends in the part that names the vault, so the end is what a row must keep: eliding the
 * middle leaves both the start of the path — which volume it is on — and its tail readable. The
 * fit is measured against the row's real width rather than guessed from a character count, and the
 * whole path is on the tooltip, which is the only way a long path fits in a 270 dp column.
 */
@Composable
private fun PathLine(path: String, unavailable: Boolean) {
    val colors = Onyx.colors
    val style = Onyx.type.caption
    val measurer = rememberTextMeasurer()
    WithTooltip(text = path, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val available = constraints.maxWidth
            val shown = remember(path, available, style) {
                elideMiddle(path) { candidate ->
                    measurer.measure(candidate, style, maxLines = 1).size.width <= available
                }
            }
            Text(
                text = shown,
                style = style,
                color = if (unavailable) colors.textTertiary else colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * [path] shortened in the middle, keeping whole segments on both sides of the gap.
 *
 * The head is what survives first — where the vault lives — and the tail is what the eye needs —
 * the folder that names it. Segments are dropped from the middle rather than characters, so the
 * result is still a path: `/tmp/onyx-verify/…/Research Notes`. A path that already fits comes back
 * unchanged, which is what makes this safe to run on every row of the list.
 */
private fun elideMiddle(path: String, fits: (String) -> Boolean): String {
    if (fits(path)) return path
    val segments = path.split('/')
    if (segments.size <= 2) return path
    for (headCount in segments.size - 1 downTo 1) {
        val head = segments.take(headCount).joinToString("/").trimEnd('/')
        val remaining = segments.drop(headCount)
        for (tailCount in remaining.size downTo 1) {
            val tail = remaining.takeLast(tailCount).joinToString("/")
            val candidate = "$head/…/$tail"
            if (fits(candidate)) return candidate
        }
    }
    return "…/${segments.last()}"
}

/** The four things a vault row can do, in the order a desktop puts them. */
@Composable
private fun VaultMenu(
    vault: RecentVault,
    revealLabel: String?,
    expanded: Boolean,
    offset: DpOffset,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onReveal: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = Onyx.colors
    val itemColors = MenuDefaults.itemColors(
        textColor = colors.textPrimary,
    )
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = offset,
    ) {
        DropdownMenuItem(
            text = { Text("Open Vault", style = Onyx.type.body) },
            onClick = onOpen,
            colors = itemColors,
        )
        // A host that cannot show a folder draws no such item: an action that does nothing is not
        // an action, and this is the one place the menu differs between a window and a phone.
        if (revealLabel != null) {
            DropdownMenuItem(
                text = { Text(revealLabel, style = Onyx.type.body) },
                onClick = onReveal,
                colors = itemColors,
            )
        }
        DropdownMenuItem(
            text = { Text("Rename Display Name…", style = Onyx.type.body) },
            onClick = onRename,
            colors = itemColors,
        )
        HorizontalDivider(Modifier.padding(vertical = Onyx.space.xs), color = colors.border)
        DropdownMenuItem(
            text = { Text("Remove from Recent Vaults", style = Onyx.type.body) },
            onClick = onRemove,
            colors = MenuDefaults.itemColors(textColor = colors.dangerText),
        )
    }
}

/**
 * Asks for the label the row shows.
 *
 * The path is on screen while the name is edited, because renaming must not be confused with
 * moving: the vault stays where it is, and the sentence above the field says so.
 */
@Composable
private fun RenameVaultDialog(
    vault: RecentVault,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    val colors = Onyx.colors
    var value by remember(vault.path) {
        mutableStateOf(TextFieldValue(vault.name, selection = TextRange(0, vault.name.length)))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(vault.path) { focusRequester.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Rename display name", style = Onyx.type.title.copy(fontSize = 15.sp)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.md)) {
                Text(
                    text = "Only the name Onyx shows. The folder keeps its own name and stays where it is.",
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                Text(
                    text = vault.path.toString(),
                    style = Onyx.type.caption,
                    color = colors.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text("Display name", style = Onyx.type.caption) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onRename(value.text) }) {
                Text("Save", style = Onyx.type.button, color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = Onyx.type.button, color = colors.textSecondary)
            }
        },
    )
}

/**
 * Confirms dropping an entry from the list.
 *
 * The list is the only thing that changes, and the dialog says so: a "Remove" next to a folder the
 * user built over months must never be read as a delete.
 */
@Composable
internal fun RemoveVaultDialog(
    vault: RecentVault,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = Onyx.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Remove from Recent vaults?", style = Onyx.type.title.copy(fontSize = 15.sp)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.md)) {
                Text(
                    text = "\"${vault.name}\" will no longer be listed. Nothing on disk is touched: " +
                        "the folder and every note in it stay exactly where they are.",
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                Text(
                    text = vault.path.toString(),
                    style = Onyx.type.caption,
                    color = colors.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onRemove) {
                Text("Remove", style = Onyx.type.button, color = colors.dangerText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = Onyx.type.button, color = colors.textSecondary)
            }
        },
    )
}
