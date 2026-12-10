package com.dallay.onyx

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** How tall the vault list may grow inside the dialog before it scrolls instead. */
private val MANAGE_VAULTS_LIST_MAX_HEIGHT = 320.dp

/**
 * The vault manager: the vaults the launcher remembers, and the way an entry leaves the list.
 *
 * Removing an entry changes the list only — the shared rule is `removeRecent`, and the confirmation
 * is the launcher's own [RemoveVaultDialog], whose wording already says what removal means: nothing
 * on disk is touched, the folder and every note in it stay exactly where they are. The vault that
 * is open is marked, and may be removed like any other: the list is the only thing that changes.
 */
@Composable
internal fun ManageVaultsDialog(state: OnyxDesktopState) {
    if (!state.managingVaults) return
    val colors = Onyx.colors
    var removing by remember { mutableStateOf<RecentVault?>(null) }

    AlertDialog(
        onDismissRequest = state::cancelManageVaults,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Manage vaults", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = "The vaults the launcher lists. Removing one changes this list only.",
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                if (state.recentVaults.isEmpty()) {
                    Text(
                        text = "No vaults remembered yet.",
                        modifier = Modifier.padding(top = Onyx.space.md),
                        style = Onyx.type.caption,
                    )
                } else {
                    Column(
                        Modifier
                            .padding(top = Onyx.space.sm)
                            .heightIn(max = MANAGE_VAULTS_LIST_MAX_HEIGHT)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        state.recentVaults.forEachIndexed { index, entry ->
                            if (index > 0) HorizontalDivider(color = colors.border)
                            ManageVaultRow(
                                entry = entry,
                                current = entry.path == state.openedVault,
                                onRemove = { removing = entry },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = state::cancelManageVaults) {
                Text("Done", style = Onyx.type.button, color = colors.textSecondary)
            }
        },
    )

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

/** One row of the manager: the vault's name and path, the open one marked, and its Remove. */
@Composable
private fun ManageVaultRow(entry: RecentVault, current: Boolean, onRemove: () -> Unit) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Onyx.space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.name,
                style = Onyx.type.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.path.toString(),
                style = Onyx.type.caption,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (current) {
            Text(
                text = "Current",
                style = Onyx.type.caption,
                color = colors.textTertiary,
            )
        }
        TextButton(onClick = onRemove) {
            Text("Remove…", style = Onyx.type.button, color = colors.dangerText)
        }
    }
}
