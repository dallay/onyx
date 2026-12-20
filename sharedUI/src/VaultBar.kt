package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import java.nio.file.Path

/** How far below its button the switcher's menu hangs, so it clears the control it came from. */
private val SWITCHER_MENU_ANCHOR_Y = 26.dp

/** How wide the path at the bottom of the menu may grow before it wraps instead. */
private val SWITCHER_MENU_PATH_WIDTH = 360.dp

/** The small caption a section of the menu carries, so its rows read as one group. */
@Composable
private fun MenuCaption(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = Onyx.space.lg, vertical = Onyx.space.xs),
        style = Onyx.type.caption,
        color = Onyx.colors.textTertiary,
    )
}

/**
 * The bar above the three panes: which vault is open, how much is in it, and the way to leave it.
 *
 * A vault path is reference data, not an input, so it is not a text field: the bar names the vault
 * the way the user named it — the folder, or the label a recent-vault rename gave it — with the
 * note count beside it, and puts the path on a tooltip and in the menu. What used to be two buttons
 * is now one compact glyph control in the same family as the tabs' close cross and the sidebar's
 * ⋯: the bar is chrome above the note, and it must not compete with the note.
 *
 * Every action it offers is the one the state already had: [OnyxDesktopState.closeVault] goes back
 * to the launcher, [OnyxDesktopState.openVault] re-reads the vault from disk, and reveal hands the
 * folder to the platform's file manager.
 */
@Composable
internal fun VaultBar(state: OnyxDesktopState) {
    val colors = Onyx.colors
    val vault = state.openedVault ?: return
    val name = remember(vault, state.recentVaults) { displayNameOf(state, vault) }
    val noteCount = state.notes.size

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceMuted)
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        // The whole label carries the path on its tooltip: that is where a path belongs on a bar
        // that has one line to spend on the vault's name.
        WithTooltip(text = vault.toString(), modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
            ) {
                VaultGlyph(size = 14.dp, color = colors.textSecondary)
                Text(
                    text = name,
                    // fill = false, so a short name does not push the count to the far edge.
                    modifier = Modifier.weight(1f, fill = false),
                    style = Onyx.type.title,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (noteCount == 1) "1 note" else "$noteCount notes",
                    style = Onyx.type.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }
        VaultSwitcher(state = state, vault = vault, name = name)
        OnyxGlyphButton(description = "Search notes", onClick = state::openGlobalSearch) { tint ->
            SearchGlyph(size = 14.dp, color = tint)
        }
        // The command palette in the place the vault's other global actions sit: one glyph beside
        // the vault menu, so the palette is reachable without its chord too — on a touch screen
        // there is no `Mod+P`, and the palette is how its commands are discovered.
        OnyxGlyphButton(description = "Command palette", onClick = state::openCommandPalette) { tint ->
            CommandPaletteGlyph(size = 14.dp, color = tint)
        }
    }
}

/**
 * The label the bar shows: the name the recent list remembers, else the folder's own name.
 *
 * This is the same rule `RecentVault.name` applies on the launcher, so a vault renamed there keeps
 * its name everywhere instead of reverting to its folder as soon as it is open.
 */
private fun displayNameOf(state: OnyxDesktopState, vault: Path): String =
    state.recentVaults.firstOrNull { it.path == vault }?.name
        ?: vault.fileName?.toString()?.takeIf { it.isNotBlank() }
        ?: vault.toString()

/**
 * The switcher: one glyph button, and the menu of everything that can be done to the open vault.
 *
 * The button is a real focus target built from [OnyxGlyphButton], so Enter and Space open the menu
 * from the keyboard and the focus ring says which control the keyboard is on. Escape closes the
 * menu — handled here as well as by the popup, so the key always lands on this menu rather than on
 * whatever the platform would dismiss next.
 */
