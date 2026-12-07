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

/** How the form splits the one tags field: the separators a reader already types in a vault. */
private val TAG_SEPARATORS = charArrayOf(',', ' ', '\t')

/**
 * The create-note form: a title, a type and optional tags.
 *
 * The form holds only the text the user is typing. Everything it does with that text — refusing a
 * blank title, sending the request, opening the note and closing the form — is
 * [OnyxDesktopState.createNote], so the window cannot create a note in a way the tests do not
 * cover. A failure keeps the form on screen with the engine's own message under the fields, so the
 * title is never retyped because the engine said no.
 *
 * The title takes the keyboard when the form opens, Enter submits and Escape cancels: the whole
 * flow is reachable without a pointer.
 */
@Composable
internal fun CreateNoteDialog(state: OnyxDesktopState) {
    val colors = Onyx.colors
    var title by remember { mutableStateOf("") }
    // Seeded once, from the vault as it is now: the commonest kind this vault already holds.
    var type by remember { mutableStateOf(state.suggestedType()) }
    var tags by remember { mutableStateOf("") }
    val titleFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { titleFocus.requestFocus() }

    fun submit() {
        if (state.createBusy) return
        state.createNote(
            title = title,
            type = type,
            tags = tags.split(*TAG_SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() },
        )
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                submit()
                true
            }

            Key.Escape -> {
                state.cancelCreate()
                true
            }

            else -> false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.createBusy) state.cancelCreate() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("New note", style = Onyx.type.title) },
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
                OutlinedTextField(
                    value = type,
                    onValueChange = { type = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Type") },
                    singleLine = true,
                )
                Spacer(Modifier.height(Onyx.space.sm))
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Tags (optional, separated by commas)") },
                    singleLine = true,
                )
                state.createError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    // The engine's own words, or the form's, in the one place the user is looking.
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            OnyxPrimaryButton(
                label = if (state.createBusy) "Creating…" else "Create",
                onClick = ::submit,
                enabled = !state.createBusy,
            )
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = "Cancel",
                onClick = state::cancelCreate,
                enabled = !state.createBusy,
            )
        },
    )
}
