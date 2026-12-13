package com.dallay.onyx

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The Android app: the host of the shared screen.
 *
 * Nothing here draws the app. It prepares the private vault the engine will serve, builds the parts
 * the shared screen cannot build for itself — an engine session over JNI, a recent-vaults file in
 * app storage, the host services of a phone — and hands them to [OnyxScreen], which is the same
 * screen the desktop window draws.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val context: Context = applicationContext
        setContent {
            var setup by remember { mutableStateOf<AndroidVaultSetup?>(null) }
            // Seeding the vault is disk work, so it happens before the screen exists rather than
            // inside the first frame that would draw it.
            LaunchedEffect(Unit) {
                setup = withContext(Dispatchers.IO) { prepareAndroidVault(context) }
            }
            OnyxTheme(OnyxThemeMode.System) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val ready = setup
                    if (ready == null) Preparing() else VaultApp(context, ready)
                }
            }
        }
    }
}

/** The app while its vault is being prepared: one surface, one sentence, no spinner. */
@Composable
private fun Preparing() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = "Opening the vault…", style = Onyx.type.body, color = Onyx.colors.textSecondary)
    }
}

/**
 * The shared screen, wired to this platform.
 *
 * The state owns the engine session and the recent list, so it is remembered for as long as the
 * activity lives and closed when it does; the host services are rebuilt only when the status-bar
 * inset changes, which is what a rotation or an inset toggle does.
 */
@Composable
private fun VaultApp(context: Context, setup: AndroidVaultSetup) {
    val scope = rememberCoroutineScope()
    val pendingAudioPermission = remember { mutableStateOf<CancellableContinuation<Boolean>?>(null) }
    val pendingVaultPicker = remember { mutableStateOf<CancellableContinuation<Path?>?>(null) }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val continuation = pendingAudioPermission.value
        pendingAudioPermission.value = null
        if (continuation?.isActive == true) continuation.resume(granted)
    }
    val vaultPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val continuation = pendingVaultPicker.value
        pendingVaultPicker.value = null
        if (uri == null) {
            if (continuation?.isActive == true) continuation.resume(null)
        } else {
            scope.launch {
                if (continuation?.isActive != true) return@launch
                try {
                    val copied = withContext(Dispatchers.IO) { copySafVaultToPrivate(context, uri) }
                    if (continuation.isActive) continuation.resume(copied)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        }
    }
    val chooseVaultCopy: suspend () -> Path? = {
        suspendCancellableCoroutine { continuation ->
            pendingVaultPicker.value = continuation
            continuation.invokeOnCancellation {
                if (pendingVaultPicker.value === continuation) pendingVaultPicker.value = null
            }
            vaultPicker.launch(null)
        }
    }
    val requestAudioPermission: suspend () -> Boolean = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            true
        } else {
            suspendCancellableCoroutine { continuation ->
                pendingAudioPermission.value = continuation
                continuation.invokeOnCancellation {
                    if (pendingAudioPermission.value === continuation) pendingAudioPermission.value = null
                }
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    val state = remember {
        OnyxDesktopState(
            scope = scope,
            engine = AndroidEngineSessions(context),
            // The same properties format the desktop window writes, in app storage instead of the
            // user's application-data directory.
            recent = PropertiesRecentVaultsStore(setup.recentVaults),
            initialVaultPath = setup.vault.toString(),
        )
    }
    DisposableEffect(Unit) { onDispose { state.close() } }

    // The status bar is drawn over the content — the app is edge to edge — so its height is the one
    // inset the shared screen has to leave for it.
    val density = LocalDensity.current
    val statusBar = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val host = remember(statusBar) {
        AndroidHostServices(context, setup.vault, statusBar, requestAudioPermission, chooseVaultCopy)
    }
    OnyxScreen(state, host)
    // Back leaves the vault before it leaves the app: the launcher is where the vault came from,
    // and the seeded vault is opened again only on the next launch.
    BackHandler(enabled = state.isOpen) { state.closeVault() }
}
