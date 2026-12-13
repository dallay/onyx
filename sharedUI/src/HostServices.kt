package com.dallay.onyx

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import java.nio.file.Path

/**
 * The measurements of the platform's window furniture the screen has to leave room for.
 *
 * A window whose content is drawn beneath the title bar needs a place for the traffic lights and a
 * top inset; one with the platform's own title bar does not. The values are geometry, not design
 * tokens: the screen's own spacing comes from [Onyx.space].
 */
@Immutable
data class OnyxChrome(
    /** How much the main column is pushed down so it does not collide with the window controls. */
    val contentTopInset: Dp,
    /** The same for the sidebar, whose first row must start below the traffic lights. */
    val sidebarTopInset: Dp,
    /** Whether this is the platform whose file manager is the Finder. */
    val isMac: Boolean,
)

/** One host recording session. [stop] blocks and must run on an I/O dispatcher. */
interface AudioRecordingSession {
    /** The final WAV path after [stop] succeeds. */
    val destination: Path

    /** Stops capture, writes the WAV header and atomically publishes [destination]. */
    fun stop(): Path

    /** Stops capture and removes its temporary PCM data without creating the WAV. */
    fun cancel()
}

/** The result of starting a host's microphone capture. */
sealed interface AudioCaptureResult {
    /** Capture started; the UI retains [session] until Stop or Cancel. */
    data class Started(val session: AudioRecordingSession) : AudioCaptureResult

    /** Permission, device or filesystem prevented capture. */
    data class Failure(val message: String) : AudioCaptureResult
}

/**
 * Everything the shared screen needs from the host it is drawn in, and nothing else.
 *
 * The screen is one implementation for every host — the same composables draw a macOS window and an
 * Android activity (see `design/README.md`) — so the handful of things that genuinely differ between
 * the two are named here instead of being tested for inside composables. A host that cannot do something says so
 * through the contract — [revealMenuLabel] is `null` on Android — and the screen then draws no
 * control for it, so an unsupported action can never become a dead button.
 *
 * The engine is deliberately *not* part of this: a host opens its own [EngineSessionFactory] and
 * hands the state a client. Only [engineNotice] is here, because a missing desktop binary is a
 * sentence the window shows while Android, which loads its engine from the APK, has nothing to say.
 */
interface HostServices {
    /** The insets the window furniture needs, measured once per host. */
    val chrome: OnyxChrome

    /** Whether application shortcuts are spelled with Command, as macOS does, rather than Ctrl. */
    val shortcutsUseCommand: Boolean

    /**
     * The one thing the host has to say about the engine it runs, or `null` when it has nothing.
     *
     * Desktop fills this with the staleness notice of the release binary it resolved; Android loads
     * a `.so` from the APK and answers `null`.
     */
    val engineNotice: String?

    /**
     * How this host names the action that shows a path in its file manager, or `null` when it has
     * no such concept. The screen draws no reveal control when this is `null`.
     */
    val revealMenuLabel: String?

    /** Whether the host can show a folder chooser. When it cannot, the launcher says why. */
    val canChooseFolders: Boolean

    /** Whether the host can open an existing vault, directly or by importing a private copy. */
    val canChooseVaults: Boolean get() = canChooseFolders

    /**
     * Why the launcher cannot open an arbitrary folder, in the words the user reads, or `null`.
     *
     * The screen shows this where the user would look for a folder picker, so a host without one
     * explains itself instead of failing silently.
     */
    val folderPickingLimitation: String?

    /**
     * A vault the host wants opened once, as the screen appears, or `null` when the host starts on
     * the launcher.
     *
     * Android uses it for the app-private vault it seeds on first run; desktop has none, because
     * which vault to open is the user's choice there.
     */
    val autoOpenVault: Path?

    /** Whether this host can record audio to a vault attachment. */
    val supportsAudioRecording: Boolean get() = false

