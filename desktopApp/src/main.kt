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
import java.nio.file.Paths

/**
 * The appearance the window opens in.
 *
 * One choice, made here for the whole application: both screens and their dialogs read the palette
 * from the theme this puts in place, so no component decides for itself and light mode cannot half
 * apply. Dark is the app's own look; [OnyxThemeMode.System] is the default so a desktop set to
 * light gets a window that matches it.
 */
private val THEME_MODE = OnyxThemeMode.System

fun main() = application {
    val scope = rememberCoroutineScope()
    val state = remember {
        OnyxDesktopState(
            scope = scope,
            engine = serveEngineSessions(),
            // The recent list is a properties file in the user's application-data directory (see
            // defaultRecentVaultsFile), so the next launch offers the same vaults again.
            recent = PropertiesRecentVaultsStore(defaultRecentVaultsFile()),
            initialVaultPath = initialVaultPathFromEnvironment(),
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
        // Tab shortcuts are read before anything inside the window sees them, so `Cmd+W` closes a
        // tab even while the body editor holds the keyboard focus.
        // The same answer the host services give: this desktop spells its shortcuts with Command
        // on macOS and with Control everywhere else.
        onPreviewKeyEvent = { event -> state.handleAppShortcut(event, isMacPlatform) },
        state = rememberWindowState(size = DpSize(1180.dp, 760.dp)),
        title = "Onyx",
    ) {
        // The screen is the shared one; what makes it a desktop window is this object — the frame
        // its dialogs belong to, the insets of its title bar, Command as its shortcut modifier, the
        // native folder chooser, and the notice about the engine binary this launch resolved. It is
        // built here, inside the window, because a native dialog needs the frame to be parented to.
        val host = remember {
            DesktopHostServices(
                window = window,
                engineNotice = engineBinaryNotice(),
                // A launch that named a vault goes straight to it: `ONYX_VAULT` is already the path
                // the window starts with, and this is the same path it opens.
                autoOpenVault = initialVaultPathFromEnvironment().takeIf { it.isNotBlank() }?.let(Paths::get),
            )
        }
        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(960, 620)
            // Before the first frame is shown, so macOS reads the properties when it builds the
            // frame rather than repainting a title bar that is already on screen.
            applyWindowChrome(window)
            // A launcher that opens behind the window you started it from has already failed at the
            // one thing it was opened for, so it asks to be frontmost once, at launch.
            window.toFront()
            window.requestFocus()
        }
        OnyxTheme(THEME_MODE) {
            OnyxScreen(state, host)
            if (confirmingClose) {
                val colors = Onyx.colors
                AlertDialog(
                    onDismissRequest = { confirmingClose = false },
                    containerColor = colors.surface,
                    titleContentColor = colors.textPrimary,
                    textContentColor = colors.textSecondary,
                    title = { Text("Discard the unsaved body?", style = Onyx.type.title) },
                    text = {
                        Text(
                            text = "The body of ${state.selected?.title ?: "this note"} has not been " +
                                "saved yet. Closing the window loses it.",
                            style = Onyx.type.caption,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                confirmingClose = false
                                quit()
                            },
                        ) {
                            Text("Discard and close", style = Onyx.type.button, color = colors.dangerText)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmingClose = false }) {
                            Text("Keep editing", style = Onyx.type.button, color = colors.textSecondary)
                        }
                    },
                )
            }
        }
    }
}
