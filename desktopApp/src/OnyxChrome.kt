package com.dallay.onyx

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Desktop
import java.io.File
import java.nio.file.Path

/** Whether the JVM is running on macOS, where the window frame is the app's to dress. */
internal val isMacPlatform: Boolean
    get() = System.getProperty("os.name").orEmpty().startsWith("Mac")

/**
 * Dresses the frame so the dark workspace reaches the top of the window.
 *
 * On macOS the title bar is made transparent and the content is told to extend beneath it, so the
 * band above the launcher is the launcher's own background instead of a white strip. The traffic
 * lights, window dragging, resizing and fullscreen all stay the platform's own: nothing here draws
 * over them, and the content that would sit under them is inset instead (see [OnyxChrome], which the
 * desktop host answers with those insets).
 *
 * Both calls are guarded by the platform. The three `apple.*` client properties are read only by
 * Apple's AWT peer — elsewhere they are inert strings — but the guard keeps the intent explicit and
 * the non-Apple builds honest. They have to be set before the peer is created, which is why this
 * runs from the window's first composition, before Compose shows the frame.
 *
 * This is the one part of the window's chrome that stays in the host: an Android activity has no
 * title bar to hide, so the shared screen can only consume the measurements and never the calls.
 */
internal fun applyWindowChrome(window: ComposeWindow) {
    if (!isMacPlatform) return
    val rootPane = window.rootPane
    rootPane.putClientProperty("apple.awt.fullWindowContent", true)
    rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
    // The launcher draws its own mark and name, so the native title text would only repeat it.
    rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
}

/**
 * Shows [path] in the platform's file manager, on a background thread.
 *
 * No dependency: macOS gets `open -R`, which reveals the folder in its parent and is what the menu
 * item's name promises; Windows gets `explorer /select,`; everything else opens the folder with
 * `xdg-open`. The call is fire-and-forget — a file manager that does not answer must not stall the
 * window, and the only feedback the user needs is the window that comes up.
 */
internal fun revealPathInFileManager(path: Path) {
    val target = path.toFile()
    val os = System.getProperty("os.name").orEmpty().lowercase()
    Thread {
        try {
            when {
                os.startsWith("mac") || os.startsWith("darwin") ->
                    ProcessBuilder("open", "-R", target.absolutePath).start()

                os.startsWith("windows") ->
                    ProcessBuilder("explorer", "/select,${target.absolutePath}").start()

                else -> ProcessBuilder("xdg-open", target.absolutePath).start()
            }
        } catch (_: Exception) {
            // A missing file manager is not worth an error banner; the desktop API is the fallback.
            try {
                Desktop.getDesktop().open(
                    if (target.isDirectory) target else target.parentFile ?: File("."),
                )
            } catch (_: Exception) {
                // Nothing left to try: the menu item simply did nothing.
            }
        }
    }.apply { isDaemon = true }.start()
}
