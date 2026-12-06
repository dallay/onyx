package com.dallay.onyx

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension

fun main() = application {
    val scope = rememberCoroutineScope()
    val state = remember {
        OnyxDesktopState(
            scope = scope,
            engine = serveEngineSessions(),
            // The recent list is a properties file in the user's application-data directory (see
            // defaultRecentVaultsFile), so the next launch offers the same vaults again.
            recent = PropertiesRecentVaultsStore(defaultRecentVaultsFile()),
        )
    }
    var confirmingClose by remember { mutableStateOf(false) }

    fun quit() {
        state.close()
        exitApplication()
    }

    // Closing the window is what ends the engine: the client closes the process, and the effect
    // covers a shutdown the close handler does not see. Both are idempotent.
    DisposableEffect(Unit) {
        onDispose { state.close() }
    }

    Window(
        onCloseRequest = {
            // Only Save and Cancel drop a draft, so closing asks before it does.
            if (state.hasUnsavedDraft) confirmingClose = true else quit()
        },
        state = rememberWindowState(size = DpSize(1380.dp, 880.dp)),
        title = "Onyx",
    ) {
        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(960, 620)
        }
        OnyxDesktopScreen(state, window)
        if (confirmingClose) {
            AlertDialog(
                onDismissRequest = { confirmingClose = false },
                title = { Text("Discard the unsaved body?") },
                text = {
                    Text(
                        "The body of ${state.selected?.title ?: "this note"} has not been saved yet. " +
                            "Closing the window loses it.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmingClose = false
                            quit()
                        },
                    ) { Text("Discard and close") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmingClose = false }) { Text("Keep editing") }
                },
            )
        }
    }
}
