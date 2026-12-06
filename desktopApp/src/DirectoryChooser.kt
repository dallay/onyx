package com.dallay.onyx

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser

/**
 * Picks one existing directory with the platform's own chooser.
 *
 * macOS is handled by `java.awt.FileDialog`, which the JVM turns into a real folder chooser when
 * `apple.awt.fileDialogForDirectories` is set; that hint is process-wide, so this app must not use
 * `FileDialog` for anything else. Every other platform falls back to Swing's
 * `JFileChooser`, which is not native but is the only folder chooser the JDK ships there.
 *
 * Both dialogs are modal and must run on the AWT event thread, so [pick] moves there with
 * [Dispatchers.Swing]; the nested event loop keeps the window painting while the dialog is up.
 * Nothing here touches the engine: the caller opens whatever path comes back.
 */
internal object DirectoryChooser {
    private val isMac: Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac")

    /** The folder the last pick started in, so a second pick continues where the user was. */
    private var lastDirectory: File? = null

    /**
     * Shows the chooser and returns the picked directory, or `null` when the user cancelled.
     *
     * [startIn] overrides where the dialog opens; when it is absent the last picked folder is used,
     * and the user's home directory before anything has been picked.
     */
    suspend fun pick(owner: Frame?, title: String, startIn: Path? = null): Path? =
        withContext(Dispatchers.Swing) {
            val directory = startIn?.toFile()
                ?: lastDirectory
                ?: File(System.getProperty("user.home").orEmpty())
            val picked = if (isMac) {
                pickWithFileDialog(owner, title, directory)
            } else {
                pickWithSwingChooser(owner, title, directory)
            }
            picked?.let { lastDirectory = it.toFile() }
            picked
        }

    private fun pickWithFileDialog(owner: Frame?, title: String, directory: File): Path? {
        // Read by the AWT peer when it creates the native panel, so it has to be set before the
        // dialog is shown, every time: another AWT consumer in the process may have reset it.
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        val dialog = FileDialog(owner, title, FileDialog.LOAD)
        dialog.directory = directory.absolutePath
        dialog.isVisible = true
        // In directory mode the returned file is the chosen folder's own name.
        val name = dialog.file ?: return null
        return File(dialog.directory ?: directory.absolutePath, name).toPath()
    }

    private fun pickWithSwingChooser(owner: Frame?, title: String, directory: File): Path? {
        val chooser = JFileChooser(directory).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isMultiSelectionEnabled = false
            isAcceptAllFileFilterUsed = false
        }
        val answer = chooser.showDialog(owner, "Choose")
        return if (answer == JFileChooser.APPROVE_OPTION) chooser.selectedFile?.toPath() else null
    }
}
