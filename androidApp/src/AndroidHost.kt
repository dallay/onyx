package com.dallay.onyx

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.dallay.onyx.engine.NativeEngineTransport
import com.dallay.onyx.engine.OnyxClient
import java.io.File
import java.nio.file.Path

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
 * The workspace is the vault's parent, so the engine's own bookkeeping stays beside the notes
 * directory rather than inside it.
 */
class AndroidEngineSessions(context: Context) : EngineSessionFactory {
    private val workspace = context.filesDir.absolutePath

    override fun open(vault: Path): OnyxClient {
        val notesRoot = vault.fileName?.toString() ?: VAULT_DIRECTORY
        return OnyxClient(NativeEngineTransport(workspace, notesRoot))
    }
}

/**
 * The Android activity's answer to the host contract.
 *
 * It is deliberately the honest one. Android has no folder chooser that yields a filesystem path,
 * so [canChooseFolders] is false and the launcher says where the vault lives instead of offering a
 * picker; it has no file manager that can show app-private storage, so [revealMenuLabel] is `null`
 * and no reveal control is drawn; it has no title bar the content is drawn under, so [chrome] only
 * carries the status-bar inset; and it loads the engine from the APK, so there is nothing to say
 * about a stale binary.
 */
class AndroidHostServices(
    private val context: Context,
    private val vault: Path,
    statusBarInset: Dp,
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

    override val folderPickingLimitation: String
        get() = "Android hands an app a content URI rather than a folder path, and the engine reads " +
            "real files. Onyx keeps this vault in the app's own storage instead: your notes are " +
            "plain Markdown in `$vault`, readable by Onyx and by a connected `adb`, but not by a " +
            "file manager. Copy them in and out with `adb push` and `adb pull` for now."

    /** The screen opens this vault as it first appears: there is no picker to choose another. */
    override val autoOpenVault: Path? get() = vault

    override fun defaultVaultParent(): Path? = null

    override suspend fun chooseFolder(title: String, startIn: Path?): Path? = null

    /** Unreachable: the screen draws no reveal control when [revealMenuLabel] is null. */
    override fun revealInFileManager(path: Path) = Unit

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
