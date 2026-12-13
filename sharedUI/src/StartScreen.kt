package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.nio.file.Path

/** The widest the launcher's reading column gets; wider windows keep the content off the edges. */
private val LAUNCHER_COLUMN_WIDTH = 520.dp

/** The version the launcher reports. One line of text, not a build dependency of the window. */
internal const val ONYX_DESKTOP_VERSION: String = "0.1.0"

/**
 * What the screen shows while no vault is open.
 *
 * Two columns: the recent vaults on the left, and on the right the one place the app starts from —
 * the mark, what Onyx is, and the single panel that holds both ways in. The panel sits on the same
 * dark surface family as the window and is separated by a hairline rather than a bright card, so
 * nothing on this screen competes with the two buttons it exists for.
 *
 * A narrow window — a phone — stacks the same two things in one scrolling column instead of putting
 * a 296 dp sidebar beside a launcher that no longer fits. Whether the host opens the selected
 * folder directly or copies it into private storage is the host's business.
 *
 * Every colour, gap, radius and text style here comes from [Onyx]; the only numbers are layout
 * widths, which are geometry rather than design tokens.
 */
@Composable
internal fun StartScreen(state: OnyxDesktopState) {
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val services = host
    // Both arrangements use the host's vault picker, which answers with a local path.
    val openPickedVault: () -> Unit = {
        scope.launch {
            try {
                services.chooseVault()?.let(state::openVaultAt)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                state.report(failure.message ?: "The vault could not be copied from Files.")
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Onyx.colors.window)) {
        if (vaultLayoutFor(maxWidth) == VaultLayout.Single) {
            CompactLauncher(state, openPickedVault, onCreateVault = { creating = true })
        } else {
            Row(Modifier.fillMaxSize()) {
                RecentVaultsSidebar(state, Modifier.width(SIDEBAR_WIDTH).fillMaxHeight())
                OnyxVerticalRule()
                LauncherColumn(
                    state = state,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onOpenVault = openPickedVault,
                    onCreateVault = { creating = true },
                    scrollable = true,
                )
            }
        }
    }

    if (creating) {
        CreateVaultDialog(state = state, onDismiss = { creating = false })
    }
}

/**
 * The launcher in one column: the panel on top of the recent vaults instead of beside them.
 *
 * The order is the order of the steps — what Onyx is, the way in, and then what was opened before —
 * so a first launch reads top to bottom and a returning one scrolls past the panel it has already
 * used.
 */
@Composable
private fun CompactLauncher(
    state: OnyxDesktopState,
    onOpenVault: () -> Unit,
    onCreateVault: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Onyx.space.xxl),
    ) {
        LauncherColumn(
            state = state,
            modifier = Modifier.fillMaxWidth(),
            onOpenVault = onOpenVault,
            onCreateVault = onCreateVault,
            // The column's own scroll would be a scroll inside a scroll on a phone, which is a
            // measurement Compose refuses; the one around it in CompactLauncher is the one that runs.
            scrollable = false,
        )
        RecentVaultsSection(
            state = state,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Onyx.space.lg),
        )
    }
}

/**
 * The right column: mark, name, one line about the product, the actions, and a quiet footer.
 *
 * The top inset comes from the host's chrome, so a window that draws its content beneath the title
 * bar leaves the traffic lights their room and one with the platform's own title bar does not.
 */
@Composable
private fun LauncherColumn(
    state: OnyxDesktopState,
    modifier: Modifier,
    onOpenVault: () -> Unit,
    onCreateVault: () -> Unit,
    scrollable: Boolean,
) {
    val colors = Onyx.colors
    val topInset = host.chrome.contentTopInset
    // The column takes the height its caller gives it: the window gives it the rest of the row, and
    // the phone's single scrolling column gives it none, so it must not fill a height it cannot see.
    Box(modifier.padding(top = topInset)) {
        if (state.busy) {
            Box(Modifier.fillMaxWidth().height(2.dp).padding(horizontal = 0.dp)) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    color = colors.accent,
                    trackColor = colors.window,
                )
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = LAUNCHER_COLUMN_WIDTH)
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = Onyx.space.huge, vertical = Onyx.space.xxl),
        ) {
            Wordmark()
            Spacer(Modifier.height(Onyx.space.xxl + Onyx.space.xs))
            state.error?.let { message ->
                ErrorNote(message)
                Spacer(Modifier.height(Onyx.space.lg))
            }
            ActionPanel(
                busy = state.busy,
                onOpenVault = onOpenVault,
                onCreateVault = onCreateVault,
            )
            Spacer(Modifier.height(Onyx.space.xl))
            FooterNote()
        }
    }
}

