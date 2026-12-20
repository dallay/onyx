package com.dallay.onyx

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.core.content.FileProvider
import com.dallay.onyx.engine.NativeEngineTransport
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.recents.decodeRecentVaults
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where the Android app keeps its vault and its recent-vaults file.
 *
 * Both live under the app's private storage, which is the one place an Android app may read and
 * write real files without asking: the engine needs a directory path, and the platform's folder
 * picker hands out content URIs instead of paths. The vault is seeded from the APK's assets on the
 * first launch, so the app has something to open before the user has one.
 */
data class AndroidVaultSetup(
    /** The vault the shared screen opens, in app-private storage. */
    val vault: Path,
    /** The properties file the shared recent-vaults store writes. */
    val recentVaults: Path,
)

/** The vault directory under [filesDir], seeded from the APK's `assets/vault` on first run. */
private const val VAULT_DIRECTORY = "vault"

/** The recent-vaults file under [filesDir]; the same format the desktop window writes. */
private const val RECENT_VAULTS_FILE = "recent-vaults.properties"

/**
 * Prepares the app's vault in private storage: `<filesDir>/vault`, filled from the APK's assets the
 * first time and left alone afterwards.
 *
 * Run this off the main thread. Copying three small Markdown files is cheap but it is still disk
 * I/O, and the first launch is exactly when a stalled frame is most visible.
 */
fun prepareAndroidVault(context: Context): AndroidVaultSetup {
    val vault = File(context.filesDir, VAULT_DIRECTORY)
    if (!vault.exists()) {
        vault.mkdirs()
        context.assets.list(VAULT_DIRECTORY).orEmpty().forEach { name ->
            context.assets.open("$VAULT_DIRECTORY/$name").use { input ->
                File(vault, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
    }
    return AndroidVaultSetup(
        vault = vault.toPath(),
        recentVaults = File(context.filesDir, RECENT_VAULTS_FILE).toPath(),
    )
}

/**
 * The engine sessions of an Android vault: the in-process engine the APK ships, over JNI.
 *
 * The transport is the one the probe already proved works — the same `libonyx_cli.so`, the same
 * [OnyxClient] and payload types as the desktop, which is the whole reason the screen can be shared.
 * The workspace is app-private storage. The selected vault may be under `vault/` or
 * `selected-vaults/<name>/`; [open] derives the notes root relative to this workspace.
 */
class AndroidEngineSessions(context: Context) : EngineSessionFactory {
    private val workspace = context.filesDir.toPath().toAbsolutePath().normalize()

    override fun open(vault: Path): OnyxClient {
        val notes = vault.toAbsolutePath().normalize()
        require(notes.startsWith(workspace)) { "The Android vault must be inside app-private storage." }
        val notesRoot = workspace.relativize(notes).toString().replace(File.separatorChar, '/')
        return OnyxClient(NativeEngineTransport(workspace.toString(), notesRoot))
    }
}

/**
 * The Android activity's answer to the host contract.
 *
 * Android's document picker returns a content URI, so [chooseVault] copies that tree into
 * app-private storage before the engine opens it. Onyx leaves the source unchanged. The private
 * copy cannot be revealed by a file manager, so [revealMenuLabel] is `null`; [chrome] carries the
 * status-bar inset, and the engine is loaded from the APK.
 */
class AndroidHostServices(
    private val context: Context,
    private val vault: Path,
    statusBarInset: Dp,
    private val requestAudioPermission: suspend () -> Boolean = { false },
    private val chooseVaultCopy: suspend () -> Path? = { null },
) : HostServices {
    override val chrome = OnyxChrome(
        contentTopInset = statusBarInset,
        sidebarTopInset = statusBarInset,
        isMac = false,
    )

    /** Shortcuts follow the platform's own rule, which on Android means Control, never Command. */
    override val shortcutsUseCommand: Boolean get() = false

    /** The engine arrives inside the APK, so there is no binary to be out of date. */
    override val engineNotice: String? get() = null

    /** App-private storage is not visible to a file manager, so there is nothing to reveal. */
    override val revealMenuLabel: String? get() = null

    override val canChooseFolders: Boolean get() = false

    override val canChooseVaults: Boolean get() = true

    override val folderPickingLimitation: String
        get() = "Android hands the app a content URI instead of a path. Onyx copies the selected vault " +
            "into its private storage and leaves the original unchanged. Changes in Onyx do not sync " +
            "back to the original folder."

    /** Reopens the last private vault copy, or the bundled vault on first launch. */
    override val autoOpenVault: Path?
        get() {
            val workspace = context.filesDir.toPath().toAbsolutePath().normalize()
            val recents = File(context.filesDir, RECENT_VAULTS_FILE)
            val recent = runCatching { decodeRecentVaults(recents.readText()).firstOrNull()?.path }
                .getOrNull()
                ?.let { runCatching { Paths.get(it).toAbsolutePath().normalize() }.getOrNull() }
                ?.takeIf { it.startsWith(workspace) && Files.isDirectory(it) }
            return recent ?: vault
        }

    override val supportsAudioRecording: Boolean get() = true

    override val supportsEmbeddedMediaPlayback: Boolean get() = true

    @Composable
    override fun EmbeddedMediaPlayer(path: Path, mediaClass: EmbedFileClass, modifier: Modifier) {
        AndroidLibVlcPlayer(path, mediaClass, modifier)
    }

    override fun defaultVaultParent(): Path? = null

    override suspend fun chooseFolder(title: String, startIn: Path?): Path? = null

    override suspend fun chooseVault(): Path? = chooseVaultCopy()

    override suspend fun startAudioRecording(destination: Path): AudioCaptureResult {
        if (!requestAudioPermission()) {
            return AudioCaptureResult.Failure("Microphone permission was denied.")
        }
        return withContext(Dispatchers.IO) { startAndroidWavRecording(destination) }
    }

    override fun decodeImage(path: Path, maxWidthPx: Int): ImageBitmap? =
        decodeAndroidImage(maxWidthPx) { options -> BitmapFactory.decodeFile(path.toString(), options) }

    override fun decodeImageBytes(bytes: ByteArray, maxWidthPx: Int): ImageBitmap? =
        decodeAndroidImage(maxWidthPx) { options -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }

    /** Unreachable: the screen draws no reveal control when [revealMenuLabel] is null. */
    override fun revealInFileManager(path: Path) = Unit

    override fun openExternally(path: Path): String? {
        val file = resolveAndroidAttachmentForProvider(path, context.filesDir.toPath())
            ?: return "Only regular files inside Onyx's private vault folders can be opened."

        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.files", file.toFile())
        } catch (_: IllegalArgumentException) {
            return "This file is outside the folders shared with the system viewer."
        }
        val extension = file.fileName.toString().substringAfterLast('.', "")
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension.lowercase(Locale.ROOT))
            ?: "application/octet-stream"
        return try {
            context.startActivity(
                attachmentOpenIntent(attachmentOpenRequest(uri.toString(), mimeType))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            null
        } catch (_: ActivityNotFoundException) {
            "No app on this device can open this file."
        } catch (_: SecurityException) {
            "Android could not grant read access to this file."
        }
    }

    /**
     * Hands the address to the system browser through an intent.
     *
     * `FLAG_ACTIVITY_NEW_TASK` is required because the context is the application's: a link opened
     * from a property must not try to live inside a task that no longer exists.
     */
    override fun openUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            // A device with no browser is a device where a link opens nothing; not worth a banner.
        }
    }

    /** A touch screen has no pointer to hover with, so the content is drawn and nothing else. */
    @Composable
    override fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit) {
        content()
    }
}

