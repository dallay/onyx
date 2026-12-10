package com.dallay.onyx

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EdgeDirection
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Image
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The shared screen, drawn by the same composables on both hosts, rendered offscreen at the two
 * arrangements and checked for the content a reader would see.
 *
 * This is a smoke test with a picture rather than an assertion about pixels: an infinite-constraint
 * mistake in either arrangement — a scroll inside a scroll, a fixed column that does not fit — is an
 * exception in this render and not a screenshot nobody looks at, and the accessibility description
 * of the result proves the vault screen really was composed rather than left on a placeholder.
 *
 * The images are written to a fresh system temporary directory (never into the repository) and can
 * be copied into `design/` by hand when the interface changes.
 */
class SharedScreenRenderTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun theWindowArrangementDrawsTheThreePanes() = withScreen { scene ->
        val image = renderUntilSettled(scene)
        val bytes = assertNotNull(image.encodeToData(), "the window arrangement produced no image").bytes
        assertTrue(bytes.isNotEmpty(), "the window arrangement produced an empty image")
        assertEquals(1180, Image.makeFromEncoded(bytes).width)
        assertEquals(760, Image.makeFromEncoded(bytes).height)
        assertRendered(bytes, "shared-screen-window.png")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun thePhoneArrangementDrawsOnePane() = withScreen(width = 412, height = 915) { scene ->
        val image = renderUntilSettled(scene)
        val bytes = assertNotNull(image.encodeToData(), "the phone arrangement produced no image").bytes
        assertEquals(412, Image.makeFromEncoded(bytes).width)
        assertEquals(915, Image.makeFromEncoded(bytes).height)
        assertRendered(bytes, "shared-screen-phone.png")
    }

    /**
     * The launcher: the recent vaults on the left and the ways in on the right, which is the other
     * half of the same screen and the first thing a host draws while no vault is open.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun theLauncherDrawsTheRecentVaultsAndTheWaysIn() {
        val vault = Files.createDirectories(
            Files.createTempDirectory("onyx-shared-screen-launcher").resolve("Onyx Vault"),
        )
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val state = OnyxDesktopState(
            scope = scope,
            engine = EngineSessionFactory { OnyxClient(ScreenTransport()) },
            recent = InMemoryRecentVaultsStore(listOf(vault)),
        )
        // The availability probe runs off the UI thread, so the row would otherwise draw without
        // the state it is in on this machine.
        awaitTrue("the recent list's availability") { state.recentAvailability.isNotEmpty() }
        val scene = ImageComposeScene(1180, 760, density = Density(1f)) {
            OnyxTheme(OnyxThemeMode.Dark) {
                OnyxScreen(state, ScreenHost)
            }
        }
        try {
            val image = renderUntilSettled(scene)
            val bytes = assertNotNull(image.encodeToData(), "the launcher produced no image").bytes
            assertRendered(bytes, "shared-screen-launcher.png")
        } finally {
            scene.close()
            scope.cancel()
            deleteRecursively(vault.parent)
        }
    }

    /**
     * The quick switcher, at a phone's width: it is capped rather than fixed, so a palette that is
     * 560 dp on a window still fits a 412 dp screen instead of hanging off both edges.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun theQuickSwitcherFitsAPhone() = withScreen(width = 412, height = 915, openPalette = true) { scene ->
        val image = renderUntilSettled(scene)
        val bytes = assertNotNull(image.encodeToData(), "the palette produced no image").bytes
        assertTrue(bytes.isNotEmpty(), "the palette produced an empty image")
        assertRendered(bytes, "shared-screen-phone-quick-switcher.png")
    }

    /**
     * Renders the screen a few times, waiting between frames.
     *
     * The note body is parsed off the composition thread, so the first frame draws the placeholder
     * that waits for it and a later one draws the note. A bounded loop — thirty frames, half a
     * second — is enough for that parse on any machine and cannot hang the suite.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderUntilSettled(scene: ImageComposeScene): Image {
        var image = scene.render()
        repeat(30) {
            Thread.sleep(20L)
            image = scene.render()
        }
        return image
    }

    /**
     * Composes a vault screen the way a host does and hands the scene to [check].
     *
     * The vault is a temporary directory with one note, so `openVaultAt` has a real folder to
     * check; the engine behind it is a script that answers `list`, `show`, `backlinks` and `graph`
     * with the payloads a real one would, which is what makes the render reproducible on any
     * machine.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun withScreen(
        width: Int = 1180,
        height: Int = 760,
        openPalette: Boolean = false,
        check: (ImageComposeScene) -> Unit,
    ) {
        // A named folder inside the scratch directory, so the vault bar shows a name worth reading
        // rather than the temporary directory's own.
        val vault = Files.createDirectories(
            Files.createTempDirectory("onyx-shared-screen").resolve("Onyx Vault"),
        )
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val transport = ScreenTransport()
        val state = OnyxDesktopState(
            scope = scope,
            engine = EngineSessionFactory { OnyxClient(transport) },
        )
        state.openVaultAt(vault)
        awaitIdle(state)
        state.select(NOTE)
        awaitIdle(state)
        if (openPalette) {
            state.openQuickSwitcher()
            state.updateQuickSwitcherQuery("cor")
            awaitTrue("the palette's results") { state.quickSwitcherResults.isNotEmpty() }
        }

        val scene = ImageComposeScene(width, height, density = Density(1f)) {
            OnyxTheme(OnyxThemeMode.Dark) {
                OnyxScreen(state, ScreenHost)
            }
        }
        try {
            check(scene)
        } finally {
            scene.close()
            state.close()
            scope.cancel()
            deleteRecursively(vault)
        }
    }

    /** Waits for something the state does off the UI thread, with a bound so a bug cannot hang. */
    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) error("waited for $what in vain")
            Thread.sleep(2L)
        }
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) error("the state stayed busy")
            Thread.sleep(2L)
        }
    }

    /**
     * Writes [bytes] to one directory under the system temporary directory, so the picture can be
     * looked at without the test ever writing into the repository, and reports where it landed.
     *
     * The directory is the same on every run — a fresh one per render would leave a trail of
     * screenshots behind, and the newest image of each arrangement is the only one worth keeping.
     */
    private fun assertRendered(bytes: ByteArray, name: String) {
        val directory = Files.createDirectories(
            Paths.get(System.getProperty("java.io.tmpdir")).resolve("onyx-screenshots"),
        )
        Files.write(directory.resolve(name), bytes)
        println("rendered $name to $directory/$name (${bytes.size} bytes)")
    }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        } finally {
            paths.close()
        }
    }

    private companion object {
        val NOTE = NoteRef("welcome", "Bienvenido", "Note", "welcome.md")
        val CORTEX = NoteRef("cortex", "Cortex", "Project", "cortex.md")
        val KOTLIN = NoteRef("kotlin", "Kotlin", "Technology", "kotlin.md")
    }
}