@Composable
private fun VaultSwitcher(
    state: OnyxDesktopState,
    vault: Path,
    name: String,
) {
    // The menu's open state belongs to the window, not to this button: the command palette's
    // `Switch vault` command opens the same menu, so the two routes are one surface.
    val expanded = state.vaultMenuOpen
    Box {
        OnyxGlyphButton(
            description = "Vault menu for $name",
            onClick = state::openVaultMenu,
        ) { tint -> DisclosureGlyph(size = 12.dp, expanded = true, color = tint) }
        VaultMenu(
            state = state,
            vault = vault,
            expanded = expanded,
            onDismiss = state::closeVaultMenu,
        )
    }
}

/**
 * What the switcher opens: back to the launcher, reveal, reopen, and the path itself.
 *
 * The path is the last entry and it is text, not a control — the one place the full path is
 * readable without hovering or editing, and the one place it cannot be mistaken for an input.
 *
 * Reopen is disabled while a query runs and while a draft is open, which is exactly when the old
 * `Reopen vault` button was disabled: the state refuses both with a sentence, and a menu item that
 * is refused is better shown as unavailable than as a click that explains itself.
 */
@Composable
private fun VaultMenu(
    state: OnyxDesktopState,
    vault: Path,
    expanded: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = Onyx.colors
    val services = host
    val item = MenuDefaults.itemColors(textColor = colors.textPrimary)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.onPreviewKeyEvent { event ->
            val escapes = event.type == KeyEventType.KeyDown && event.key == Key.Escape
            if (escapes) onDismiss()
            escapes
        },
        offset = DpOffset(0.dp, SWITCHER_MENU_ANCHOR_Y),
    ) {
        DropdownMenuItem(
            text = { Text("All vaults", style = Onyx.type.body) },
            onClick = {
                onDismiss()
                state.closeVault()
            },
            colors = item,
        )
        // The vault switcher, as a section of the same menu: every vault the launcher remembers,
        // the one open marked, and a click moving to it. A switch is an open of another vault,
        // so it runs through [OnyxDesktopState.openVaultAt] — with its draft refusal, its
        // availability check and its recents reorder — and a failure keeps the current vault
        // open with the error surfaced in the banner.
        MenuCaption("Switch vault")
        state.recentVaults.forEach { entry ->
            val current = entry.path == vault
            DropdownMenuItem(
                text = { Text(entry.name, style = Onyx.type.body) },
                onClick = {
                    onDismiss()
                    state.openVaultAt(entry.path)
                },
                enabled = !current && !state.busy && !state.editing,
                trailingIcon = if (current) {
                    { Text("Current", style = Onyx.type.caption, color = colors.textTertiary) }
                } else {
                    null
                },
                colors = item,
            )
        }
        DropdownMenuItem(
            text = { Text("Manage vaults…", style = Onyx.type.body) },
            onClick = {
                onDismiss()
                state.beginManageVaults()
            },
            colors = item,
        )
        DropdownMenuItem(
            text = { Text("Whole-vault graph", style = Onyx.type.body) },
            onClick = {
                onDismiss()
                state.showWholeVault()
            },
            colors = item,
        )
        // Only a host with a file manager gets the item: one that cannot reveal a path draws no
        // control for it, so the menu never offers an action that does nothing.
        revealActionLabel(services)?.let { label ->
            DropdownMenuItem(
                text = { Text(text = label, style = Onyx.type.body) },
                onClick = {
                    onDismiss()
                    services.revealInFileManager(state.revealTarget(vault))
                },
                colors = item,
            )
        }
        DropdownMenuItem(
            text = { Text("Reopen", style = Onyx.type.body) },
            onClick = {
                onDismiss()
                state.openVault()
            },
            enabled = !state.busy && !state.editing,
            colors = item,
        )
        HorizontalDivider(Modifier.padding(vertical = Onyx.space.xs), color = colors.border)
        Text(
            text = vault.toString(),
            modifier = Modifier
                .widthIn(max = SWITCHER_MENU_PATH_WIDTH)
                .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.xs),
            style = Onyx.type.caption,
            color = colors.textTertiary,
        )
    }
}