    /** Whether this host embeds audio and video playback in the note renderer. */
    val supportsEmbeddedMediaPlayback: Boolean get() = false

    /** Draws the host's player for a verified media file. */
    @Composable
    fun EmbeddedMediaPlayer(path: Path, mediaClass: EmbedFileClass, modifier: Modifier = Modifier) {
        Text(
            text = "${mediaClass.name} playback is unavailable for ${path.fileName} on this platform.",
            modifier = modifier,
        )
    }

    /** Where a folder chooser starts when the screen has no better idea, or `null` for none. */
    fun defaultVaultParent(): Path?

    /**
     * Shows the platform's folder chooser and returns the folder the user picked, or `null` when
     * they cancelled or this host cannot choose ([canChooseFolders]).
     */
    suspend fun chooseFolder(title: String, startIn: Path?): Path?

    /** Opens the folder the user picked as a vault, returning a local filesystem path. */
    suspend fun chooseVault(): Path? = chooseFolder("Open folder as vault", defaultVaultParent())

    /** Requests microphone access if needed and starts a WAV recording at [destination]. */
    suspend fun startAudioRecording(destination: Path): AudioCaptureResult =
        AudioCaptureResult.Failure("Audio recording is not available on this device.")

    /**
     * Shows [path] in the platform's file manager. A host whose [revealMenuLabel] is `null` never
     * has this called; a host that has one must not block the caller while doing it.
     */
    fun revealInFileManager(path: Path)

    /** Hands [url] to whatever opens addresses on this platform. */
    fun openUrl(url: String)

    /**
     * Opens [path] with the platform's default handler for its type — the system's own player for
     * an audio file, its viewer for a PDF — and answers the sentence the user reads when this host
     * cannot open files at all, or `null` once the opening is under way.
     *
     * The default is the honest one: a host that does not spell an opener says so instead of doing
     * nothing, and the embed that offered the action shows the sentence beside it.
     */
    fun openExternally(path: Path): String? =
        "Opening files with another app is not available here."

    /**
     * Decodes the image at [path] as a bitmap no wider than [maxWidthPx], or `null` when this host
     * cannot decode images or the file does not hold one.
     *
     * Downsampled on purpose: a huge picture must never reach memory at its full resolution just to
     * be shown at the width of a note, so the host reads as little of the file as the answer needs.
     * Runs on the caller's dispatcher, which the embed keeps off the frame.
     */
    fun decodeImage(path: Path, maxWidthPx: Int): ImageBitmap? = null

    /** Decodes already size-limited remote image bytes at [maxWidthPx], or `null` if unsupported. */
    fun decodeImageBytes(bytes: ByteArray, maxWidthPx: Int): ImageBitmap? = null

    /**
     * Draws [content], showing [text] on a tooltip where the platform has a hovering pointer.
     *
     * Desktop hovers, so it shows the text; a touch screen has no pointer to hover with, so Android
     * draws the content alone and every tooltip text stays a sentence the screen also says in
     * full elsewhere.
     */
    @Composable
    fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit)
}

/**
 * The host the screen is currently drawn in.
 *
 * [OnyxScreen] provides it once, at the top of the window, so a composable deep in a pane reads the
 * same host the screen was given instead of threading it through every signature.
 */
val LocalHostServices = staticCompositionLocalOf<HostServices> {
    error("No HostServices in the composition: draw the screen through OnyxScreen(state, host).")
}

/** The host of the composition this is read in. */
val host: HostServices
    @Composable get() = LocalHostServices.current

/**
 * The label the "show this path in the file manager" action takes in a menu, or `null` when the
 * host draws no such action at all.
 *
 * This is a rule and not a field read: a host that has no file manager — Android's app-private
 * storage is not visible to one — must not be offered a control that would do nothing, so the
 * command that decides whether to draw it lives here and the menus are built from its answer.
 */
fun revealActionLabel(services: HostServices): String? = services.revealMenuLabel
