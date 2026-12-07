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
import androidx.compose.ui.unit.dp

/**
 * The rename dialog: one field, seeded with the title the note has now.
 *
 * The field holds only the text the user is typing. Everything done with it — refusing a blank
 * title, sending the request, closing on success and leaving the count of updated notes as a quiet
 * notice — is [OnyxDesktopState.renameNote], so the window cannot rename a note in a way the tests
 * do not cover. A failure keeps the dialog on screen with the engine's own message, so the title is
 * not retyped because the engine said no.
 *
 * Renaming names the file after the new title, updates the `title` key if the note has one, and
 * rewrites every note that linked here; the id stays the stable reference. The field is the title,
 * and the hint says what happens to the file and to the links.
 */
@Composable
internal fun RenameNoteDialog(state: OnyxDesktopState) {
    val colors = Onyx.colors
    val target = state.renameTarget ?: return
    var title by remember(target.path) { mutableStateOf(target.title) }
    val titleFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { titleFocus.requestFocus() }

    fun submit() {
        if (state.renameBusy) return
        state.renameNote(title)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                submit()
                true
            }

            Key.Escape -> {
                state.cancelRename()
                true
            }

            else -> false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.renameBusy) state.cancelRename() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("Rename note", style = Onyx.type.title) },
        text = {
            Column(Modifier.fillMaxWidth().onPreviewKeyEvent(::handleKey)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(titleFocus),
                    label = { Text("Title") },
                    singleLine = true,
                )
                Spacer(Modifier.height(Onyx.space.sm))
                Text(
                    text = "Names the file after the title and rewrites the notes that link here. " +
                        "The id stays as it is.",
                    style = Onyx.type.caption,
                    color = colors.textSecondary,
                )
                state.renameError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    // The engine's own words, or the form's, in the one place the user is looking.
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.renameBusy) "Renaming…" else "Rename",
                onClick = ::submit,
                enabled = !state.renameBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelRename,
                enabled = !state.renameBusy,
            )
        },
    )
}
