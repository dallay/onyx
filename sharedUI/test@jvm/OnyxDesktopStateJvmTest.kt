package com.dallay.onyx

import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.engine.GlobalSearchHit
import com.dallay.onyx.engine.LocalGraphOptions
import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.SearchSnippet
import com.dallay.onyx.graphmodel.WholeVaultFilters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The window's state, driven by a scripted transport instead of an `onyx serve` process.
 *
 * The transport answers by command, so a test can change one answer between two calls — which is
 * what an edit made outside the app looks like to the state holder.
 */
class OnyxDesktopStateJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `opening a vault lists its notes sorted by title and then path`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(
            NoteRef("c", "charlie", "Note", "c.md"),
            NoteRef("a", "Alpine", "Project", "a.md"),
            NoteRef("b", "Alpine", "Note", "b.md"),
        )
        val vault = newVaultDir()
        val state = state(transport, vault)

        state.openVault()
        awaitIdle(state)

        assertEquals(
            listOf("Alpine/a.md", "Alpine/b.md", "charlie/c.md"),
            state.notes.map { "${it.title}/${it.path}" },
        )
        assertTrue(state.isOpen)
        assertEquals(vault, state.openedVault)
        assertNull(state.selected)
        assertNull(state.error)
        assertEquals(listOf("list", "tree"), transport.commands)
    }

    @Test
    fun `selecting a note loads its body and its links`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n", links = listOf("Boreal"))
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)
        assertEquals(ALPINE, state.selected)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertEquals("Body text.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(listOf("Boreal"), state.note?.links)
        assertNull(state.error)
    }

    @Test
    fun `the selected note loads its backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nSee [[Boreal]].\n", links = listOf("Boreal"))
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.backlinksError)
    }

    @Test
    fun `the selected note loads unlinked mentions separately from backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        transport.results["unlinked-mentions"] = unlinkedMentionsPayload(BOREAL to "Alpine")
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals("unlinked-mentions", transport.commands.last())
        assertEquals(listOf("boreal.md"), state.unlinkedMentions.map { it.source.path })
        assertEquals(listOf("Alpine"), state.unlinkedMentions.map { it.term })
        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.unlinkedMentionsError)
        assertFalse(state.unlinkedMentionsBusy)
    }

    @Test
    fun `an unlinked mentions failure does not hide backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        transport.rejected["unlinked-mentions"] = "Scan unavailable"
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.backlinksError)
        assertEquals("The engine rejected unlinked-mentions: Scan unavailable", state.unlinkedMentionsError)
        assertFalse(state.unlinkedMentionsBusy)
    }

    @Test
    fun `a rejected request is a visible message and leaves the other panes intact`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        transport.rejected["show"] = "Note not found: \"Boreal\""
        state.select(BOREAL)
        awaitIdle(state)

        assertEquals("The engine rejected show: Note not found: \"Boreal\"", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertEquals(BOREAL, state.selected)
        assertFalse(state.busy)
        // The session is still usable: the next selection works and clears the banner.
        transport.rejected.clear()
        state.select(ALPINE)
        awaitIdle(state)
        assertNull(state.error)
        assertNotNull(state.note)
    }

    @Test
    fun `a transport failure is a visible message too`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        transport.failures["show"] =
            EngineTransportException("onyx serve closed its output without answering, exit code 1")

        state.select(ALPINE)
        awaitIdle(state)

        assertEquals("onyx serve closed its output without answering, exit code 1", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertFalse(state.busy)
    }

    @Test
    fun `re-selecting the open note re-fetches it so an external edit appears`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nOld body.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)

        // The file changed on disk, so the same query has a different answer.
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nA new body, written outside the app.\n")
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(
            listOf(
                "list", "tree", "show", "backlinks", "unlinked-mentions",
                "show", "backlinks", "unlinked-mentions",
            ),
            transport.commands,
        )
        assertEquals("A new body, written outside the app.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(ALPINE, state.selected)
    }

    @Test
    fun `refresh re-runs list and re-fetches the note with its backlinks`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nOld body.\n")
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nA new body, written outside the app.\n")
        transport.results["backlinks"] = backlinksPayload(BOREAL)
        state.refresh()
        awaitIdle(state)

        assertEquals(
            listOf(
                "list", "tree", "show", "backlinks", "unlinked-mentions",
                "list", "tree", "show", "backlinks", "unlinked-mentions",
            ),
            transport.commands,
        )
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertEquals("A new body, written outside the app.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals(listOf(Backlink(BOREAL, "LINKS")), state.backlinks)
        assertNull(state.error)
    }

    @Test
    fun `refresh without a selection only re-lists`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        state.refresh()
        awaitIdle(state)

        assertEquals(listOf("list", "tree", "list", "tree"), transport.commands)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertNull(state.selected)
    }

    @Test
    fun `entering edit mode seeds the draft without the frontmatter`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()

        assertTrue(state.editing)
        assertEquals("Body text.\n", state.draft)
        assertFalse(state.hasUnsavedDraft)
        assertFalse(state.draft.contains("---"), state.draft)
        assertFalse(state.draft.contains("id: alpine"), state.draft)
        // Seeding is local: no request is sent to open the editor.
        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)
    }

    @Test
    fun `cancelling sends no request and leaves the note unchanged`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Text the user does not want to keep.\n"
        assertTrue(state.hasUnsavedDraft)

        state.cancelEdit()
        awaitIdle(state)

        assertFalse(state.editing)
        assertEquals("", state.draft)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)
        assertNull(state.error)
    }

    @Test
    fun `saving replaces the shown note with the engine's answer`() {
        val transport = editingTransport()
        transport.results["set-body"] = shownPayload(
            source = FRONTMATTER + "\nSaved body.\n",
            links = listOf("Boreal"),
        )
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Saved body.\n"
        state.save()
        awaitIdle(state)

        assertEquals(
            listOf("list", "tree", "show", "backlinks", "unlinked-mentions", "set-body"),
            transport.commands,
        )
        val request = transport.sent.last()
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals("Saved body.\n", request.getValue("body").jsonPrimitive.content)
        // The engine's answer is what the pane shows, not an optimistic guess at the draft.
        assertEquals(FRONTMATTER + "\nSaved body.\n", state.note?.source)
        assertEquals(listOf("Boreal"), state.note?.links)
        assertFalse(state.editing)
        assertEquals("", state.draft)
        assertNull(state.error)
    }

    @Test
    fun `a failed save keeps the draft and reports the engine message`() {
        val transport = editingTransport()
        transport.rejected["set-body"] = "Note not found: \"Alpine\""
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "A draft that must survive the failure.\n"
        state.save()
        awaitIdle(state)

        assertEquals(
            "The engine rejected set-body: Note not found: \"Alpine\"",
            state.error,
        )
        assertTrue(state.editing)
        assertEquals("A draft that must survive the failure.\n", state.draft)
        assertTrue(state.hasUnsavedDraft)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
        assertFalse(state.busy)
    }

    @Test
    fun `selecting another note is refused while editing so the draft survives`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"

        state.select(BOREAL)
        awaitIdle(state)

        assertEquals(ALPINE, state.selected)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        // Nothing was asked of the engine, so the file behind the editor did not move on.
        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)
    }

    @Test
    fun `refreshing while editing keeps the draft`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"

        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nChanged on disk.\n")
        state.refresh()
        awaitIdle(state)

        assertEquals("Changed on disk.\n", noteBody(state.note?.source.orEmpty()))
        assertEquals("Half-written body.\n", state.draft)
        assertTrue(state.editing)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
    }

    @Test
    fun `opening another vault is refused while editing`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"
        val opened = state.openedVault

        state.openVault()
        awaitIdle(state)

        assertEquals(opened, state.openedVault)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertEquals("Save or cancel the body of Alpine before opening another vault.", state.error)
        assertEquals(listOf("list", "tree", "show", "backlinks", "unlinked-mentions"), transport.commands)
    }

    @Test
    fun `opening a vault makes it the most recent entry`() {
        val opened = newVaultDir()
        val other = newVaultDir()
        val store = InMemoryRecentVaultsStore()
        val state = state(freshTransport(), opened, store)

        state.openVault()
        awaitIdle(state)
        state.openVaultAt(other)
        awaitIdle(state)
        awaitRecentsPersisted(state)

        assertEquals(listOf(other, opened), state.recentVaults.map { it.path })
        assertEquals(listOf(other, opened), store.load())
        // The list shows the folder name, which is what the row in bold is.
        assertEquals(other.fileName.toString(), state.recentVaults.first().name)
    }

    @Test
    fun `re-opening a recent vault moves it to the top without duplicating it`() {
        val first = newVaultDir()
        val second = newVaultDir()
        val store = InMemoryRecentVaultsStore()
        val state = state(freshTransport(), first, store)

        state.openVaultAt(first)
        awaitIdle(state)
        state.openVaultAt(second)
        awaitIdle(state)
        state.openVaultAt(first)
        awaitIdle(state)
        // The same directory reached through a path that normalizes to it is the same vault.
        state.openVaultAt(first.resolve("."))
        awaitIdle(state)
        awaitRecentsPersisted(state)

        assertEquals(listOf(first, second), state.recentVaults.map { it.path })
        assertEquals(listOf(first, second), store.load())
    }

    @Test
    fun `the recent list survives a restart`() {
        val storeFile = newRecentFile()
        val first = newVaultDir()
        val second = newVaultDir()
        val before = state(freshTransport(), first, PropertiesRecentVaultsStore(storeFile))

        before.openVault()
        awaitIdle(before)
        before.openVaultAt(second)
        awaitIdle(before)
        awaitRecentsPersisted(before)

        // A second state over the same file is what the next launch does.
        val after = state(freshTransport(), first, PropertiesRecentVaultsStore(storeFile))

        assertEquals(listOf(second, first), after.recentVaults.map { it.path })
        assertTrue(Files.isRegularFile(storeFile))
    }

    @Test
    fun `removing a recent vault drops it from the list and the next launch`() {
        val storeFile = newRecentFile()
        val first = newVaultDir()
        val second = newVaultDir()
        val state = state(freshTransport(), first, PropertiesRecentVaultsStore(storeFile))

        state.openVault()
        awaitIdle(state)
        state.openVaultAt(second)
        awaitIdle(state)

        state.removeRecent(second)

        assertEquals(listOf(first), state.recentVaults.map { it.path })
        awaitRecentsPersisted(state)
        assertEquals(listOf(first), PropertiesRecentVaultsStore(storeFile).load())
        val relaunched = state(freshTransport(), first, PropertiesRecentVaultsStore(storeFile))
        assertEquals(listOf(first), relaunched.recentVaults.map { it.path })
    }

    @Test
    fun `awaiting the recents write holds until the list has reached its store`() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = GatedRecentVaultsStore(writing, release)
        val vault = newVaultDir()
        val state = state(freshTransport(), vault, store)

        state.openVaultAt(vault)
        awaitIdle(state)
        assertTrue(writing.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS), "the write began")

        val awaited = CountDownLatch(1)
        Thread {
            runBlocking { state.awaitRecentVaultsPersisted() }
            awaited.countDown()
        }.start()

        // The write is held open, so an await that answered early would show up right here: the
        // store cannot hold the list until the test lets the write finish.
        assertFalse(
            awaited.await(200L, TimeUnit.MILLISECONDS),
            "the await answered before the write landed",
        )
        assertEquals(emptyList(), store.loadEntries())

        release.countDown()
        assertTrue(
            awaited.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
            "the await answered once the write landed",
        )
        assertEquals(listOf(vault), store.load())
    }

    @Test
    fun `closing the window waits for the recents write still in flight`() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = GatedRecentVaultsStore(writing, release)
        val vault = newVaultDir()
        val state = state(freshTransport(), vault, store)

        state.openVaultAt(vault)
        awaitIdle(state)
        assertTrue(writing.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS), "the write began")

        // The last change to the list is still on its way out. A close that returned without
        // waiting would leave the store empty, which is exactly the change the user lost before.
        Thread {
            Thread.sleep(150L)
            release.countDown()
        }.start()
        state.close()

        assertEquals(listOf(vault), store.load())
    }

    @Test
    fun `closing the window is not held up by a recents file that cannot be written`() {
        val vault = newVaultDir()
        val state = state(freshTransport(), vault, UnwritableRecentVaultsStore())

        state.openVaultAt(vault)
        awaitIdle(state)

        // A read-only application-data directory must not stop the user from quitting, exactly as
        // it does not stop a vault from opening.
        state.close()
        assertNull(state.error)
    }

    @Test
    fun `opening a recent vault that no longer exists reports the error and keeps the entry`() {
        val gone = newVaultDir()
        val transport = freshTransport()
        val state = state(transport, newVaultDir(), InMemoryRecentVaultsStore(listOf(gone)))
        deleteRecursively(gone)

        state.openVaultAt(gone)
        awaitIdle(state)

        assertEquals("There is no vault directory at $gone.", state.error)
        assertFalse(state.isOpen)
        // The entry stays so the user can retry or remove it; nothing crashed and no engine ran.
        assertEquals(listOf(gone), state.recentVaults.map { it.path })
        assertEquals(emptyList(), transport.commands)
    }

    @Test
    fun `creating a vault makes the folder and opens it even when it has no notes`() {
        val parent = newVaultDir()
        val state = state(freshTransport(), parent, InMemoryRecentVaultsStore())

        state.createVault(parent, "Fresh vault")
        awaitIdle(state)

        val created = parent.resolve("Fresh vault")
        assertTrue(Files.isDirectory(created))
        assertTrue(state.isOpen)
        assertEquals(created, state.openedVault)
        assertEquals(emptyList(), state.notes)
        // An empty vault is a valid vault, not a failure.
        assertNull(state.error)
        assertFalse(state.busy)
        assertEquals(listOf(created), state.recentVaults.map { it.path })
    }

    @Test
    fun `creating a vault refuses a name that is not a folder name`() {
        val parent = newVaultDir()
        val transport = freshTransport()
        val state = state(transport, parent, InMemoryRecentVaultsStore())

        state.createVault(parent, "   ")
        awaitIdle(state)
        assertEquals("Enter a name for the new vault.", state.error)

        state.createVault(parent, "a/b")
        awaitIdle(state)
        assertEquals("\"a/b\" is not a usable vault name.", state.error)

        assertFalse(state.isOpen)
        assertEquals(emptyList(), state.recentVaults)
        assertEquals(emptyList(), transport.commands)
    }

    @Test
    fun `leaving the vault returns to the start screen and closes the session`() {
        val transport = editingTransport()
        val vault = newVaultDir()
        val state = state(transport, vault, InMemoryRecentVaultsStore())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        state.closeVault()

        assertFalse(state.isOpen)
        assertNull(state.openedVault)
        assertEquals(emptyList(), state.notes)
        assertNull(state.selected)
        assertNull(state.note)
        assertNull(state.error)
        assertFalse(state.busy)
        // The vault is still on the start screen's list, and the engine process was let go.
        assertEquals(listOf(vault), state.recentVaults.map { it.path })
        awaitTrue("the engine session was closed") { transport.closeCount == 1 }
    }

    @Test
    fun `leaving the vault is refused while a draft is unsaved`() {
        val transport = editingTransport()
        val vault = newVaultDir()
        val state = state(transport, vault, InMemoryRecentVaultsStore())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"

        state.closeVault()

        assertTrue(state.isOpen)
        assertEquals("Save or cancel the body of Alpine before leaving this vault.", state.error)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertEquals(0, transport.closeCount)
    }

    @Test
    fun `the recent list keeps the newest entries only`() {
        val store = InMemoryRecentVaultsStore()
        val vaults = (1..10).map { newVaultDir() }
        val state = state(freshTransport(), vaults.first(), store)

        vaults.forEach { vault ->
            state.openVaultAt(vault)
            awaitIdle(state)
        }

        val kept = vaults.takeLast(8).reversed()
        assertEquals(kept, state.recentVaults.map { it.path })
        awaitRecentsPersisted(state)
        assertEquals(kept, store.load())
    }

    @Test
    fun `a vault the engine rejects leaves the start screen with the engine text`() {
        val transport = freshTransport()
        transport.rejected["list"] = "no notes root at that path"
        val vault = newVaultDir()
        val state = state(transport, vault, InMemoryRecentVaultsStore())

        state.openVaultAt(vault)
        awaitIdle(state)

        assertEquals("The engine rejected list: no notes root at that path", state.error)
        // Nothing opened, so the picker stays on screen and only a session that lived is recorded.
        assertFalse(state.isOpen)
        assertNull(state.openedVault)
        assertEquals(emptyList(), state.notes)
        assertEquals(emptyList(), state.recentVaults)
        awaitTrue("the failed session was closed") { transport.closeCount == 1 }
    }

    @Test
    fun `renaming a recent vault changes its label only and survives the next launch`() {
        val storeFile = newRecentFile()
        val vault = newVaultDir()
        val marker = Files.createFile(vault.resolve("note.md"))
        val state = state(freshTransport(), vault, PropertiesRecentVaultsStore(storeFile))

        state.openVault()
        awaitIdle(state)
        state.renameRecent(vault, "  Deep Work  ")
        awaitIdle(state)

        val entry = state.recentVaults.single()
        assertEquals("Deep Work", entry.name)
        assertEquals(vault, entry.path)
        assertTrue(entry.hasCustomName)
        // The folder is untouched: only the label the sidebar shows changed.
        assertTrue(Files.exists(marker))
        assertEquals("note.md", marker.fileName.toString())

        // The write is off the UI thread, so the next launch is read once it has landed.
        awaitRecentsPersisted(state)
        assertEquals("Deep Work", PropertiesRecentVaultsStore(storeFile).loadEntries().singleOrNull()?.displayName)
        val relaunched = state(freshTransport(), vault, PropertiesRecentVaultsStore(storeFile))
        assertEquals("Deep Work", relaunched.recentVaults.single().name)
        assertEquals(vault, relaunched.recentVaults.single().path)
    }

    @Test
    fun `a blank display name falls back to the folder name and drops the override`() {
        val store = InMemoryRecentVaultsStore()
        val vault = newVaultDir()
        val state = state(freshTransport(), vault, store)

        state.openVault()
        awaitIdle(state)
        state.renameRecent(vault, "Renamed")
        assertEquals("Renamed", state.recentVaults.single().name)

        state.renameRecent(vault, "   ")
        awaitRecentsPersisted(state)
        assertNull(store.loadEntries().singleOrNull()?.displayName)
        assertEquals(vault.fileName.toString(), state.recentVaults.single().name)
        assertFalse(state.recentVaults.single().hasCustomName)
        assertNull(store.loadEntries().single().displayName)
    }

    @Test
    fun `a renamed vault keeps its label when it is opened again`() {
        val store = InMemoryRecentVaultsStore()
        val first = newVaultDir()
        val second = newVaultDir()
        val state = state(freshTransport(), first, store)

        state.openVaultAt(first)
        awaitIdle(state)
        state.renameRecent(first, "Client Archive")
        state.openVaultAt(second)
        awaitIdle(state)
        state.openVaultAt(first)
        awaitIdle(state)

        assertEquals(listOf("Client Archive", second.fileName.toString()), state.recentVaults.map { it.name })
        assertEquals(first, state.recentVaults.first().path)
    }

    @Test
    fun `a recent vault whose folder is gone is marked unavailable`() {
        val gone = newVaultDir()
        val kept = newVaultDir()
        val state = state(
            freshTransport(),
            kept,
            InMemoryRecentVaultsStore(listOf(gone, kept)),
        )
        deleteRecursively(gone)

        state.refreshRecentAvailability()
        awaitTrue("the availability of every recent vault was reported") {
            state.recentAvailability[gone] == RecentVaultAvailability.Missing &&
                state.recentAvailability[kept] == RecentVaultAvailability.Available
        }
        assertEquals(RecentVaultAvailability.Missing, state.recentAvailability[gone])
        assertEquals(RecentVaultAvailability.Available, state.recentAvailability[kept])
    }

    @Test
    fun `a recent vault this user cannot read is marked unavailable`() {
        val locked = newVaultDir()
        val state = state(freshTransport(), locked, InMemoryRecentVaultsStore(listOf(locked)))
        try {
            denyReading(locked)
            state.refreshRecentAvailability()
            awaitTrue("the unreadable vault was reported") {
                state.recentAvailability[locked] == RecentVaultAvailability.Unreadable
            }
        } finally {
            allowReading(locked)
        }
    }

    @Test
    fun `opening a folder without read permission says so and starts no engine`() {
        val locked = newVaultDir()
        val transport = freshTransport()
        val state = state(transport, locked, InMemoryRecentVaultsStore(listOf(locked)))
        try {
            denyReading(locked)
            state.openVaultAt(locked)
            awaitIdle(state)

            assertEquals(
                "Onyx cannot read $locked. Check the folder's permissions and try again.",
                state.error,
            )
            assertFalse(state.isOpen)
            assertEquals(emptyList(), transport.commands)
        } finally {
            allowReading(locked)
        }
    }

    @Test
    fun `opening a path that is a file says so instead of calling it missing`() {
        val vault = newVaultDir()
        val file = Files.createFile(vault.resolve("notes.md"))
        val transport = freshTransport()
        val state = state(transport, vault, InMemoryRecentVaultsStore())

        state.openVaultAt(file)
        awaitIdle(state)

        assertEquals(
            "$file is a file, not a folder. Choose a folder that holds Markdown notes.",
            state.error,
        )
        assertFalse(state.isOpen)
        assertEquals(emptyList(), transport.commands)
    }

    @Test
    fun `revealing a vault that is gone targets its nearest existing folder`() {
        val vault = newVaultDir()
        val nested = vault.resolve("a/b")
        Files.createDirectories(nested)
        val state = state(freshTransport(), vault, InMemoryRecentVaultsStore())

        assertEquals(nested, state.revealTarget(nested))

        deleteRecursively(vault.resolve("a"))
        val revealed = state.revealTarget(nested)

        assertEquals(vault, revealed)
        assertTrue(Files.isDirectory(revealed))
    }

    @Test
    fun `opening a note already open focuses its tab instead of adding a second one`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.select(ALPINE)
        awaitIdle(state)
        state.select(BOREAL)
        awaitIdle(state)
        assertEquals(listOf(ALPINE, BOREAL), state.tabs)
        assertEquals(1, state.activeTabIndex)

        // The note is already open, so the click focuses its tab and asks the engine again for the
        // current file, exactly as re-selecting the note did before there were tabs.
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(listOf(ALPINE, BOREAL), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertEquals(0, state.activeTabIndex)
        assertEquals(
            listOf(
                "list", "tree", "show", "backlinks", "unlinked-mentions",
                "show", "backlinks", "unlinked-mentions",
                "show", "backlinks", "unlinked-mentions",
            ),
            transport.commands,
        )
    }

    @Test
    fun `closing the active tab activates its right neighbour then its left one`() {
        val transport = editingTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL, CYAN)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        listOf(ALPINE, BOREAL, CYAN).forEach { note ->
            state.select(note)
            awaitIdle(state)
        }
        assertEquals(listOf(ALPINE, BOREAL, CYAN), state.tabs)

        // The middle tab is active, so the one on its right takes over.
        state.select(BOREAL)
        awaitIdle(state)
        transport.results["show"] = shownPayload(note = CYAN, source = FRONTMATTER + "\nCyan body.\n")
        state.closeTab(BOREAL)
        awaitIdle(state)

        assertEquals(listOf(ALPINE, CYAN), state.tabs)
        assertEquals(CYAN, state.selected)
        assertEquals(1, state.activeTabIndex)
        assertEquals("Cyan", state.note?.title)

        // With no tab to the right, the one on the left takes over.
        transport.results["show"] = shownPayload(note = ALPINE, source = FRONTMATTER + "\nAlpine body.\n")
        state.closeTab(CYAN)
        awaitIdle(state)

        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertEquals(0, state.activeTabIndex)
        assertEquals("Alpine", state.note?.title)
        assertNull(state.error)
    }

    @Test
    fun `closing the last tab returns the pane to its empty state`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(1, transport.commands.count { it == "show" })

        state.closeTab(ALPINE)
        awaitIdle(state)

        assertEquals(emptyList(), state.tabs)
        assertNull(state.selected)
        assertNull(state.note)
        assertEquals(emptyList(), state.backlinks)
        assertNull(state.backlinksError)
        assertEquals(-1, state.activeTabIndex)
        assertFalse(state.busy)
        // Closing a tab is not a query: nothing new was asked of the engine.
        assertEquals(1, transport.commands.count { it == "show" })
    }

    @Test
    fun `closing a tab blocked by an unsaved draft changes nothing`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.select(BOREAL)
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"
        val asked = transport.commands.toList()

        state.closeTab(ALPINE)
        awaitIdle(state)

        assertEquals("Save or cancel the body of Alpine before closing its tab.", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertTrue(state.hasUnsavedDraft)
        assertEquals(asked, transport.commands)

        // The same rule blocks the keyboard shortcut, which goes through the active tab.
        state.closeActiveTab()
        awaitIdle(state)
        assertEquals("Save or cancel the body of Alpine before closing its tab.", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.tabs)
        assertEquals("Half-written body.\n", state.draft)
    }

    @Test
    fun `closing another tab while a draft is open leaves the editor untouched`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.select(BOREAL)
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"
        val asked = transport.commands.toList()

        state.closeTab(BOREAL)
        awaitIdle(state)

        // A tab that is not the edited note carries no draft, so closing it takes nothing away.
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertNull(state.error)
        assertEquals(asked, transport.commands)
    }

    @Test
    fun `cycling tabs moves to the next and the previous one and wraps around`() {
        val transport = editingTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL, CYAN)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        listOf(ALPINE, BOREAL, CYAN).forEach { note ->
            state.select(note)
            awaitIdle(state)
        }
        state.select(ALPINE)
        awaitIdle(state)

        state.nextTab()
        awaitIdle(state)
        assertEquals(BOREAL, state.selected)

        state.nextTab()
        awaitIdle(state)
        assertEquals(CYAN, state.selected)

        // The last tab cycles to the first, so one shortcut reaches every tab.
        state.nextTab()
        awaitIdle(state)
        assertEquals(ALPINE, state.selected)

        state.previousTab()
        awaitIdle(state)
        assertEquals(CYAN, state.selected)
    }

    @Test
    fun `a note retitled on disk renames its tab`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        val retitled = ALPINE.copy(title = "Alpine ridge")
        transport.results["list"] = notesPayload(retitled)
        state.refresh()
        awaitIdle(state)

        assertEquals(listOf("Alpine ridge"), state.tabs.map { it.title })
        assertEquals("Alpine ridge", state.selected?.title)
    }

    @Test
    fun `the shown note carries its frontmatter properties`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("author", "Alguien")
                put("draft", true)
                put("weight", 7)
                putJsonArray("tags") { add("saas"); add("tool") }
                putJsonObject("meta") { put("region", "eu") }
            },
        )
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        // The rows keep the order the engine published, so the panel is stable for the same file.
        assertEquals(
            listOf("author", "draft", "weight", "tags", "meta"),
            state.note?.properties?.map { it.key },
        )
        assertEquals(
            NotePropertyValue.Bool(true),
            state.note?.properties?.first { it.key == "draft" }?.value,
        )
        assertEquals(
            NotePropertyValue.Number("7"),
            state.note?.properties?.first { it.key == "weight" }?.value,
        )
    }

    @Test
    fun `few properties open expanded and a long block opens collapsed`() {
        val state = state(freshTransport(), newVaultDir())

        // A note with a handful of keys shows its data; a long block starts closed so the pane is
        // not pushed down by a wall of metadata.
        assertTrue(state.propertiesExpanded("alpine.md", 0))
        assertTrue(state.propertiesExpanded("alpine.md", PROPERTIES_EXPANDED_MAX_KEYS))
        assertFalse(state.propertiesExpanded("long.md", PROPERTIES_EXPANDED_MAX_KEYS + 1))
    }

    @Test
    fun `the properties section stays as the user left it for the session`() {
        val vault = newVaultDir()
        val state = state(freshTransport(), vault)

        // A short note is overridden closed and stays closed across the other panes being used.
        state.toggleProperties("alpine.md", 2)
        assertFalse(state.propertiesExpanded("alpine.md", 2))
        state.openVault()
        awaitIdle(state)
        assertFalse(state.propertiesExpanded("alpine.md", 2))

        // A long note is overridden open, and the choice outlives leaving and reopening the vault.
        state.toggleProperties("long.md", PROPERTIES_EXPANDED_MAX_KEYS + 1)
        assertTrue(state.propertiesExpanded("long.md", PROPERTIES_EXPANDED_MAX_KEYS + 1))
        state.closeVault()
        awaitIdle(state)
        state.openVault()
        awaitIdle(state)
        assertTrue(state.propertiesExpanded("long.md", PROPERTIES_EXPANDED_MAX_KEYS + 1))
        // Another note is unaffected: the choice is per note, not one switch for the pane.
        assertTrue(state.propertiesExpanded("elsewhere.md", 1))
    }

    @Test
    fun `editing a property stages the draft and sends nothing`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "status"))
        assertEquals("active", state.propertyEditor?.draft)
        state.updatePropertyDraft("done")

        state.stageProperty()

        // The edit is a local draft: nothing reaches the engine until Apply says so.
        assertNull(state.propertyEditor)
        assertNull(state.propertyError)
        assertEquals(1, state.propertyDrafts.size)
        assertTrue("set-property" !in transport.commands)
        assertTrue("set-properties" !in transport.commands)
        // The file's own row is untouched; the preview shows the draft.
        assertEquals(NotePropertyValue.Text("active"), propertyRow(state, "status").value)
        assertEquals(NotePropertyValue.Text("done"), displayedRow(state, "status").value)
    }

    @Test
    fun `applying the staged rows sends one set-properties call`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        state.beginPropertyEdit(propertyRow(state, "status"))
        state.updatePropertyDraft("done")
        state.stageProperty()
        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("status", "done")
                put("title", "Alpine")
            },
        )

        state.applyProperties()
        awaitIdle(state)

        // The row shows what the engine wrote, not what was staged.
        assertEquals(NotePropertyValue.Text("done"), propertyRow(state, "status").value)
        assertTrue(state.propertyDrafts.isEmpty(), "a landed batch leaves no staged rows")
        assertNull(state.propertyError)
        val sent = lastRequest(transport, "set-properties")
        assertEquals("Alpine", sent.getValue("note").jsonPrimitive.content)
        val ops = sent.getValue("ops").jsonArray
        assertEquals(1, ops.size)
        assertEquals("status", ops[0].jsonObject.getValue("set").jsonPrimitive.content)
        assertEquals("done", ops[0].jsonObject.getValue("value").jsonPrimitive.content)
        assertTrue("set-property" !in transport.commands, "an apply is one call, not one per row")
    }

    @Test
    fun `applying with nothing staged sends nothing`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.applyProperties()
        awaitIdle(state)

        assertTrue("set-properties" !in transport.commands)
        assertNull(state.propertyError)
    }

    @Test
    fun `staging a second edit of a row replaces the first`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "status"))
        state.updatePropertyDraft("done")
        state.stageProperty()
        // The editor reopens on the staged value, not the file's.
        state.beginPropertyEdit(displayedRow(state, "status"))
        assertEquals("done", state.propertyEditor?.draft)
        state.updatePropertyDraft("shipped")
        state.stageProperty()

        assertEquals(1, state.propertyDrafts.size, "one row, one draft")
        assertEquals(NotePropertyValue.Text("shipped"), displayedRow(state, "status").value)
    }

    @Test
    fun `an applied batch the engine refuses shows its message verbatim`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        state.beginPropertyRename("status")
        state.updatePropertyKeyDraft("title")
        state.stagePropertyRename()
        transport.rejected["set-properties"] =
            "Cannot rename \"status\" to \"title\": the note already has a \"title\" key"

        state.applyProperties()
        awaitIdle(state)

        assertEquals(
            "Cannot rename \"status\" to \"title\": the note already has a \"title\" key",
            state.propertyError,
            "the engine's refusal is the panel's words, not a paraphrase",
        )
        // The draft stays so the user can fix it, and the file's own rows still read as they were.
        assertTrue(state.propertyDrafts.isNotEmpty())
        assertEquals(NotePropertyValue.Text("active"), propertyRow(state, "status").value)
    }

    @Test
    fun `a cancelled property edit sends nothing`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "status"))
        state.updatePropertyDraft("done")
        state.cancelPropertyEdit()

        assertNull(state.propertyEditor)
        assertNull(state.propertyError)
        assertTrue("set-property" !in transport.commands, "a cancel must not reach the engine")
        assertTrue(state.propertyDrafts.isEmpty())
        assertEquals(NotePropertyValue.Text("active"), propertyRow(state, "status").value)
    }

    @Test
    fun `removing a property sends the remove flag and drops the row`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        transport.results["set-property"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("title", "Alpine")
            },
        )

        state.removeProperty("status")
        awaitIdle(state)

        assertTrue(state.note?.properties.orEmpty().none { it.key == "status" })
        val sent = lastPropertyRequest(transport)
        assertEquals("status", sent.getValue("key").jsonPrimitive.content)
        assertEquals(true, sent.getValue("remove").jsonPrimitive.booleanOrNull)
        assertFalse(sent.containsKey("value"))
    }

    @Test
    fun `removing a property discards its staged edits`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        state.beginPropertyEdit(propertyRow(state, "status"))
        state.updatePropertyDraft("done")
        state.stageProperty()
        transport.results["set-property"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("title", "Alpine")
            },
        )

        state.removeProperty("status")
        awaitIdle(state)

        assertTrue(state.propertyDrafts.isEmpty(), "the staged edit goes with the row")
        assertTrue(state.note?.properties.orEmpty().none { it.key == "status" })
    }

    @Test
    fun `adding a property needs a key name before anything is staged`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("   ")
        state.stageProperty()

        assertEquals("A property needs a key.", state.propertyError)
        assertTrue("set-property" !in transport.commands, "a blank key must not reach the engine")
        assertTrue("set-properties" !in transport.commands)
        assertTrue(state.propertyDrafts.isEmpty())
    }

    @Test
    fun `adding a property stages its key and type and apply sends one set`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("author", "")
                put("id", "alpine")
                put("title", "Alpine")
            },
        )

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft(" author ")
        state.stageProperty()
        state.applyProperties()
        awaitIdle(state)

        assertNull(state.propertyEditor)
        assertEquals(NotePropertyValue.Text(""), propertyRow(state, "author").value)
        val sent = lastRequest(transport, "set-properties")
        val ops = sent.getValue("ops").jsonArray
        assertEquals(1, ops.size)
        assertEquals("author", ops[0].jsonObject.getValue("set").jsonPrimitive.content)
        assertEquals("", ops[0].jsonObject.getValue("value").jsonPrimitive.content)
        assertTrue(ops[0].jsonObject.getValue("value").jsonPrimitive.isString, "a new text property is written as text")
    }

    @Test
    fun `adding a property of another type stages its own default`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("views")
        state.updatePropertyAddType(PropertyType.Number)
        state.stageProperty()
        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("draft")
        state.updatePropertyAddType(PropertyType.Checkbox)
        state.stageProperty()
        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("areas")
        state.updatePropertyAddType(PropertyType.List)
        state.stageProperty()

        assertEquals(
            listOf("views" to "0", "draft" to "false", "areas" to "[]"),
            state.displayedProperties.takeLast(3).map { it.key to it.value.compact },
        )
    }

    @Test
    fun `adding a Date property requires a valid date and stages it as text`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("published")
        state.updatePropertyAddType(PropertyType.Date)
        state.stageProperty()

        assertEquals("A date property needs a valid date in YYYY-MM-DD format", state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty())
        assertTrue("set-properties" !in transport.commands)

        state.updatePropertyDraft("2024-02-30")
        state.stageProperty()
        assertEquals("A date property needs a valid date in YYYY-MM-DD format", state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty())

        state.updatePropertyDraft("2024-02-29")
        state.stageProperty()

        assertNull(state.propertyError)
        assertEquals(PropertyType.Date, propertyTypeOf(displayedRow(state, "published").value))
        assertEquals(NotePropertyValue.Text("2024-02-29"), displayedRow(state, "published").value)
        assertTrue("set-properties" !in transport.commands, "a staged date is sent only by Apply")

        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("published", "2024-02-29")
                put("title", "Alpine")
            },
        )
        state.applyProperties()
        awaitIdle(state)

        val value = lastRequest(transport, "set-properties")
            .getValue("ops").jsonArray.single().jsonObject.getValue("value").jsonPrimitive
        assertEquals("2024-02-29", value.content)
        assertTrue(value.isString, "a Date is stored as the ISO text understood by the engine")
        assertEquals(NotePropertyValue.Text("2024-02-29"), propertyRow(state, "published").value)
    }

    @Test
    fun `removing a row that was only added drops it without sending anything`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("author")
        state.stageProperty()

        state.removeProperty("author")

        assertTrue(state.propertyDrafts.isEmpty())
        assertTrue("set-property" !in transport.commands, "a row the file does not have needs no remove")
        assertTrue("set-properties" !in transport.commands)
    }

    @Test
    fun `adding a property under a name the note already has is refused`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("status")
        state.stageProperty()

        assertEquals("A property named status is already on this note.", state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty())
    }

    @Test
    fun `a number property is applied as a number`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "weight"))
        assertEquals("7", state.propertyEditor?.draft)
        state.updatePropertyDraft("8")
        state.stageProperty()
        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("weight", 8)
            },
        )
        state.applyProperties()
        awaitIdle(state)

        val ops = lastRequest(transport, "set-properties").getValue("ops").jsonArray
        val value = ops.single().jsonObject.getValue("value").jsonPrimitive
        assertEquals("8", value.content)
        assertFalse(value.isString, "a number stays a number: $ops")
        assertEquals(NotePropertyValue.Number("8"), propertyRow(state, "weight").value)
    }

    @Test
    fun `a value the panel cannot carry faithfully offers no editor`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "meta"))

        assertNull(state.propertyEditor, "a nested mapping must not open an editor")
        assertNotNull(state.propertyError)
        assertTrue("set-property" !in transport.commands)
    }

    @Test
    fun `a draft that does not fit its row is refused before anything is staged`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyEdit(propertyRow(state, "weight"))
        state.updatePropertyDraft("seven")
        state.stageProperty()

        assertEquals("A number property needs a number, like 7 or 1.5", state.propertyError)
        assertTrue("set-property" !in transport.commands)
        assertTrue("set-properties" !in transport.commands)
        assertTrue(state.propertyDrafts.isEmpty())
        assertEquals(NotePropertyValue.Number("7"), propertyRow(state, "weight").value)
    }

    @Test
    fun `toggling a checkbox stages the flipped bool and apply sends a boolean`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("status", "active")
                put("draft", true)
            },
        )

        state.togglePropertyCheckbox("draft")

        assertEquals(NotePropertyValue.Bool(true), displayedRow(state, "draft").value)
        assertTrue("set-properties" !in transport.commands, "a toggle is staged, not sent")

        state.applyProperties()
        awaitIdle(state)

        val ops = lastRequest(transport, "set-properties").getValue("ops").jsonArray
        assertEquals("draft", ops.single().jsonObject.getValue("set").jsonPrimitive.content)
        assertEquals(true, ops.single().jsonObject.getValue("value").jsonPrimitive.booleanOrNull)
        assertEquals(NotePropertyValue.Bool(true), propertyRow(state, "draft").value)
    }

    @Test
    fun `toggling a checkbox on a row that is not one is refused`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.togglePropertyCheckbox("status")

        assertNotNull(state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty())
    }

    @Test
    fun `changing a row's type stages the sensible conversion`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.changePropertyType("draft", PropertyType.Text)
        state.changePropertyType("weight", PropertyType.Text)

        assertEquals(NotePropertyValue.Text("false"), displayedRow(state, "draft").value)
        assertEquals(NotePropertyValue.Text("7"), displayedRow(state, "weight").value)
        assertEquals(2, state.propertyDrafts.size)
    }

    @Test
    fun `changing a row's type refuses a value that cannot convert`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.changePropertyType("status", PropertyType.Number)

        assertEquals("A number property needs a number, like 7 or 1.5", state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty(), "a refused conversion stages nothing")
        assertEquals(NotePropertyValue.Text("active"), displayedRow(state, "status").value)
    }

    @Test
    fun `renaming a property stages the rename and apply sends it`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("state", "active")
            },
        )

        state.beginPropertyRename("status")
        assertEquals("status", state.propertyEditor?.keyDraft)
        state.updatePropertyKeyDraft("state")
        state.stagePropertyRename()

        assertEquals(NotePropertyValue.Text("active"), displayedRow(state, "state").value)

        state.applyProperties()
        awaitIdle(state)

        val ops = lastRequest(transport, "set-properties").getValue("ops").jsonArray
        assertEquals(1, ops.size)
        assertEquals("status", ops[0].jsonObject.getValue("rename").jsonPrimitive.content)
        assertEquals("state", ops[0].jsonObject.getValue("to").jsonPrimitive.content)
    }

    @Test
    fun `renaming a property to an empty name is refused`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyRename("status")
        state.updatePropertyKeyDraft("   ")
        state.stagePropertyRename()

        assertEquals("A property needs a key.", state.propertyError)
        assertTrue(state.propertyDrafts.isEmpty())
    }

    @Test
    fun `renaming a row that was added collapses into one set`() {
        val transport = propertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)

        state.beginPropertyAdd()
        state.updatePropertyKeyDraft("author")
        state.stageProperty()
        state.beginPropertyRename("author")
        state.updatePropertyKeyDraft("writer")
        state.stagePropertyRename()

        assertEquals(1, state.propertyDrafts.size)

        transport.results["set-properties"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("writer", "")
            },
        )
        state.applyProperties()
        awaitIdle(state)

        val ops = lastRequest(transport, "set-properties").getValue("ops").jsonArray
        assertEquals(1, ops.size, "a set staged on a new key and then renamed collapses")
        assertEquals("writer", ops[0].jsonObject.getValue("set").jsonPrimitive.content)
        assertTrue(!ops[0].jsonObject.containsKey("rename"))
    }

    @Test
    fun `the panel refuses while a body draft is open`() {
        val transport = mixedPropertiesTransport()
        val state = state(transport, newVaultDir())
        openAlpine(state)
        state.startEdit()
        assertTrue(state.editing)

        state.beginPropertyEdit(propertyRow(state, "status"))
        assertEquals(
            "Save or cancel the body of Alpine before editing its properties.",
            state.propertyError,
        )
        assertNull(state.propertyEditor)

        state.togglePropertyCheckbox("draft")
        assertEquals(
            "Save or cancel the body of Alpine before toggling it.",
            state.propertyError,
        )

        state.changePropertyType("weight", PropertyType.Text)
        assertEquals(
            "Save or cancel the body of Alpine before changing its type.",
            state.propertyError,
        )

        state.beginPropertyAdd()
        assertEquals(
            "Save or cancel the body of Alpine before adding a property.",
            state.propertyError,
        )
        assertNull(state.propertyEditor)

        state.beginPropertyRename("status")
        assertEquals(
            "Save or cancel the body of Alpine before renaming it.",
            state.propertyError,
        )
        assertNull(state.propertyEditor)

        state.applyProperties()
        assertEquals(
            "Save or cancel the body of Alpine before applying its properties.",
            state.propertyError,
        )

        state.removeProperty("status")
        assertEquals(
            "Save or cancel the body of Alpine before removing a property.",
            state.propertyError,
        )

        assertTrue("set-property" !in transport.commands)
        assertTrue("set-properties" !in transport.commands)
    }

    @Test
    fun `saving a note leaves its tab active and in step with the pane`() {
        val transport = editingTransport()
        transport.results["set-body"] = shownPayload(source = FRONTMATTER + "\nSaved body.\n")
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Saved body.\n"
        state.save()
        awaitIdle(state)

        // A save is not a navigation: the tab it was made from stays open and stays active.
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertEquals(0, state.activeTabIndex)
        assertEquals("Saved body.\n", noteBody(state.note?.source.orEmpty()))
        assertFalse(state.editing)
        assertNull(state.error)
    }

    @Test
    fun `leaving the vault closes every tab`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir(), InMemoryRecentVaultsStore())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.select(BOREAL)
        awaitIdle(state)
        assertEquals(listOf(ALPINE, BOREAL), state.tabs)

        state.closeVault()
        awaitIdle(state)

        assertEquals(emptyList(), state.tabs)
        assertEquals(-1, state.activeTabIndex)
        assertNull(state.selected)
        assertNull(state.note)
    }

    @Test
    fun `switching the note pane to the graph asks one focused question`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nSee [[Boreal]].\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(
                edgePayload(ALPINE, "LINKS", BOREAL),
                // The same relationship the body already publishes: the graph must not count it twice.
                edgePayload(ALPINE, "links", BOREAL),
            ),
        )
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        assertEquals(NotePaneMode.Graph, state.notePaneMode)
        // The note itself is untouched: the graph replaces the pane's view, not its content.
        assertEquals(ALPINE, state.selected)
        assertEquals(FRONTMATTER + "\nSee [[Boreal]].\n", state.note?.source)
        assertTrue("local-graph" in transport.commands, "the pane asked the engine for a local graph")
        val request = lastLocalGraphRequest(transport)
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals("1", request.getValue("depth").jsonPrimitive.content)
        val graph = assertNotNull(state.graph)
        assertEquals(listOf("Alpine", "Boreal"), graph.nodes.map { it.note?.title })
        assertEquals(listOf(30f, 0f), graph.nodes.map { it.weight })
        assertEquals(1, graph.neighbourCount)
        assertEquals(1, graph.edges.size)
        assertNull(state.graphError)
    }

    @Test
    fun `the local graph state requests default bfs options in one query`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        val request = transport.sent.single {
            it.getValue("cmd").jsonPrimitive.content == "local-graph"
        }
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals("1", request.getValue("depth").jsonPrimitive.content)
        assertEquals("true", request.getValue("outgoing").jsonPrimitive.content)
        assertEquals("true", request.getValue("backlinks").jsonPrimitive.content)
        assertEquals("false", request.getValue("internal_links").jsonPrimitive.content)
        assertNull(state.graphError)
    }

    @Test
    fun `the local graph state forwards custom depth and direction options`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
        )
        val state = state(transport, newVaultDir())
        state.updateLocalGraphOptions(
            LocalGraphOptions(depth = 3, outgoing = false, backlinks = true, internalLinks = true),
        )

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        val request = transport.sent.single {
            it.getValue("cmd").jsonPrimitive.content == "local-graph"
        }
        assertEquals("3", request.getValue("depth").jsonPrimitive.content)
        assertEquals("false", request.getValue("outgoing").jsonPrimitive.content)
        assertEquals("true", request.getValue("backlinks").jsonPrimitive.content)
        assertEquals("true", request.getValue("internal_links").jsonPrimitive.content)
    }

    @Test
    fun `local graph advanced filters are isolated and errors keep the last valid graph`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nSee [[Boreal]].\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        transport.results["graph-query"] = graphQueryPayload(matches = listOf("boreal.md"))
        val state = state(transport, newVaultDir())
        val globalFilters = WholeVaultFilters(searchQuery = "path:global")

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)
        state.updateWholeVaultFilters(globalFilters)
        state.updateLocalGraphFilters(WholeVaultFilters(searchQuery = "line:needle"))
        awaitTrue("the local advanced query to apply") {
            !state.localGraphQueryBusy && state.localGraphQueryMatches.any { it.query == "line:needle" }
        }

        assertEquals(globalFilters, state.wholeVaultFilters)
        assertEquals(listOf("Alpine", "Boreal"), state.graph?.nodes?.map { it.title })
        val validGraph = assertNotNull(state.graph)
        transport.results["graph-query"] = graphQueryPayload(error = "unsupported query syntax")
        state.updateLocalGraphFilters(state.localGraphFilters.copy(searchQuery = "line:/[/"))
        awaitTrue("the local query error to be reported") {
            !state.localGraphQueryBusy && state.localGraphQueryErrors.containsKey("line:/[/")
        }

        assertEquals(validGraph, state.graph)
        assertEquals(globalFilters, state.wholeVaultFilters)
        assertEquals(1, transport.commands.count { it == "local-graph" })
    }

    @Test
    fun `only the newest local advanced query response changes the local picture`() {
        val transport = ScriptedTransport()
        val releaseFirstQuery = CountDownLatch(1)
        transport.results["list"] = notesPayload(ALPINE, BOREAL, CYAN)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nSee [[Boreal]].\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            localGraphNodePayload(CYAN, hop = 1, weight = 0f),
            edges = listOf(
                edgePayload(ALPINE, "LINKS", BOREAL),
                edgePayload(ALPINE, "LINKS", CYAN),
            ),
        )
        transport.results["graph-query"] = graphQueryPayload(matches = listOf("boreal.md"))
        val state = state(transport, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)
        transport.gates["graph-query"] = releaseFirstQuery
        state.updateLocalGraphFilters(WholeVaultFilters(searchQuery = "line:first"))
        awaitTrue("the first local query to be in flight") {
            transport.commands.count { it == "graph-query" } == 1
        }
        transport.results["graph-query"] = graphQueryPayload(matches = listOf("cyan.md"))
        state.updateLocalGraphFilters(WholeVaultFilters(searchQuery = "line:second"))
        releaseFirstQuery.countDown()
        awaitTrue("the second local query to apply") {
            !state.localGraphQueryBusy && state.localGraphQueryMatches.any { it.query == "line:second" }
        }

        assertEquals(listOf("Alpine", "Cyan"), state.graph?.nodes?.map { it.title })
        assertEquals(listOf("line:second"), state.localGraphQueryMatches.map { it.query })
        assertEquals(2, transport.commands.count { it == "graph-query" })
    }

    @Test
    fun `opening a node in the graph re-centres it on that note`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        // A second answer for the note that is now in the middle, as the engine would give it.
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(BOREAL, hop = 0, weight = 30f),
            localGraphNodePayload(ALPINE, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        state.select(BOREAL)
        awaitIdle(state)
        awaitGraph(state)

        assertEquals(BOREAL, state.selected)
        assertEquals("Boreal", lastLocalGraphRequest(transport).getValue("note").jsonPrimitive.content)
        assertEquals(BOREAL, assertNotNull(state.graph).focus)
        assertEquals(listOf("Alpine"), state.graph?.nodes?.drop(1)?.map { it.note?.title })
    }

    @Test
    fun `a note with no links is a graph of one and needs no second question`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nAlone.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        state.showGraph()
        awaitGraph(state)

        val graph = assertNotNull(state.graph)
        assertFalse(graph.hasNeighbours)
        assertEquals(0, graph.neighbourCount)
        assertFalse(graph.truncated)
        assertNull(state.graphError)
    }

    @Test
    fun `a failed graph request is reported in the pane and leaves the note on screen`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        transport.rejected["local-graph"] = "Note not found: \"Alpine\""

        state.showGraph()
        awaitGraph(state)

        assertEquals(
            "The engine rejected local-graph: Note not found: \"Alpine\"",
            state.graphError,
        )
        assertNull(state.graph)
        // The failure is the graph pane's, not the window's: the note is still readable.
        assertNull(state.error)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
    }

    @Test
    fun `the document is back on request and the graph answer stops mattering`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        state.showDocument()
        awaitGraph(state)

        assertEquals(NotePaneMode.Document, state.notePaneMode)
        assertNull(state.graph)
        assertEquals(ALPINE, state.selected)
        assertEquals(FRONTMATTER + "\nBody text.\n", state.note?.source)
    }

    @Test
    fun `leaving the vault puts the pane back on the document`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
        transport.results["local-graph"] = localGraphPayload(
            localGraphNodePayload(ALPINE, hop = 0, weight = 30f),
            localGraphNodePayload(BOREAL, hop = 1, weight = 0f),
            edges = listOf(edgePayload(ALPINE, "LINKS", BOREAL)),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showGraph()
        awaitGraph(state)

        state.closeVault()
        awaitIdle(state)
        awaitGraph(state)

        assertEquals(NotePaneMode.Document, state.notePaneMode)
        assertNull(state.graph)
        assertNull(state.graphError)
    }

    @Test
    fun `creating a note opens it as a tab and refreshes the listing`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        val created = NoteRef("nuevo", "Kicker", "Project", "nuevo.md", listOf("backend"))
        transport.results["create"] = shownPayload(
            source = "---\nid: nuevo\ntitle: Kicker\ntype: Project\n---\n\nFirst body.\n",
            note = created,
        )
        // The listing the next `list` answers with already holds the created note.
        transport.results["list"] = notesPayload(ALPINE, created)

        state.beginCreate()
        state.createNote("Kicker", type = "Project", tags = listOf("backend"))
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "create" }
        assertEquals("Kicker", request.getValue("title").jsonPrimitive.content)
        assertEquals("Project", request.getValue("type").jsonPrimitive.content)
        assertEquals(
            listOf("backend"),
            request.getValue("tags").jsonArray.map { it.jsonPrimitive.content },
        )
        // The vault is re-read, so the tree and the switcher both see the note that now exists.
        assertEquals(listOf(ALPINE, created), state.notes)
        // The engine's answer is the note, so opening it costs no second `show`.
        assertEquals(0, transport.commands.count { it == "show" })
        assertEquals(listOf(created), state.tabs)
        assertEquals(created, state.selected)
        assertEquals("First body.\n", noteBody(state.note?.source.orEmpty()))
        assertFalse(state.creating)
        assertNull(state.createError)
        assertNull(state.error)
        assertFalse(state.busy)
    }

    @Test
    fun `the create form suggests the type the vault uses most`() {
        val otherProject = NoteRef("proyecto", "Proyecto", "Project", "proyecto.md")
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL, otherProject)
        val state = state(transport, newVaultDir())

        // Before a vault is open there is nothing to count, so the answer is the engine's default.
        assertEquals("Note", state.suggestedType())

        state.openVault()
        awaitIdle(state)
        assertEquals("Project", state.suggestedType())
    }

    @Test
    fun `an empty title is refused before any request`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.beginCreate()

        state.createNote("   ", type = "Note")
        awaitIdle(state)

        assertEquals("A note needs a title.", state.createError)
        // The form stays open on the field that needs an answer, and nothing was sent.
        assertTrue(state.creating)
        assertEquals(listOf("list", "tree"), transport.commands)
        assertTrue(state.tabs.isEmpty())
        assertNull(state.selected)
    }

    @Test
    fun `a failed create surfaces the engine text and opens no tab`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        transport.rejected["create"] = "A note needs a type"

        state.beginCreate()
        state.createNote("Kicker")
        awaitIdle(state)

        assertEquals("The engine rejected create: A note needs a type", state.createError)
        assertTrue(state.creating)
        assertFalse(state.createBusy)
        assertFalse(state.busy)
        assertTrue(state.tabs.isEmpty())
        assertNull(state.selected)
        assertEquals(listOf(ALPINE), state.notes)
    }

    @Test
    fun `the quick switcher debounces a burst of keystrokes into one search`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["search"] = notesPayload(BOREAL)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.openQuickSwitcher()
        state.updateQuickSwitcherQuery("b")
        state.updateQuickSwitcherQuery("bo")
        state.updateQuickSwitcherQuery("bor")
        awaitTrue("the debounced search") { "search" in transport.commands }
        awaitPalette(state)

        // One request for the word, not one for each character.
        assertEquals(listOf("bor"), searchedQueries(transport))
        assertEquals(listOf(BOREAL), state.quickSwitcherResults)
        assertNull(state.quickSwitcherError)
        assertTrue(state.quickSwitcherOpen)
    }

    @Test
    fun `an answer for a query the user replaced never reaches the list`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        // The slow query answers a note the newest query does not match.
        transport.results["search"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        val slow = CountDownLatch(1)
        transport.gates["search"] = slow
        state.openQuickSwitcher()
        state.updateQuickSwitcherQuery("alp")
        awaitTrue("the slow search") { "search" in transport.commands }

        // The user keeps typing while that answer is still on its way.
        transport.gates.clear()
        transport.results["search"] = notesPayload(BOREAL)
        state.updateQuickSwitcherQuery("bor")
        slow.countDown()
        awaitTrue("the newest answer") { state.quickSwitcherResults == listOf(BOREAL) }
        awaitPalette(state)

        assertEquals(listOf("alp", "bor"), searchedQueries(transport))
        assertEquals(listOf(BOREAL), state.quickSwitcherResults)
    }

    @Test
    fun `the quick switcher opens the highlighted note in a tab`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["search"] = notesPayload(BOREAL, CYAN)
        transport.results["show"] = shownPayload(
            source = "---\nid: cyan\ntitle: Cyan\ntype: Note\n---\n\nCyan body.\n",
            note = CYAN,
        )
        transport.results["backlinks"] = backlinksPayload()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.openQuickSwitcher()
        state.updateQuickSwitcherQuery("c")
        awaitTrue("the palette results") { state.quickSwitcherResults.size == 2 }
        awaitPalette(state)

        // The rows keep the shared vault order, so the second one is Cyan.
        assertEquals(listOf(BOREAL, CYAN), state.quickSwitcherResults)
        state.moveQuickSwitcherSelection(1)
        state.openQuickSwitcherSelection()
        awaitIdle(state)

        assertEquals(CYAN, state.selected)
        assertEquals(listOf(CYAN), state.tabs)
        assertFalse(state.quickSwitcherOpen)
        val shown = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "show" }
        assertEquals("Cyan", shown.getValue("note").jsonPrimitive.content)
    }

    @Test
    fun `deleting a note closes its tab and refreshes the listing`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.select(BOREAL)
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        assertEquals(listOf(ALPINE, BOREAL), state.tabs)

        // The vault holds one note fewer once the engine has moved it.
        transport.results["delete"] = deletePayload(path = "alpine.md")
        transport.results["list"] = notesPayload(BOREAL)
        transport.results["show"] = shownPayload(
            note = BOREAL,
            source = "---\nid: boreal\ntitle: Boreal\ntype: Project\n---\n\nBoreal body.\n",
        )

        state.delete(ALPINE)
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "delete" }
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals(listOf(BOREAL), state.notes)
        assertEquals(listOf(BOREAL), state.tabs, "the deleted note keeps no tab")
        assertEquals(BOREAL, state.selected, "the tab on the right takes over")
        assertEquals("Boreal", state.note?.title)
        assertNull(state.error)
        assertFalse(state.busy)
    }

    @Test
    fun `deleting the last note returns the pane to its empty state`() {
        val transport = editingTransport()
        transport.results["list"] = notesPayload(ALPINE)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        transport.results["delete"] = deletePayload(path = "alpine.md")
        transport.results["list"] = notesPayload()

        state.deleteSelected()
        awaitIdle(state)

        assertEquals(emptyList(), state.notes)
        assertEquals(emptyList(), state.tabs)
        assertNull(state.selected)
        assertNull(state.note)
        assertEquals(-1, state.activeTabIndex)
        assertFalse(state.busy)
    }

    @Test
    fun `a failed delete changes nothing and shows the engine message`() {
        val transport = editingTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        val asked = transport.commands.toList()
        val shown = state.note
        transport.rejected["delete"] = "Note not found: \"Alpine\""

        state.delete(ALPINE)
        awaitIdle(state)

        assertEquals("The engine rejected delete: Note not found: \"Alpine\"", state.error)
        assertEquals(listOf(ALPINE, BOREAL), state.notes)
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertEquals(shown, state.note)
        assertFalse(state.busy)
        // A refused delete asks nothing else of the engine: the listing is not re-read.
        assertEquals(asked + "delete", transport.commands)
    }

    @Test
    fun `deleting the note being edited is refused so the draft survives`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        state.draft = "Half-written body.\n"
        val asked = transport.commands.toList()

        state.delete(ALPINE)
        awaitIdle(state)

        assertEquals("Save or cancel the body of Alpine before deleting it.", state.error)
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals(ALPINE, state.selected)
        assertTrue(state.editing)
        assertEquals("Half-written body.\n", state.draft)
        assertEquals(asked, transport.commands)
    }

    @Test
    fun `renaming moves the file, the tab follows it and the tree shows the new name`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        val renamed = ALPINE.copy(title = "Alpine ridge", path = "Alpine ridge.md")
        val source = FRONTMATTER.replace("title: Alpine", "title: Alpine ridge") + "\nBody text.\n"
        transport.results["rename"] = renamedPayload(
            note = renamed,
            source = source,
            previousPath = "alpine.md",
            rewritten = 1,
            rewrittenPaths = listOf("cortex.md"),
            broken = 0,
        )
        // The tree is ordered by title and the row's path changed, so the answer is the new listing.
        transport.results["list"] = notesPayload(renamed)
        // The notes that linked here now name the new file, so the panel is re-read.
        transport.results["backlinks"] = backlinksPayload()

        state.beginRename()
        assertEquals(ALPINE, state.renameTarget, "the dialog is seeded from the open note")
        state.renameNote("  Alpine ridge  ")
        awaitIdle(state)

        val request = transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "rename" }
        assertEquals("Alpine", request.getValue("note").jsonPrimitive.content)
        assertEquals("Alpine ridge", request.getValue("title").jsonPrimitive.content)
        assertEquals(listOf(renamed), state.notes, "the tree row shows the new name and path")
        // The tab was opened for `alpine.md`, and only `previous_path` says where it went.
        assertEquals(listOf(renamed), state.tabs, "the open tab follows the file it was holding")
        assertEquals(1, state.tabs.size, "the tab moved instead of opening a second one")
        assertEquals(renamed, state.selected)
        assertEquals(source, state.note?.source, "the pane shows the note the engine wrote")
        assertEquals(emptyList(), state.backlinks, "the old path is gone from the panel")
        assertEquals("Renamed Alpine ridge; 1 note updated.", state.renameNotice)
        assertFalse(state.renaming)
        assertNull(state.renameTarget)
        assertNull(state.error)
    }

    @Test
    fun `a rename leaves a quiet notice with the number of notes it updated`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)

        val renamed = ALPINE.copy(title = "Alpine ridge", path = "Alpine ridge.md")
        transport.results["rename"] = renamedPayload(
            note = renamed,
            source = FRONTMATTER.replace("title: Alpine", "title: Alpine ridge") + "\nBody text.\n",
            previousPath = "alpine.md",
            rewritten = 3,
            rewrittenPaths = listOf("cortex.md", "profile.md", "sources.md"),
            broken = 0,
        )
        transport.results["list"] = notesPayload(renamed)

        state.beginRename()
        state.renameNote("Alpine ridge")
        awaitIdle(state)

        assertEquals("Renamed Alpine ridge; 3 notes updated.", state.renameNotice)
        // The count is a notice, never a dialog, and it is the only thing the rename says.
        assertNull(state.error)
        assertEquals("Renamed Alpine ridge.", renamedNotice("Alpine ridge", 0, brokenLinks = 0))
        assertEquals(
            "Renamed Alpine ridge; 1 note updated.",
            renamedNotice("Alpine ridge", 1, brokenLinks = 0),
        )
        assertEquals(
            "Renamed Alpine ridge. 1 note now has a link that no longer resolves.",
            renamedNotice("Alpine ridge", 0, brokenLinks = 1),
        )

        state.dismissRenameNotice()
        assertNull(state.renameNotice)
    }

    @Test
    fun `an empty title is refused for a rename before any request`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        val asked = transport.commands.toList()

        state.beginRename()
        state.renameNote("   ")
        awaitIdle(state)

        assertEquals("A note needs a title.", state.renameError)
        assertTrue(state.renaming, "the dialog stays open on the field that needs an answer")
        assertFalse(state.renameBusy)
        assertEquals(asked, transport.commands)
        assertEquals(listOf(ALPINE), state.tabs)
    }

    @Test
    fun `a failed rename keeps the dialog open with the engine text`() {
        val transport = editingTransport()
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        transport.rejected["rename"] = "A note needs a title"

        state.beginRename()
        state.renameNote("Alpine ridge")
        awaitIdle(state)

        assertEquals("The engine rejected rename: A note needs a title", state.renameError)
        assertTrue(state.renaming)
        assertFalse(state.renameBusy)
        assertNull(state.renameNotice)
        assertEquals(listOf(ALPINE), state.tabs)
        assertEquals("Alpine", state.selected?.title)
        assertFalse(state.busy)
    }

    private fun freshTransport(): ScriptedTransport = ScriptedTransport().also { transport ->
        transport.results["list"] = notesPayload()
    }

    /** Takes the read bit off [directory], which is what makes it unreadable to its own owner. */
    private fun denyReading(directory: Path) {
        Files.setPosixFilePermissions(
            directory,
            setOf(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE),
        )
        assertFalse(Files.isReadable(directory))
    }

    /** Puts the read bit back so the scratch directory can be deleted. */
    private fun allowReading(directory: Path) {
        Files.setPosixFilePermissions(
            directory,
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            ),
        )
    }

    private fun propertiesTransport(): ScriptedTransport = ScriptedTransport().also { transport ->
        transport.results["list"] = notesPayload(ALPINE)
        transport.results["show"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("meta", buildJsonObject { put("region", "eu") })
                put("status", "active")
                put("title", "Alpine")
                put("weight", 7)
            },
        )
        transport.results["backlinks"] = backlinksPayload()
    }

    private fun openAlpine(state: OnyxDesktopState) {
        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
    }

    private fun propertyRow(state: OnyxDesktopState, key: String): NoteProperty =
        state.note?.properties?.firstOrNull { it.key == key }
            ?: fail("the note has no $key property: ${state.note?.properties}")

    private fun lastPropertyRequest(transport: ScriptedTransport): JsonObject =
        transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "set-property" }

    private fun lastRequest(transport: ScriptedTransport, command: String): JsonObject =
        transport.sent.last { it.getValue("cmd").jsonPrimitive.content == command }

    private fun displayedRow(state: OnyxDesktopState, key: String): NoteProperty =
        state.displayedProperties.firstOrNull { it.key == key }
            ?: fail("the preview has no $key row: ${state.displayedProperties}")

    /** A note whose frontmatter mixes the types a Properties panel edits. */
    private fun mixedPropertiesTransport(): ScriptedTransport = ScriptedTransport().also { transport ->
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(
            source = FRONTMATTER + "\nBody text.\n",
            frontmatter = buildJsonObject {
                put("id", "alpine")
                put("status", "active")
                put("draft", false)
                put("weight", 7)
                putJsonArray("areas") { add("saas"); add("tool") }
            },
        )
        transport.results["backlinks"] = backlinksPayload()
    }

    private fun editingTransport(): ScriptedTransport = ScriptedTransport().also { transport ->
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["show"] = shownPayload(source = FRONTMATTER + "\nBody text.\n")
        transport.results["backlinks"] = backlinksPayload()
    }

    private fun state(
        transport: EngineTransport,
        vault: Path,
        recent: RecentVaultsStore = InMemoryRecentVaultsStore(),
    ): OnyxDesktopState {
        if (transport is ScriptedTransport) {
            // Every vault open and every mutation reads the structure as well as the listing; a
            // test that does not script it gets an empty one, which is the flat list the tree
            // degrades to.
            transport.results.putIfAbsent("tree", treePayload())
        }
        return OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }, recent).also {
            it.vaultPath = vault.toString()
        }
    }

    /**
     * Waits for the recents list to reach its store, so a read after an action is not a race.
     *
     * The state owns the write and hands out the wait for it, which is why a test needs neither a
     * sleep nor a poll of the file: act, await this, then read.
     */
    private fun awaitRecentsPersisted(state: OnyxDesktopState) {
        runBlocking { state.awaitRecentVaultsPersisted() }
    }

    @Test
    fun `global search debounces a burst of terms and keeps engine result order`() {
        val transport = ScriptedTransport()
        val expected = listOf(
            GlobalSearchHit(
                title = "Boreal",
                path = "boreal.md",
                type = "note",
                snippets = listOf(SearchSnippet(line = 4, text = "A tagged result.")),
            ),
            GlobalSearchHit(
                title = "Alpine",
                path = "alpine.md",
                type = "note",
                snippets = listOf(SearchSnippet(line = 2, text = "Another tagged result.")),
            ),
        )
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["global-search"] = globalSearchPayload(*expected.toTypedArray())
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)

        state.openGlobalSearch()
        state.updateGlobalSearchQuery("tag:")
        state.updateGlobalSearchQuery("tag:s")
        state.updateGlobalSearchQuery("tag:saas")
        awaitTrue("the global search request") { "global-search" in transport.commands }
        awaitGlobalSearch(state)

        assertEquals(listOf("tag:saas"), globalSearchQueries(transport))
        assertEquals(expected, state.globalSearchResults)
        assertTrue(state.globalSearchOpen)
        assertNull(state.globalSearchError)
    }

    @Test
    fun `a stale global search response cannot replace the newest query`() {
        val transport = ScriptedTransport()
        transport.results["list"] = notesPayload(ALPINE, BOREAL)
        transport.results["global-search"] = globalSearchPayload(
            GlobalSearchHit("Alpine", "alpine.md", "note"),
        )
        val state = state(transport, newVaultDir())
        state.openVault()
        awaitIdle(state)
        val slow = CountDownLatch(1)
        transport.gates["global-search"] = slow

        state.openGlobalSearch()
        state.updateGlobalSearchQuery("tag:old")
        awaitTrue("the slow global search") { "global-search" in transport.commands }

        transport.gates.clear()
        transport.results["global-search"] = globalSearchPayload(
            GlobalSearchHit("Boreal", "boreal.md", "note"),
        )
        state.updateGlobalSearchQuery("tag:new")
        slow.countDown()
        awaitTrue("the newest global search result") {
            state.globalSearchResults.singleOrNull()?.path == "boreal.md"
        }
        awaitGlobalSearch(state)

        assertEquals(listOf("tag:old", "tag:new"), globalSearchQueries(transport))
        assertEquals("boreal.md", state.globalSearchResults.single().path)
        assertNull(state.globalSearchError)
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) fail("the state stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    /** The last `local-graph` request the pane sent, which is the one that decides the picture. */
    private fun lastLocalGraphRequest(transport: ScriptedTransport): JsonObject =
        transport.sent.last { it.getValue("cmd").jsonPrimitive.content == "local-graph" }

    /** The queries the palette sent, in order, so a debounce is visible as one entry. */
    private fun searchedQueries(transport: ScriptedTransport): List<String> =
        transport.sent
            .filter { it.getValue("cmd").jsonPrimitive.content == "search" }
            .map { it.getValue("query").jsonPrimitive.content }

    private fun globalSearchQueries(transport: ScriptedTransport): List<String> =
        transport.sent
            .filter { it.getValue("cmd").jsonPrimitive.content == "global-search" }
            .map { it.getValue("query").jsonPrimitive.content }

    private fun awaitGlobalSearch(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.globalSearchBusy) {
            if (System.nanoTime() > deadline) fail("global search stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    /** Waits for the palette's own query, which has its own progress flag. */
    private fun awaitPalette(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.quickSwitcherBusy) {
            if (System.nanoTime() > deadline) fail("the quick switcher stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    /** Waits for the graph query, which has its own progress flag and its own generation. */
    private fun awaitGraph(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.graphBusy) {
            if (System.nanoTime() > deadline) fail("the graph stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    /** Waits for an effect the state does off the UI thread, such as writing the recent list. */
    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("$what did not happen within $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-desktop-state").also { scratch.add(it) }

    /** A path for the recent-vaults file, inside a scratch directory this test deletes. */
    private fun newRecentFile(): Path =
        Files.createTempDirectory("onyx-recent-vaults").also { scratch.add(it) }
            .resolve("recent-vaults.properties")

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(Comparator.reverseOrder()).forEach { File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val ALPINE = NoteRef("alpine", "Alpine", "Note", "alpine.md")
        val BOREAL = NoteRef("boreal", "Boreal", "Project", "boreal.md")
        val CYAN = NoteRef("cyan", "Cyan", "Note", "cyan.md")

        /** A note source with a frontmatter block, so [noteBody] has something to strip. */
        val FRONTMATTER = """
            ---
            id: alpine
            title: Alpine
            type: Note
            ---
        """.trimIndent()
    }
}

/**
 * The recents store of a test that holds its write open until [release] is counted down.
 *
 * It is how a test sees the moment a write is in flight: [writing] counts down when the write has
 * begun, and nothing reaches [entries] until the test lets it go.
 */
private class GatedRecentVaultsStore(
    private val writing: CountDownLatch,
    private val release: CountDownLatch,
) : RecentVaultsStore {
    @Volatile
    private var entries: List<RecentVault> = emptyList()

    override fun load(): List<Path> = loadEntries().map { it.path }

    override fun loadEntries(): List<RecentVault> = entries

    override fun save(vaults: List<Path>) = saveEntries(vaults.map(::RecentVault))

    override fun saveEntries(vaults: List<RecentVault>) {
        writing.countDown()
        release.await(GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        entries = vaults.toList()
    }

    private companion object {
        const val GATE_TIMEOUT_SECONDS = 10L
    }
}

/** A recents store whose file is read-only, which is what a locked-down data directory looks like. */
private class UnwritableRecentVaultsStore : RecentVaultsStore {
    override fun load(): List<Path> = emptyList()

    override fun save(vaults: List<Path>): Unit = throw IOException("Read-only file system")
}

/**
 * Answers the state holder's requests from a script instead of a process.
 *
 * [results] and [rejected] are mutable on purpose: a test swaps one between two calls to stand in
 * for a file that changed on disk. [failures] stands in for a broken connection. [sent] keeps the
 * parameters of every request, so a test can assert what was written, not only which command ran.
 */
internal class ScriptedTransport : EngineTransport {
    val results = mutableMapOf<String, JsonObject>()
    val rejected = mutableMapOf<String, String>()
    val failures = mutableMapOf<String, EngineException>()

    /**
     * A command whose answer waits for the test to count it down, standing in for a slow query.
     *
     * The scripted result is chosen before the wait, so a test can swap in the answer the *next*
     * call should give while this one is still in flight.
     */
    val gates = mutableMapOf<String, CountDownLatch>()

    val commands = mutableListOf<String>()
    val sent = mutableListOf<JsonObject>()
    var closeCount = 0

    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val command = request.getValue("cmd").jsonPrimitive.content
        val id = request.getValue("id")
        commands += command
        sent += request

        failures[command]?.let { throw it }
        rejected[command]?.let { message ->
            return buildJsonObject {
                put("id", id)
                put("ok", false)
                put("error", message)
            }.toString()
        }
        val result = results[command] ?: error("no scripted result for $command")
        // A gated command holds its answer until the test lets go; the timeout only keeps a bug
        // from hanging the suite forever.
        gates.remove(command)?.await(GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        return buildJsonObject {
            put("id", id)
            put("ok", true)
            put("result", result)
        }.toString()
    }

    override fun close() {
        closeCount++
    }

    private companion object {
        const val GATE_TIMEOUT_SECONDS = 10L
    }
}

internal fun noteJson(note: NoteRef): JsonObject = buildJsonObject {
    note.id?.let { put("id", it) }
    put("title", note.title)
    put("kind", note.kind)
    put("path", note.path)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
}

internal fun notesPayload(vararg notes: NoteRef): JsonObject = buildJsonObject {
    putJsonArray("notes") { notes.forEach { add(noteJson(it)) } }
    putJsonArray("warnings") {}
}

internal fun globalSearchPayload(vararg hits: GlobalSearchHit): JsonObject = buildJsonObject {
    putJsonArray("results") {
        hits.forEach { hit ->
            addJsonObject {
                put("title", hit.title)
                put("path", hit.path)
                put("type", hit.type)
                putJsonArray("snippets") {
                    hit.snippets.forEach { snippet ->
                        addJsonObject {
                            put("line", snippet.line)
                            put("text", snippet.text)
                        }
                    }
                }
            }
        }
    }
    putJsonArray("warnings") {}
}

internal fun graphQueryPayload(
    matches: List<String> = emptyList(),
    error: String? = null,
): JsonObject = buildJsonObject {
    putJsonArray("results") {
        addJsonObject {
            putJsonArray("matches") { matches.forEach { add(it) } }
            error?.let { put("error", it) }
        }
    }
}

/** One `{source, predicate, target}` edge of a `graph` answer. */
internal fun edgePayload(source: NoteRef, predicate: String, target: NoteRef): JsonObject =
    buildJsonObject {
        put("source", noteJson(source))
        put("predicate", predicate)
        put("target", noteJson(target))
    }

internal fun localGraphNodePayload(note: NoteRef, hop: Int, weight: Float): JsonObject = buildJsonObject {
    put("id", "path:${note.path}")
    note.id?.let { put("note_id", it) }
    put("path", note.path)
    put("title", note.title)
    put("kind", note.kind)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
    put("node_type", "note")
    put("hop", hop)
    put("weight", weight.toDouble())
}

internal fun localGraphPayload(
    vararg nodes: JsonObject,
    edges: List<JsonObject> = emptyList(),
): JsonObject = buildJsonObject {
    val indicesByPath = nodes.mapIndexedNotNull { index, node ->
        node["path"]?.jsonPrimitive?.content?.let { path -> path to index }
    }.toMap()
    putJsonArray("nodes") {
        nodes.forEachIndexed { index, node ->
            addJsonObject {
                put("index", index)
                node.forEach { (key, value) -> put(key, value) }
            }
        }
    }
    putJsonArray("edges") {
        edges.forEach { edge ->
            val sourcePath = requireNotNull(edge["source"]).jsonObject.getValue("path").jsonPrimitive.content
            val targetPath = requireNotNull(edge["target"]).jsonObject.getValue("path").jsonPrimitive.content
            addJsonObject {
                put("source", indicesByPath.getValue(sourcePath))
                put("target", indicesByPath.getValue(targetPath))
                put("predicate", requireNotNull(edge["predicate"]).jsonPrimitive.content)
            }
        }
    }
    putJsonArray("warnings") {}
}

internal fun shownPayload(
    source: String,
    links: List<String> = emptyList(),
    note: NoteRef = NoteRef("alpine", "Alpine", "Note", "alpine.md"),
    frontmatter: JsonObject = JsonObject(emptyMap()),
): JsonObject = buildJsonObject {
    note.id?.let { put("id", it) }
    put("title", note.title)
    put("kind", note.kind)
    put("path", note.path)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
    put("source", source)
    putJsonArray("links") { links.forEach { add(it) } }
    put("frontmatter", frontmatter)
    putJsonArray("warnings") {}
}

/** One `delete` answer: what moved, and where it landed. */
internal fun deletePayload(
    path: String,
    trashed: String = ".trash/2024-06-01T120000-$path",
): JsonObject = buildJsonObject {
    put("path", path)
    put("trashed", trashed)
    putJsonArray("warnings") {}
}

/** One `rename` answer: the `show` payload plus where the file moved from and what followed it. */
internal fun renamedPayload(
    note: NoteRef,
    source: String,
    previousPath: String,
    rewritten: Int,
    rewrittenPaths: List<String> = emptyList(),
    broken: Int = 0,
): JsonObject = buildJsonObject {
    note.id?.let { put("id", it) }
    put("title", note.title)
    put("kind", note.kind)
    put("path", note.path)
    putJsonArray("tags") { note.tags.forEach { add(it) } }
    put("source", source)
    putJsonArray("links") {}
    put("frontmatter", JsonObject(emptyMap()))
    put("previous_path", previousPath)
    put("rewritten", rewritten)
    putJsonArray("rewritten_paths") { rewrittenPaths.forEach { add(it) } }
    put("broken_links", broken)
    putJsonArray("warnings") {}
}

internal fun backlinksPayload(vararg sources: NoteRef): JsonObject = buildJsonObject {
    putJsonArray("backlinks") {
        sources.forEach { source ->
            addJsonObject {
                put("source", noteJson(source))
                put("predicate", "LINKS")
            }
        }
    }
    putJsonArray("warnings") {}
}

internal fun unlinkedMentionsPayload(vararg mentions: Pair<NoteRef, String>): JsonObject = buildJsonObject {
    putJsonArray("mentions") {
        mentions.forEach { (source, term) ->
            addJsonObject {
                put("source", noteJson(source))
                put("term", term)
            }
        }
    }
    putJsonArray("warnings") {}
}
