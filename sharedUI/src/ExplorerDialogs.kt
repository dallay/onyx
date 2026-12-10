package com.dallay.onyx

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * The explorer's four forms, one per mutation: a note inside a folder, a folder, the tree's
 * rename-or-move, and the trash confirmation.
 *
 * Each form holds only the text the user is typing. Everything done with it — the path composed
 * for the engine, the refusals before a request, the settlement after one — is
 * [OnyxDesktopState]'s, so the window cannot change the vault in a way the tests do not cover. A
 * failure keeps the form on screen with the engine's own words, so nothing is retyped because the
 * engine said no. Every form takes the keyboard when it opens, Enter submits and Escape cancels.
 */

/** The new-note form: one name, inside the folder the row named or the vault root. */
@Composable
internal fun CreateNoteInDialog(state: OnyxDesktopState) {
    val folder = state.creatingNoteFolder ?: return
    val colors = Onyx.colors
    var name by remember(folder) { mutableStateOf("") }
    val nameFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { nameFocus.requestFocus() }

    fun submit() {
        if (state.createNoteInBusy) return
        state.createNoteIn(name)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                submit()
                true
            }

            Key.Escape -> {
                state.cancelCreateNoteIn()
                true
            }

            else -> false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.createNoteInBusy) state.cancelCreateNoteIn() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("New note", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth().onPreviewKeyEvent(::handleKey)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                    label = { Text("Name") },
                    singleLine = true,
                )
                Spacer(Modifier.height(Onyx.space.sm))
                Text(
                    text = if (folder.isEmpty()) {
                        "Created empty, in the vault root. The .md is added for you."
                    } else {
                        "Created empty, in $folder. The .md is added for you."
                    },
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                state.createNoteInError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.createNoteInBusy) "Creating…" else "Create",
                onClick = ::submit,
                enabled = !state.createNoteInBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelCreateNoteIn,
                enabled = !state.createNoteInBusy,
            )
        },
    )
}

/** The new-folder form: one name, inside the folder the row named or the vault root. */
@Composable
internal fun CreateFolderInDialog(state: OnyxDesktopState) {
    val parent = state.creatingFolderParent ?: return
    val colors = Onyx.colors
    var name by remember(parent) { mutableStateOf("") }
    val nameFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { nameFocus.requestFocus() }

    fun submit() {
        if (state.createFolderBusy) return
        state.createFolderIn(name)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                submit()
                true
            }

            Key.Escape -> {
                state.cancelCreateFolderIn()
                true
            }

            else -> false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.createFolderBusy) state.cancelCreateFolderIn() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("New folder", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth().onPreviewKeyEvent(::handleKey)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                    label = { Text("Name") },
                    singleLine = true,
                )
                Spacer(Modifier.height(Onyx.space.sm))
                Text(
                    text = if (parent.isEmpty()) {
                        "Created in the vault root; the folders above it are created too."
                    } else {
                        "Created in $parent; the folders above it are created too."
                    },
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                state.createFolderError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.createFolderBusy) "Creating…" else "Create",
                onClick = ::submit,
                enabled = !state.createFolderBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelCreateFolderIn,
                enabled = !state.createFolderBusy,
            )
        },
    )
}

/**
 * The tree's rename-or-move form: one name when it renames, one destination folder when it moves.
 *
 * Both are the engine's `move` command, so the links that resolved here follow either way. The
 * rename field holds the name the file or folder has — a note's `.md` included — and the move field
 * holds the folder to move into, empty for the vault root; the name travels with the file.
 */
@Composable
internal fun TreeMoveDialog(state: OnyxDesktopState) {
    val target = state.moveTarget ?: return
    val colors = Onyx.colors
    val renames = state.moveRenames
    var name by remember(target) { mutableStateOf(target.substringAfterLast('/')) }
    var destination by remember(target) { mutableStateOf("") }
    val fieldFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { fieldFocus.requestFocus() }

    fun submit() {
        if (state.moveBusy) return
        if (renames) state.commitTreeRename(name) else state.commitTreeMove(destination)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                submit()
                true
            }

            Key.Escape -> {
                state.cancelTreeMove()
                true
            }

            else -> false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.moveBusy) state.cancelTreeMove() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text(if (renames) "Rename" else "Move", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth().onPreviewKeyEvent(::handleKey)) {
                if (renames) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                        label = { Text("Name") },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(Onyx.space.sm))
                    Text(
                        text = "Renames it inside ${target.substringBeforeLast('/', missingDelimiterValue = "the vault root")} " +
                            "and rewrites the notes that link here.",
                        style = Onyx.type.caption,
                        color = colors.textSecondary,
                    )
                } else {
                    OutlinedTextField(
                        value = destination,
                        onValueChange = { destination = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                        label = { Text("Destination folder") },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(Onyx.space.sm))
                    Text(
                        text = "Moves $target into the folder you name — empty for the vault root — " +
                            "with everything under it, and rewrites the notes that link to it.",
                        style = Onyx.type.caption,
                        color = colors.textSecondary,
                    )
                }
                state.moveError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.moveBusy) {
                    if (renames) "Renaming…" else "Moving…"
                } else {
                    if (renames) "Rename" else "Move"
                },
                onClick = ::submit,
                enabled = !state.moveBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelTreeMove,
                enabled = !state.moveBusy,
            )
        },
    )
}

/**
 * The trash confirmation: the one step between the click and the OS trash.
 *
 * Confirming hands the file to the system trash through the engine — never a permanent deletion —
 * and cancelling sends nothing at all. The wording says what the click is about to do, in the same
 * voice the menu item used, so the second step never names a different action than the first.
 */
@Composable
internal fun TrashConfirmDialog(state: OnyxDesktopState) {
    val target = state.trashTarget ?: return
    val colors = Onyx.colors

    fun submit() {
        if (state.trashBusy) return
        state.confirmTrash()
    }

    AlertDialog(
        onDismissRequest = { if (!state.trashBusy) state.cancelTrash() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Move to trash?", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = "Move $target to the system trash? It leaves the vault, and it is " +
                        "never deleted permanently.",
                    style = Onyx.type.caption,
                )
                state.trashError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.trashBusy) "Trashing…" else "Move to trash",
                onClick = ::submit,
                enabled = !state.trashBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelTrash,
                enabled = !state.trashBusy,
            )
        },
    )
}