private const val ANDROID_RECORDING_SAMPLE_RATE = 44_100

private fun decodeAndroidImage(maxWidthPx: Int, load: (BitmapFactory.Options) -> Bitmap?): ImageBitmap? {
    if (maxWidthPx <= 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    load(bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > maxWidthPx && sampleSize <= Int.MAX_VALUE / 2) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return load(options)?.asImageBitmap()
}

private fun startAndroidWavRecording(destination: Path): AudioCaptureResult {
    val parent = destination.parent
        ?: return AudioCaptureResult.Failure("The audio attachment has no parent directory.")
    var recorder: AudioRecord? = null
    return try {
        if (Files.isSymbolicLink(parent) || (Files.exists(parent) && !Files.isDirectory(parent))) {
            return AudioCaptureResult.Failure("The Audio folder is not a regular directory.")
        }
        Files.createDirectories(parent)
        if (Files.isSymbolicLink(parent) || !Files.isDirectory(parent)) {
            return AudioCaptureResult.Failure("The Audio folder is not a regular directory.")
        }
        if (Files.exists(destination)) {
            return AudioCaptureResult.Failure("The audio attachment already exists: $destination")
        }
        val minimum = AudioRecord.getMinBufferSize(
            ANDROID_RECORDING_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) return AudioCaptureResult.Failure("The microphone does not support PCM recording.")
        val opened = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            ANDROID_RECORDING_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minimum * 2,
        )
        recorder = opened
        if (opened.state != AudioRecord.STATE_INITIALIZED) {
            opened.release()
            return AudioCaptureResult.Failure("The microphone could not initialize audio capture.")
        }
        opened.startRecording()
        val temporary = Files.createTempFile(parent, ".onyx-recording-", ".pcm")
        AudioCaptureResult.Started(AndroidWavRecordingSession(destination, temporary, opened))
    } catch (failure: SecurityException) {
        recorder?.release()
        AudioCaptureResult.Failure("Microphone permission is required to record audio.")
    } catch (failure: Exception) {
        recorder?.release()
        AudioCaptureResult.Failure(failure.message ?: "The microphone could not start recording.")
    }
}

