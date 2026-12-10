package com.dallay.onyx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dallay.onyx.engine.SnapshotEntry

/** How tall the history list may grow inside the dialog before it scrolls instead. */
private val SNAPSHOTS_LIST_MAX_HEIGHT = 340.dp

/**
 * The snapshot browser: the recovery history of the shown note, as the engine's `snapshots`
 * command answers it — newest first, index `0` the newest, each row its index, its instant and the
 * operation that produced it.
 *
 * Every row's own Restore opens the confirmation ([RestoreConfirmDialog]) — never a restore
 * itself: the restore rewrites the whole file, so the click asks first. A refusal of the history
 * keeps the dialog open with the engine's words, as every other form here does.
 */
@Composable
internal fun SnapshotsDialog(state: OnyxDesktopState) {
    if (!state.snapshotsOpen) return
    val colors = Onyx.colors

    AlertDialog(
        onDismissRequest = { if (!state.restoreBusy) state.cancelSnapshots() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Column {
                Text("Snapshots", style = Onyx.type.title)
                Text(
                    text = state.snapshotsNote?.let { "Every write to $it saved one." }
                        ?: "Every write to the note saved one.",
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when {
                    state.snapshotsBusy && state.snapshotEntries.isEmpty() -> {
                        Text("Reading the snapshots…", style = Onyx.type.caption)
                    }

                    state.snapshotsError != null -> {
                        Text(state.snapshotsError.orEmpty(), style = Onyx.type.caption, color = colors.dangerText)
                    }

                    state.snapshotEntries.isEmpty() -> {
                        Text(
                            "No snapshots yet. Every write to this note saves one.",
                            style = Onyx.type.caption,
                        )
                    }

                    else -> {
                        Column(
                            Modifier
                                .heightIn(max = SNAPSHOTS_LIST_MAX_HEIGHT)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            state.snapshotEntries.forEachIndexed { index, entry ->
                                if (index > 0) HorizontalDivider(color = colors.border)
                                SnapshotRow(
                                    entry = entry,
                                    restoreEnabled = !state.snapshotsBusy && !state.restoreBusy,
                                    onRestore = { state.beginRestore(entry) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = state::cancelSnapshots) {
                Text("Close", style = Onyx.type.button, color = colors.textSecondary)
            }
        },
    )
}

/** One row of the history: its index, its instant, its operation, and its way back. */
@Composable
private fun SnapshotRow(entry: SnapshotEntry, restoreEnabled: Boolean, onRestore: () -> Unit) {
    val colors = Onyx.colors
    val interaction = remember(entry.index) { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                enabled = restoreEnabled,
                onClick = onRestore,
            )
            .padding(vertical = Onyx.space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        Text(
            text = entry.index.toString(),
            style = Onyx.type.badge,
            color = colors.textTertiary,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.timestamp,
                style = Onyx.type.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.op,
                style = Onyx.type.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onRestore, enabled = restoreEnabled) {
            Text("Restore", style = Onyx.type.button, color = colors.accent)
        }
    }
}

/**
 * The restore confirmation: the one step between the click and the engine.
 *
 * The wording is the engine's own framing, not a softer one: a restore rewrites the whole file
 * with the snapshot's bytes — frontmatter included — which is what makes it different from saving
 * the body. What it replaces is saved first as one more snapshot, so the same dialog can undo it.
 */
@Composable
internal fun RestoreConfirmDialog(state: OnyxDesktopState) {
    val target = state.restoreTarget ?: return
    val colors = Onyx.colors

    fun submit() {
        if (state.restoreBusy) return
        state.confirmRestore()
    }

    AlertDialog(
        onDismissRequest = { if (!state.restoreBusy) state.cancelRestore() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Restore snapshot ${target.index}?", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = "Restoring rewrites the whole file of ${state.snapshotsNote ?: "the note"} " +
                        "with the snapshot's bytes — frontmatter included — not only the body. " +
                        "What it replaces is saved as the newest snapshot, so this can be undone.",
                    style = Onyx.type.caption,
                )
                Text(
                    text = "Taken ${target.timestamp} · ${target.op}",
                    style = Onyx.type.caption,
                    color = colors.textTertiary,
                )
                state.restoreError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.restoreBusy) "Restoring…" else "Restore",
                onClick = ::submit,
                enabled = !state.restoreBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelRestore,
                enabled = !state.restoreBusy,
            )
        },
    )
}