/**
 * The mark, the wordmark, the version and the one line that says what Onyx is.
 *
 * The description is a single sentence on purpose: a launcher that explains itself in a paragraph
 * is a launcher whose buttons are not obvious.
 */
@Composable
private fun Wordmark() {
    val colors = Onyx.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.lg),
    ) {
        OnyxMark(44.dp)
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
            ) {
                Text(text = "Onyx", style = Onyx.type.display, color = colors.textPrimary)
                VersionBadge()
            }
            Spacer(Modifier.height(Onyx.space.xxs))
            Text(
                text = "A local-first Markdown vault for notes that link to each other.",
                style = Onyx.type.body,
                color = colors.textSecondary,
            )
        }
    }
}

/** The version, as quietly as it can be said: a chip, not a banner. */
@Composable
private fun VersionBadge() {
    val colors = Onyx.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(Onyx.radius.chip))
            .border(1.dp, colors.border, RoundedCornerShape(Onyx.radius.chip))
            .padding(horizontal = Onyx.space.sm, vertical = 1.dp),
    ) {
        Text(
            text = "v$ONYX_DESKTOP_VERSION",
            style = Onyx.type.badge,
            color = colors.textTertiary,
            maxLines = 1,
        )
    }
}

/**
 * The action surface: the ways in, on a panel one step above the window.
 *
 * Not a card that floats. It is the same neutral family as the window, outlined by a hairline, with
 * the actions divided by the same line — the primary button is the only filled thing, and it is
 * compact. The descriptions are what makes the two actions distinguishable: an existing folder
 * versus a new workspace.
 *
 * A host that cannot open a vault gets a sentence instead of a dead button. A host that can open a
 * vault but cannot choose a folder for a new one shows only the existing-vault action.
 */
@Composable
private fun ActionPanel(
    busy: Boolean,
    onOpenVault: () -> Unit,
    onCreateVault: () -> Unit,
) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.panel)
    val canChooseVaults = host.canChooseVaults
    val canChooseFolders = host.canChooseFolders
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.border, shape),
    ) {
        Column {
            if (canChooseVaults) {
                ActionRow(
                    title = "Open a vault",
                    description = "Use a folder of Markdown you already have.",
                    enabled = !busy,
                    onClick = onOpenVault,
                    primary = true,
                    buttonLabel = "Open…",
                )
                if (canChooseFolders) {
                    Box(Modifier.padding(horizontal = Onyx.space.xl)) { OnyxDivider() }
                    ActionRow(
                        title = "Create a vault",
                        description = "Start a new folder for a fresh workspace.",
                        enabled = !busy,
                        onClick = onCreateVault,
                        primary = false,
                        buttonLabel = "Create…",
                    )
                } else {
                    host.folderPickingLimitation?.let { LimitationNote(it) }
                }
            } else {
                host.folderPickingLimitation?.let { limitation -> LimitationNote(limitation) }
            }
        }
    }
}

/**
 * The sentence a host without a folder chooser gets instead of the picker.
 *
 * It is body copy on the panel itself, not a tooltip and not an error: nothing went wrong — the
 * platform has no way to hand an app a folder, so the app says what it does instead.
 */
@Composable
private fun LimitationNote(message: String) {
    val colors = Onyx.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Onyx.space.xl, vertical = Onyx.space.lg),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
    ) {
        Text(text = "Where your vault lives", style = Onyx.type.title, color = colors.textPrimary)
        Text(text = message, style = Onyx.type.caption, color = colors.textSecondary)
    }
}