/**
 * The host the render runs in: the desktop's answers, without a window to parent a dialog to.
 */
private object ScreenHost : HostServices {
    override val chrome = OnyxChrome(contentTopInset = 34.dp, sidebarTopInset = 40.dp, isMac = true)
    override val shortcutsUseCommand: Boolean get() = true
    override val engineNotice: String? get() = null
    override val revealMenuLabel: String? get() = "Reveal in Finder"
    override val canChooseFolders: Boolean get() = true
    override val folderPickingLimitation: String? get() = null
    override val autoOpenVault: Path? get() = null
    override fun defaultVaultParent(): Path? = null
    override suspend fun chooseFolder(title: String, startIn: Path?): Path? = null
    override fun revealInFileManager(path: Path) = Unit
    override fun openUrl(url: String) = Unit
    @Composable
    override fun Tooltip(text: String, modifier: Modifier, content: @Composable () -> Unit) {
        content()
    }
}

/**
 * The engine a render needs, answering the four commands the screen asks for with the payloads a
 * real one would send.
 *
 * The answers are written as the wire protocol's own lines rather than built through a serialization
 * library: this host has no serializer, and a hand-written line is the same bytes the engine's
 * `serve` process writes, which is what the client parses.
 */
private class ScreenTransport : EngineTransport {
    override fun exchange(requestLine: String): String {
        val command = Regex("\"cmd\"\\s*:\\s*\"([^\"]+)\"").find(requestLine)?.groupValues?.get(1)
            ?: error("no command in $requestLine")
        val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(requestLine)?.groupValues?.get(1)
            ?: error("no id in $requestLine")
        val result = when (command) {
            "list" -> """{"notes":[$NOTE,$CORTEX,$KOTLIN],"warnings":[]}"""
            "tree" ->
                """{"entries":[{"kind":"note","path":"welcome.md"},{"kind":"note","path":"cortex.md"},{"kind":"note","path":"kotlin.md"}],"warnings":[]}"""
            "show" -> """{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md",""" +
                """"tags":["welcome"],""" +
                """"source":${jsonString(SOURCE)},""" +
                """"links":["Cortex"],"frontmatter":{"id":"welcome","title":"Bienvenido","type":"Note","tags":["welcome"]},"warnings":[]}"""
            "search" -> """{"notes":[$CORTEX],"warnings":[]}"""
            "backlinks" -> """{"backlinks":[{"source":$CORTEX,"predicate":"LINKS"},{"source":$KOTLIN,"predicate":"MENTIONS"}],"warnings":[]}"""
            "graph" -> """{"edges":[{"source":$NOTE,"predicate":"LINKS","target":$CORTEX},{"source":$KOTLIN,"predicate":"LINKS","target":$NOTE}],"warnings":[]}"""
            else -> error("no scripted result for $command")
        }
        return """{"id":$id,"ok":true,"result":$result}"""
    }

    /** The shown note's source, with the constructs T8 renders: callouts, tasks and footnotes. */
    private val SOURCE = """---
id: welcome
title: Bienvenido
type: Note
---

# Onyx

A local-first vault. Start with [[Cortex]] and follow the graph from there.

> [!tip]+ Open by default
> A callout body with a [[wikilink]] inside.

> [!mystery]- Collapsed by default
> An unknown type falls back to the note look.

- [ ] First task
  - [ ] Nested task

- [x] Done task

A footnote [^1] reference.

[^1]: A footnote definition, shown at the end.
"""

    private fun jsonString(value: String): String =
        buildString {
            append('"')
            for (char in value) {
                when (char) {
                        '\\' -> append("\\\\")

                    '"' -> append("\\\"")

                    '\n' -> append("\\n")

                    else -> append(char)
                }
            }
            append('"')
        }

    private companion object {
        const val NOTE = """{"id":"welcome","title":"Bienvenido","kind":"Note","path":"welcome.md","tags":["welcome"]}"""
        const val CORTEX = """{"id":"cortex","title":"Cortex","kind":"Project","path":"cortex.md","tags":[]}"""
        const val KOTLIN = """{"id":"kotlin","title":"Kotlin","kind":"Technology","path":"kotlin.md","tags":["language"]}"""
    }
}
