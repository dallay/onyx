package com.dallay.onyx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.awt.Frame
import java.nio.file.Path
import java.nio.file.Paths

private val RECENT_PANE_WIDTH = 300.dp
private val START_PROGRESS_HEIGHT = 4.dp
private val START_CONTENT_WIDTH = 620.dp

/**
 * What the window shows while no vault is open: a vault picker instead of three empty panes.
 *
 * The left column lists the vaults this user opened before and the rest of the window offers the
 * two ways to open one. The screen draws on the theme's own dark inverse surface rather than a new
 * colour scheme, and every text and button keeps the Material 3 styles the vault screen uses.
 *
 * [owner] is the window the native choosers are parented to; it is only used by the dialogs.
 */
@Composable
internal fun StartScreen(state: OnyxDesktopState, owner: Frame?) {
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    val background = MaterialTheme.colorScheme.inverseSurface

    Column(Modifier.fillMaxSize().background(background)) {
        Box(Modifier.fillMaxWidth().height(START_PROGRESS_HEIGHT)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        Row(Modifier.fillMaxSize()) {
            RecentVaultsPane(state, Modifier.width(RECENT_PANE_WIDTH).fillMaxHeight())
            VerticalDivider(color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.12f))
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = START_CONTENT_WIDTH)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 32.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Wordmark()
                    Spacer(Modifier.height(28.dp))
                    // A vault that failed to open says so here, with the picker still on screen.
                    state.error?.let { message ->
                        ErrorBanner(message)
                        Spacer(Modifier.height(20.dp))
                    }
                    VaultActions(
                        state = state,
                        onOpenFolder = {
                            scope.launch {
                                DirectoryChooser.pick(
                                    owner = owner,
                                    title = "Open folder as vault",
                                    startIn = startDirectory(state),
                                )?.let(state::openVaultAt)
                            }
                        },
                        onCreateVault = { creating = true },
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "A vault is a folder of Markdown notes. Onyx reads it in place and only " +
                            "rewrites the body you edit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.6f),
                    )
                }
            }
        }
    }

    if (creating) {
        CreateVaultDialog(
            state = state,
            owner = owner,
            onDismiss = { creating = false },
        )
    }
}

/**
 * The wordmark: a drawn mark plus the app name and what it is for.
 *
 * The mark is drawn, not loaded: a folder-shaped tile with the three nodes a vault's links form.
 * That keeps the start screen free of an image dependency.
 */
@Composable
private fun Wordmark() {
    val tile = MaterialTheme.colorScheme.inversePrimary
    val node = MaterialTheme.colorScheme.inverseSurface
    val onStart = MaterialTheme.colorScheme.inverseOnSurface

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Canvas(Modifier.size(56.dp)) {
            drawRoundRect(color = tile, cornerRadius = CornerRadius(size.width * 0.28f))
            val points = listOf(
                Offset(size.width * 0.30f, size.height * 0.68f),
                Offset(size.width * 0.70f, size.height * 0.68f),
                Offset(size.width * 0.50f, size.height * 0.30f),
            )
            val stroke = size.width * 0.025f
            drawLine(node, points[0], points[1], strokeWidth = stroke)
            drawLine(node, points[1], points[2], strokeWidth = stroke)
            drawLine(node, points[2], points[0], strokeWidth = stroke)
            points.forEach { point -> drawCircle(node, size.width * 0.07f, point) }
        }
        Column {
            Text(
                text = "Onyx",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold,
                color = onStart,
            )
            Text(
                text = "Your Markdown vault, as a knowledge graph.",
                style = MaterialTheme.typography.bodyMedium,
                color = onStart.copy(alpha = 0.72f),
            )
        }
    }
}

/** The two ways to open a vault, as rows of one card. */
@Composable
private fun VaultActions(
    state: OnyxDesktopState,
    onOpenFolder: () -> Unit,
    onCreateVault: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            ActionRow(
                title = "Open folder as vault",
                description = "Pick an existing folder of Markdown notes.",
            ) {
                // The primary way in, so it is the one filled button on the screen.
                Button(onClick = onOpenFolder, enabled = !state.busy) { Text("Open folder") }
            }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp))
            ActionRow(
                title = "Create vault",
                description = "Make a new folder and open it; empty is fine.",
            ) {
                OutlinedButton(onClick = onCreateVault, enabled = !state.busy) { Text("Create vault") }
            }
        }
    }
}

/** One title, one line of description and the action that belongs to it. */
@Composable
private fun ActionRow(
    title: String,
    description: String,
    action: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        action()
    }
}

/**
 * The left column: the vaults opened before, newest first.
 *
 * Each row is one click away from opening that vault again, and carries its own Remove so a folder
 * that moved or was deleted can be dropped without opening it. The path is one line with an
 * ellipsis: a long path must never wrap the list.
 */
@Composable
private fun RecentVaultsPane(state: OnyxDesktopState, modifier: Modifier) {
    val onStart = MaterialTheme.colorScheme.inverseOnSurface
    Column(modifier.padding(vertical = 24.dp)) {
        Text(
            text = "Recent vaults",
            modifier = Modifier.padding(horizontal = 24.dp),
            style = MaterialTheme.typography.titleSmall,
            color = onStart.copy(alpha = 0.72f),
        )
        if (state.recentVaults.isEmpty()) {
            Text(
                text = "None yet. Open a folder to begin.",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = onStart.copy(alpha = 0.6f),
            )
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(state.recentVaults, key = { it.path.toString() }) { vault ->
                    RecentVaultRow(
                        vault = vault,
                        onClick = { state.openVaultAt(vault.path) },
                        onRemove = { state.removeRecent(vault.path) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentVaultRow(vault: RecentVault, onClick: () -> Unit, onRemove: () -> Unit) {
    val onStart = MaterialTheme.colorScheme.inverseOnSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 24.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = vault.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = onStart,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = vault.path.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = onStart.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = onRemove,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                text = "Remove",
                style = MaterialTheme.typography.labelSmall,
                color = onStart.copy(alpha = 0.72f),
            )
        }
    }
}

/**
 * Asks for the folder to create the vault in and its name.
 *
 * The folder can only come from the native chooser, so it is always something that exists; the
 * name is one path segment and [OnyxDesktopState.createVault] rejects anything else. Creating and
 * opening run off the UI thread there, so the dialog closes as soon as the request is made and the
 * start screen shows the progress and any error.
 */
@Composable
private fun CreateVaultDialog(state: OnyxDesktopState, owner: Frame?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var parent by remember { mutableStateOf(startDirectory(state)) }
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create vault") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "Folder", style = MaterialTheme.typography.labelLarge)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = parent.toString(),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = {
                                scope.launch {
                                    DirectoryChooser.pick(
                                        owner = owner,
                                        title = "Choose the folder for the new vault",
                                        startIn = parent,
                                    )?.let { parent = it }
                                }
                            },
                        ) { Text("Choose…") }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Vault name") },
                    placeholder = { Text("Research, Journal, …") },
                )
                Text(
                    text = "The folder is created inside the one above when it is not there yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    state.createVault(parent, name)
                    onDismiss()
                },
                enabled = name.isNotBlank(),
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Where a chooser should start: the folder holding the newest recent vault, else the home folder.
 */
private fun startDirectory(state: OnyxDesktopState): Path =
    state.recentVaults.firstOrNull()?.path?.parent
        ?: Paths.get(System.getProperty("user.home").orEmpty())
