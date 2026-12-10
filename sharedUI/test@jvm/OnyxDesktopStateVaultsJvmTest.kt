package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The vault switcher, driven by a scripted transport like every other state test: a switch is an
 * open of another vault — reordering the recent list, refusing while a draft is open with the
 * state's own sentence, keeping the current vault when the new one fails — and removing an entry
 * from the list touches the list only, never the folder on disk.
 */
class OnyxDesktopStateVaultsJvmTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `switching vaults reorders the recent list with the newest first`() {
        val first = newVaultDir()
        val second = newVaultDir()
        val state = openVaultState(first)

        state.openVaultAt(second)
        awaitIdle(state)
        awaitRecentsPersisted(state)

        assertEquals(second, state.openedVault)
        assertEquals(listOf(second, first), state.recentVaults.map { it.path })
    }

    @Test
    fun `a failed switch keeps the current vault and surfaces the error`() {
        val first = newVaultDir()
        val second = newVaultDir()
        val transport = ScriptedVaultTransport().also {
            it.results["list"] = notesPayload(ALPINE)
            it.results["tree"] = treePayload()
        }
        val state = openVaultState(first, transport)
        awaitIdle(state)
        val opened = state.notes.toList()
        awaitRecentsPersisted(state)
        val recentsBefore = state.recentVaults.toList()
        // A vault that cannot be listed is the way a failed open looks to the state holder.
        transport.failList = "There is no vault directory at $second."

        state.openVaultAt(second)
        awaitIdle(state)

        assertTrue(state.error != null, "the failure must be a visible message")
        assertEquals(first, state.openedVault, "the current vault stays open")
        assertEquals(first.toString(), state.vaultPath, "reopening still targets the current vault")
        assertEquals(opened, state.notes, "the current vault's listing is untouched")
        assertEquals(recentsBefore, state.recentVaults, "a failed switch does not reorder recents")

        transport.failList = null
        val listCount = transport.commands.count { it == "list" }
        state.refresh()
        awaitIdle(state)

        assertEquals(
            listCount + 1,
            transport.commands.count { it == "list" },
            "the current client remains usable",
        )
    }

    @Test
    fun `a tree failure closes the candidate and keeps the current vault usable`() {
        val first = newVaultDir()
        val second = newVaultDir()
        val currentTransport = ScriptedVaultTransport().also {
            it.results["list"] = notesPayload(ALPINE)
            it.results["tree"] = treePayload()
        }
        val candidateTransport = ScriptedVaultTransport().also {
            it.results["list"] = notesPayload(ALPINE)
            it.results["tree"] = treePayload()
            it.failTree = "The candidate vault could not be read."
        }
        val state = OnyxDesktopState(
            scope,
            EngineSessionFactory { vault ->
                OnyxClient(if (vault == first) currentTransport else candidateTransport)
            },
        )
        state.vaultPath = first.toString()
        state.openVault()
        awaitIdle(state)
        awaitRecentsPersisted(state)
        val opened = state.notes.toList()
        val recentsBefore = state.recentVaults.toList()

        state.openVaultAt(second)
        awaitIdle(state)

        assertTrue(state.error != null, "the tree failure must be visible")
        assertEquals(first, state.openedVault, "the current vault stays open")
        assertEquals(opened, state.notes, "the current vault's listing is untouched")
        assertEquals(recentsBefore, state.recentVaults, "a failed switch does not reorder recents")
        assertEquals(0, currentTransport.closeCount, "the current session stays open")
        assertEquals(1, candidateTransport.closeCount, "the failed candidate session is closed")

        val listCount = currentTransport.commands.count { it == "list" }
        state.refresh()
        awaitIdle(state)

        assertEquals(
            listCount + 1,
            currentTransport.commands.count { it == "list" },
            "the current client remains usable",
        )
    }

    @Test
    fun `switching while editing is refused with the state's sentence`() {
        val first = newVaultDir()
        val second = newVaultDir()
        val state = openVaultState(first)
        state.select(ALPINE)
        awaitIdle(state)
        state.startEdit()
        val draft = state.draft

        state.openVaultAt(second)

        assertEquals(
            "Save or cancel the body of Alpine before opening another vault.",
            state.error,
        )
        assertEquals(first, state.openedVault)
        assertTrue(state.editing)
        assertEquals(draft, state.draft)
    }

    @Test
    fun `removing a vault from the list leaves its folder untouched`() {
        val vault = newVaultDir()
        val note = Files.write(vault.resolve("alpine.md"), "kept.\n".toByteArray())
        val recent = newRecentFile()
        val state = openVaultState(vault, recent = PropertiesRecentVaultsStore(recent))
        awaitRecentsPersisted(state)
        assertTrue(Files.exists(vault))

        state.removeRecent(vault)
        awaitRecentsPersisted(state)

        assertEquals(emptyList(), state.recentVaults.map { it.path })
        assertTrue(Files.exists(vault), "removing an entry is not a delete of the folder")
        assertTrue(Files.exists(note), "removing an entry is not a delete of its notes")
    }

    /** Opens [vault] through the scripted transport, with its listing and structure ready. */
    private fun openVaultState(
        vault: Path,
        transport: ScriptedVaultTransport = ScriptedVaultTransport().also {
            it.results["list"] = notesPayload(ALPINE)
            it.results["tree"] = treePayload()
            it.results["show"] = shownPayload(source = "---\ntitle: Alpine\n---\n\nBody text.\n")
            it.results["backlinks"] = backlinksPayload()
        },
        recent: RecentVaultsStore = InMemoryRecentVaultsStore(),
    ): OnyxDesktopState {
        val state = OnyxDesktopState(scope, EngineSessionFactory { OnyxClient(transport) }, recent)
        state.vaultPath = vault.toString()
        state.openVault()
        awaitIdle(state)
        return state
    }

    /** A transport whose initial `list` or `tree` can fail, standing in for a vault that cannot open. */
    private class ScriptedVaultTransport : EngineTransport {
        val results = mutableMapOf<String, kotlinx.serialization.json.JsonObject>()
        var failList: String? = null
        var failTree: String? = null
        val commands = mutableListOf<String>()
        var closeCount = 0

        override fun exchange(requestLine: String): String {
            val request = Json.parseToJsonElement(requestLine).jsonObject
            val command = request.getValue("cmd").jsonPrimitive.content
            commands += command
            val failure = when (command) {
                "list" -> failList
                "tree" -> failTree
                else -> null
            }
            failure?.let {
                return buildJsonObject {
                    put("ok", false)
                    put("error", it)
                }.toString()
            }
            val result = results[command] ?: error("no scripted result for $command")
            return buildJsonObject {
                put("id", request.getValue("id"))
                put("ok", true)
                put("result", result)
            }.toString()
        }

        override fun close() {
            closeCount += 1
        }
    }

    private fun awaitRecentsPersisted(state: OnyxDesktopState) {
        runBlocking { state.awaitRecentVaultsPersisted() }
    }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) fail("the state stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-vaults").also { scratch.add(it) }

    private fun newRecentFile(): Path =
        Files.createTempDirectory("onyx-recent-vaults").also { scratch.add(it) }
            .resolve("recent-vaults.properties")

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach { java.io.File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L

        val ALPINE = NoteRef("alpine", "Alpine", "Note", "alpine.md")
    }
}
