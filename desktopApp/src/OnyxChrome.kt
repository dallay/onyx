package com.dallay.onyx

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.awt.ComposeWindow
import java.awt.Desktop
import java.io.File
import java.nio.file.Path

/**
 * The measurements of the platform's window furniture the launcher has to leave room for.
 *
 * A window whose content is drawn beneath the title bar needs a place for the traffic lights and a
 * top inset; one with the platform's own title bar does not. The values are geometry, not design
 * tokens: the launcher's own spacing comes from [Onyx.space].
 */
internal data class OnyxChrome(
    /** How much the main column is pushed down so it does not collide with the window controls. */
    val contentTopInset: Dp,
    /** The same for the sidebar, whose first row must start below the traffic lights. */
    val sidebarTopInset: Dp,
    /** Whether this is the platform whose file manager is the Finder. */
    val isMac: Boolean,
)

/** Whether the JVM is running on macOS, where the window frame is the app's to dress. */
internal val isMacPlatform: Boolean
    get() = System.getProperty("os.name").orEmpty().startsWith("Mac")

/**
 * The chrome the launcher draws inside, measured once for this window.
 *
 * On macOS the content is drawn under a transparent title bar, so both columns leave a strip at the
 * top: the sidebar enough for the traffic lights, the launcher a little less because nothing sits
 * at its top-left. Everywhere else the platform keeps its own title bar and the content starts at
 * the top of the frame.
 */
@Composable
internal fun rememberOnyxChrome(): OnyxChrome = remember {
    if (isMacPlatform) {
        OnyxChrome(contentTopInset = 34.dp, sidebarTopInset = 40.dp, isMac = true)
    } else {
        OnyxChrome(contentTopInset = 12.dp, sidebarTopInset = 20.dp, isMac = false)
    }
}

/**
 * Dresses the frame so the dark workspace reaches the top of the window.
 *
 * On macOS the title bar is made transparent and the content is told to extend beneath it, so the
 * band above the launcher is the launcher's own background instead of a white strip. The traffic
 * lights, window dragging, resizing and fullscreen all stay the platform's own: nothing here draws
 * over them, and the content that would sit under them is inset instead (see [OnyxChrome]).
 *
 * Both calls are guarded by the platform. The two `apple.*` client properties are read only by
 * Apple's AWT peer — elsewhere they are inert strings — but the guard keeps the intent explicit and
 * the non-Apple builds honest. They have to be set before the peer is created, which is why this
 * runs from the window's first composition, before Compose shows the frame.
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
internal fun revealInFileManager(path: Path) {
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
