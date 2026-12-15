package com.dallay.onyx

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.awt.ComposeWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Frame
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** How far a tooltip sits below the pointer, so it never covers what it describes. */
private val TOOLTIP_OFFSET = DpOffset(0.dp, 20.dp)

/**
 * The desktop window's answer to the host contract.
 *
 * Every choice here is the one this app made before the screen was shared, kept where the screen
 * cannot see it: the traffic lights' insets, Command as the shortcut modifier on macOS, the native
 * folder chooser, `open -R` behind the reveal action, the system browser, and the one sentence the
 * window has to say about the engine binary it resolved. Android implements the same contract with
 * what a phone actually has.
 *
 * [window] is the frame a native dialog is parented to. It is `null` only in tests, where nothing
 * opens a dialog.
 */
class DesktopHostServices(
    private val window: Frame? = null,
    override val engineNotice: String? = null,
    /**
     * The vault this launch was asked to open, or `null` to start on the launcher.
     *
     * `ONYX_VAULT` names one, exactly as it names the path the window starts with, so a launch can go
     * straight to a vault: it is what makes the app runnable against a generated vault — for a
     * screenshot, for a scale measurement, for a bug that only a real one reproduces — without
     * steering a folder chooser. A launch that names nothing, or names a folder that is not there,
     * starts on the launcher, where the recents and the chooser are.
     */
    override val autoOpenVault: Path? = null,
) : HostServices {
    private val mediaRuntime: DesktopLibVlcRuntime? by lazy { DesktopLibVlcRuntime.discover() }
    override val chrome: OnyxChrome = if (isMacPlatform) {
        OnyxChrome(contentTopInset = 34.dp, sidebarTopInset = 40.dp, isMac = true)
    } else {
        OnyxChrome(contentTopInset = 12.dp, sidebarTopInset = 20.dp, isMac = false)
    }

    override val shortcutsUseCommand: Boolean get() = isMacPlatform

    override val revealMenuLabel: String?
        get() = if (isMacPlatform) "Reveal in Finder" else "Show in File Manager"

    override val canChooseFolders: Boolean get() = true

    override val supportsAudioRecording: Boolean get() = true

    override val supportsEmbeddedMediaPlayback: Boolean get() = mediaRuntime != null

    @Composable
    override fun EmbeddedMediaPlayer(path: Path, mediaClass: EmbedFileClass, modifier: Modifier) {
        val runtime = mediaRuntime ?: return
        DesktopLibVlcPlayer(path, mediaClass, runtime, modifier)
    }

    override suspend fun startAudioRecording(destination: Path): AudioCaptureResult =
        withContext(Dispatchers.IO) { startDesktopWavRecording(destination) }

    /** A desktop always has a folder chooser, so there is nothing to explain. */
    override val folderPickingLimitation: String? get() = null

    override fun defaultVaultParent(): Path =
        java.nio.file.Paths.get(System.getProperty("user.home").orEmpty())

    override suspend fun chooseFolder(title: String, startIn: Path?): Path? =
        DirectoryChooser.pick(owner = window, title = title, startIn = startIn)

    override fun revealInFileManager(path: Path) {
        revealPathInFileManager(path)
    }

    override fun openUrl(url: String) {
        val address = runCatching { URI(url) }.getOrNull() ?: return
        Thread {
            try {
                Desktop.getDesktop().browse(address)
            } catch (_: Exception) {
                // No desktop integration: fall back to the platform's own opener, and if that is
                // missing too the click simply did nothing — a link is not worth a banner.
                val os = System.getProperty("os.name").orEmpty().lowercase()
                try {
                    when {
                        os.startsWith("mac") || os.startsWith("darwin") ->
                            ProcessBuilder("open", url).start()

                        os.startsWith("windows") ->
                            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()

                        else -> ProcessBuilder("xdg-open", url).start()
                    }
                } catch (_: Exception) {
                    // See above.
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * The desktop's answer: `java.awt.Desktop` hands the file to whatever the OS opens it with.
     *
     * The checks that can fail visibly happen here, so the embed card gets a sentence to show when
     * this machine cannot open files — a headless box, or a path that is not a file any more — and
     * the opening itself goes to a daemon thread, because `Desktop.open` can wait on the platform
     * while an application launches and an embed card must not hold a frame for it.
     */
    override fun openExternally(path: Path): String? = when {
        !Desktop.isDesktopSupported() ->
            "This machine cannot open files with another app."

        !Files.isRegularFile(path) ->
            "There is no file at $path to open."

        else -> {
            Thread {
                try {
                    Desktop.getDesktop().open(path.toFile())
                } catch (_: Exception) {
                    // The OS refused the handler: the click opened nothing, which a quiet failure
                    // with no vault-side effect is the honest report for.
                }
            }.apply { isDaemon = true }.start()
            null
        }
    }

    /**
     * The desktop's answer: ImageIO reads the file subsampled to the width it will be shown at.
     *
     * The dimensions come from the header, so the step of the subsampling is chosen before any
     * pixel exists, and the read allocates roughly (width ÷ step) × (height ÷ step) — a huge
     * picture never becomes a bitmap at its full resolution on its way to a note pane.
     */
    override fun decodeImage(path: Path, maxWidthPx: Int): ImageBitmap? {
        if (maxWidthPx <= 0) return null
        return try {
            ImageIO.createImageInputStream(path.toFile()).use { input ->
                val readers = ImageIO.getImageReaders(input)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    reader.input = input
                    val width = reader.getWidth(0)
                    val height = reader.getHeight(0)
                    if (width <= 0 || height <= 0) return null
                    val parameter = reader.defaultReadParam
                    val step = maxOf(1, (width + maxWidthPx - 1) / maxWidthPx)
                    if (step > 1) {
                        parameter.setSourceSubsampling(step, step, 0, 0)
                    }
                    val image = reader.read(0, parameter)
                    image?.toComposeBitmap()
                } finally {
                    reader.dispose()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun decodeImageBytes(bytes: ByteArray, maxWidthPx: Int): ImageBitmap? {
        if (maxWidthPx <= 0) return null
        return try {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
                val readers = ImageIO.getImageReaders(input)
                if (!readers.hasNext()) return null
                val reader = readers.next()
                try {
                    reader.input = input
                    val width = reader.getWidth(0)
                    val height = reader.getHeight(0)
                    if (width <= 0 || height <= 0) return null
                    val parameter = reader.defaultReadParam
                    val step = maxOf(1, (width + maxWidthPx - 1) / maxWidthPx)
                    if (step > 1) parameter.setSourceSubsampling(step, step, 0, 0)
                    reader.read(0, parameter)?.toComposeBitmap()
                } finally {
                    reader.dispose()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * A hover surface, which is the one thing a desktop pointer has and a touch screen has not.
     *
     * The delay is short enough to feel like part of the row rather than a separate interaction, and
     * the tooltip sits under the pointer so it never covers what it describes.
     */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit) {
        val colors = Onyx.colors
        TooltipArea(
            modifier = modifier,
            delayMillis = 450,
            tooltipPlacement = TooltipPlacement.CursorPoint(offset = TOOLTIP_OFFSET),
            tooltip = {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(Onyx.radius.control))
                        .background(colors.surface)
                        .border(1.dp, colors.border, RoundedCornerShape(Onyx.radius.control))
                        .padding(horizontal = Onyx.space.md, vertical = Onyx.space.sm),
                ) {
                    Text(text = text, style = Onyx.type.caption, color = colors.textPrimary)
                }
            },
            content = content,
        )
    }
}

/**
 * The host a desktop window runs with: the frame dialogs are parented to, and the engine's notice.
 *
 * The notice is measured once, at launch, before any session exists — see [engineBinaryNotice] — so
 * the sentence describes the binary the window will actually run.
 */
fun desktopHostServices(window: ComposeWindow? = null): DesktopHostServices =
    DesktopHostServices(window = window, engineNotice = engineBinaryNotice())

/** The decoded image as the bitmap Compose draws, without a second copy of the pixels. */
private fun BufferedImage.toComposeBitmap(): ImageBitmap = toComposeImageBitmap()