private class AndroidWavRecordingSession(
    override val destination: Path,
    private val temporaryPcm: Path,
    private val recorder: AudioRecord,
) : AudioRecordingSession {
    private val recording = AtomicBoolean(true)
    private val released = AtomicBoolean(false)
    private val failure = AtomicReference<Exception?>(null)
    private val worker = Thread({ copyPcm() }, "onyx-audio-capture").apply {
        isDaemon = true
        start()
    }

    override fun stop(): Path {
        stopCapture()
        worker.join()
        failure.get()?.let { problem ->
            discardTemporaryPcm()
            throw IOException("Audio capture failed: ${problem.message}", problem)
        }
        val bytes = Files.size(temporaryPcm)
        if (bytes == 0L) {
            discardTemporaryPcm()
            throw IOException("No audio data was recorded.")
        }
        if (bytes > Int.MAX_VALUE - 36) {
            discardTemporaryPcm()
            throw IOException("The WAV recording exceeds the supported file size.")
        }
        val stagedWav = Files.createTempFile(destination.parent, ".onyx-audio-", ".wav")
        try {
            Files.newOutputStream(stagedWav).use { output ->
                output.write(pcmWavHeader(bytes.toInt(), sampleRate = ANDROID_RECORDING_SAMPLE_RATE))
                Files.newInputStream(temporaryPcm).use { input -> input.copyTo(output) }
            }
            Files.move(stagedWav, destination)
            return destination
        } finally {
            Files.deleteIfExists(stagedWav)
            discardTemporaryPcm()
        }
    }

    override fun cancel() {
        stopCapture()
        worker.join()
        discardTemporaryPcm()
    }

    private fun copyPcm() {
        try {
            Files.newOutputStream(temporaryPcm).use { output ->
                val buffer = ByteArray(8_192)
                while (recording.get()) {
                    val read = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (read < 0) {
                        if (recording.get()) throw IOException("AudioRecord.read failed: $read")
                        break
                    }
                    if (read > 0) output.write(buffer, 0, read)
                }
            }
        } catch (problem: Exception) {
            if (recording.get()) failure.set(problem)
        }
    }

    private fun stopCapture() {
        if (!recording.getAndSet(false)) return
        runCatching { recorder.stop() }
        if (released.compareAndSet(false, true)) recorder.release()
    }

    private fun discardTemporaryPcm() {
        Files.deleteIfExists(temporaryPcm)
    }
}

private const val SELECTED_VAULTS_DIRECTORY = "selected-vaults"

/** Copies a SAF tree into app-private storage so the engine receives a real filesystem path. */
internal fun copySafVaultToPrivate(context: Context, treeUri: Uri): Path {
    val resolver = context.contentResolver
    val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocumentId)
    val displayName = resolver.query(
        rootUri,
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "Imported vault"
    val base = File(context.filesDir, SELECTED_VAULTS_DIRECTORY).toPath()
    Files.createDirectories(base)
    val safeName = safeVaultDirectoryName(displayName)
    var suffix = 0
    var destination = base.resolve(safeName)
    while (Files.exists(destination) || Files.isSymbolicLink(destination)) {
        suffix += 1
        destination = base.resolve("$safeName-$suffix")
    }
    val staging = Files.createTempDirectory(base, ".vault-copy-")
    try {
        copySafDirectory(context, treeUri, rootDocumentId, staging)
        try {
            Files.move(staging, destination, ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(staging, destination)
        }
        return destination
    } catch (failure: Exception) {
        staging.toFile().deleteRecursively()
        throw failure
    }
}

private fun copySafDirectory(context: Context, treeUri: Uri, documentId: String, destination: Path) {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    val cursor = context.contentResolver.query(children, projection, null, null, null)
        ?: throw IOException("The selected folder could not be read.")
    cursor.use { entries ->
        val idColumn = entries.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameColumn = entries.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeColumn = entries.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (entries.moveToNext()) {
            val childId = entries.getString(idColumn)
            val name = safeVaultDirectoryName(entries.getString(nameColumn))
            val mime = entries.getString(mimeColumn)
            val target = destination.resolve(name)
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                Files.createDirectory(target)
                copySafDirectory(context, treeUri, childId, target)
            } else {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("The selected file could not be read: $name")
                input.use { source ->
                    Files.newOutputStream(target, CREATE_NEW, WRITE).use { output -> source.copyTo(output) }
                }
            }
        }
    }
}

private fun safeVaultDirectoryName(name: String): String {
    if (name.isBlank() || name == "." || name == ".." ||
        name.contains('/') || name.contains('\\') || name.any(Char::isISOControl)
    ) {
        throw IOException("The selected vault contains an unsafe path component.")
    }
    return name
}
