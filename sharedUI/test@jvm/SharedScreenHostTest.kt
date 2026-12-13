package com.dallay.onyx

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules the shared screen gained when it stopped being a desktop-only screen.
 *
 * Three things are decided by the host instead of by the screen, and all three are checkable without
 * a composition: how much room an arrangement needs, what a host with no folder chooser says, and
 * whether a host that cannot reveal a path is offered the action. The fourth — where the vault field
 * starts — is the state's, because a host that cannot pick a folder has to hand it one.
 */
class SharedScreenHostTest {
    @Test
    fun aPhoneWidthDrawsOnePaneAndAWindowDrawsThree() {
        assertEquals(VaultLayout.Single, vaultLayoutFor(411.dp))
        assertEquals(VaultLayout.Single, vaultLayoutFor(THREE_PANE_MIN_WIDTH - 1.dp))
        assertEquals(VaultLayout.Panes, vaultLayoutFor(THREE_PANE_MIN_WIDTH))
        // The window's own minimum width, which is where the three panes have to fit.
        assertEquals(VaultLayout.Panes, vaultLayoutFor(960.dp))
        assertEquals(VaultLayout.Panes, vaultLayoutFor(1600.dp))
    }

    @Test
    fun aHostWithNoFileManagerOffersNoRevealAction() {
        val desktop = FakeHost(revealMenuLabel = "Reveal in Finder")
        val android = FakeHost(revealMenuLabel = null)

        assertEquals("Reveal in Finder", revealActionLabel(desktop))
        assertNull(revealActionLabel(android))
    }

    @Test
    fun aHostWithNoFolderChooserSaysWhereTheVaultLives() {
        val android = FakeHost(
            canChooseFolders = false,
            limitation = "Onyx keeps this vault in the app's own storage.",
        )

        assertTrue(!android.canChooseFolders)
        assertEquals("Onyx keeps this vault in the app's own storage.", android.folderPickingLimitation)
    }

    @Test
    fun aHostWithoutAnEmbeddedPlayerKeepsMediaOnTheExternalOpenPath() {
        assertFalse(FakeHost().supportsEmbeddedMediaPlayback)
    }

    @Test
    fun theVaultFieldStartsWhereTheHostPutsIt() {
        val state = state(initialVaultPath = "  /tmp/onyx-vault  ")

        assertEquals("/tmp/onyx-vault", state.vaultPath)
        assertTrue(!state.isOpen)
    }

    @Test
    fun aHostThatStartsOnTheLauncherFillsNoVaultField() {
        assertEquals("", state().vaultPath)
    }

    /**
     * The state the host hands its vault path to.
     *
     * Its engine is never reached: these tests read the field the window opens with, and a session
     * is only opened when a vault is actually opened.
     */
    private fun state(initialVaultPath: String = ""): OnyxDesktopState =
        OnyxDesktopState(
            scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
            engine = EngineSessionFactory { throw UnsupportedOperationException("no engine in this test") },
            initialVaultPath = initialVaultPath,
        )
}

/**
 * The smallest host the shared screen can be given: every platform-specific answer spelled out, so
 * a test can flip one and watch the screen's rule follow.
 */
private class FakeHost(
    override val revealMenuLabel: String? = null,
    override val canChooseFolders: Boolean = true,
    private val limitation: String? = null,
) : HostServices {
    override val chrome = OnyxChrome(contentTopInset = 0.dp, sidebarTopInset = 0.dp, isMac = false)
    override val shortcutsUseCommand = false
    override val engineNotice: String? = null
    override val folderPickingLimitation: String? get() = limitation
    override val autoOpenVault: Path? = null
    override fun defaultVaultParent(): Path? = null
    override suspend fun chooseFolder(title: String, startIn: Path?): Path? = null
    override fun revealInFileManager(path: Path) = Unit
    override fun openUrl(url: String) = Unit
    @Composable
    override fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit) {
        content()
    }
}