/** One action: what it does on the left, the compact control that does it on the right. */
@Composable
private fun ActionRow(
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    primary: Boolean,
    buttonLabel: String,
) {
    val colors = Onyx.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = Onyx.space.xl, vertical = Onyx.space.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.xl),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs)) {
            Text(text = title, style = Onyx.type.title, color = colors.textPrimary)
            Text(text = description, style = Onyx.type.caption, color = colors.textSecondary)
        }
        if (primary) {
            OnyxPrimaryButton(label = buttonLabel, onClick = onClick, enabled = enabled)
        } else {
            OnyxSecondaryButton(label = buttonLabel, onClick = onClick, enabled = enabled)
        }
    }
}

/**
 * A failure, on the surface it belongs to.
 *
 * The sentence is the engine's own where the engine produced one — see `describe` in the state — so
 * the message on screen is the message the engine gave, not a paraphrase that hides it.
 */
@Composable
private fun ErrorNote(message: String) {
    val colors = Onyx.colors
    val shape = RoundedCornerShape(Onyx.radius.control)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.dangerSurface)
            .border(1.dp, colors.dangerText.copy(alpha = 0.35f), shape)
            .padding(horizontal = Onyx.space.lg, vertical = Onyx.space.md),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Onyx.space.md)) {
            OnyxDot(Onyx.space.sm, colors.dangerText, Modifier.padding(top = 5.dp))
            Text(
                text = message,
                style = Onyx.type.caption,
                color = colors.dangerText,
            )
        }
    }
}

/** The quiet line at the bottom: where the notes are and where they are not. */
@Composable
private fun FooterNote() {
    val colors = Onyx.colors
    val where = if (host.chrome.isMac) "this Mac" else "this device"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
    ) {
        OnyxDot(Onyx.space.xs + Onyx.space.xxs, colors.borderStrong)
        Text(
            text = "Local-first. Your notes stay in plain files on $where — no account, no sync.",
            style = Onyx.type.caption,
            color = colors.textTertiary,
        )
    }
}

/**
 * Asks for the folder to create the vault in and its name.
 *
 * The folder can only come from the host's chooser, so it is always something that exists; the
 * name is one path segment and [OnyxDesktopState.createVault] rejects anything else. Creating and
 * opening run off the UI thread there, so the dialog closes as soon as the request is made and the
 * launcher shows the progress and any error.
 */
@Composable
private fun CreateVaultDialog(state: OnyxDesktopState, onDismiss: () -> Unit) {
    val colors = Onyx.colors
    val scope = rememberCoroutineScope()
    val services = host
    var parent by remember { mutableStateOf(startDirectory(state, services)) }
    var name by remember { mutableStateOf("") }
    val folder = parent

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Create a vault", style = Onyx.type.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.xl)) {
                Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.xs)) {
                    Text(
                        text = "FOLDER",
                        style = Onyx.type.sectionHeader,
                        color = colors.textTertiary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
                    ) {
                        Text(
                            text = folder?.toString().orEmpty(),
                            modifier = Modifier.weight(1f),
                            style = Onyx.type.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                        TextButton(
                            onClick = {
                                scope.launch {
                                    services.chooseFolder(
                                        title = "Choose the folder for the new vault",
                                        startIn = parent,
                                    )?.let { parent = it }
                                }
                            },
                        ) {
                            Text("Choose…", style = Onyx.type.button, color = colors.accent)
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Vault name", style = Onyx.type.caption) },
                    placeholder = { Text("Research, Journal, …", style = Onyx.type.caption) },
                )
                Text(
                    text = "The folder is created inside the one above when it is not there yet.",
                    style = Onyx.type.caption,
                    color = colors.textTertiary,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    folder?.let { state.createVault(it, name) }
                    onDismiss()
                },
                enabled = name.isNotBlank() && folder != null,
            ) {
                Text(
                    text = "Create",
                    style = Onyx.type.button,
                    color = if (name.isNotBlank()) colors.accent else colors.textTertiary,
                )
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
 * Where a chooser should start: the folder holding the newest recent vault, else the host's own
 * idea of a home folder. A host with neither starts at its default, which its chooser decides.
 */
private fun startDirectory(state: OnyxDesktopState, services: HostServices): Path? =
    state.recentVaults.firstOrNull()?.path?.parent ?: services.defaultVaultParent()
