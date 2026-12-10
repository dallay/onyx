package com.dallay.onyx

import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.graphmodel.WholeVaultFilters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The whole vault, from the window's state: the compact read, the chunked layout, the picture that is
 * published as it settles, and what happens when a host, a vault or a query is not there.
 *
 * The engine is a scripted transport, so the test can make a layout take three chunks, fail one, or
 * arrive after the vault was closed — none of which a real engine can be asked to do on demand.
 */
class WholeVaultStateTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `the whole vault is read compactly and its positions are published as they settle`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 4, edges = listOf(0 to 1, 1 to 2, 2 to 3))
        scripts.whole.layouts += listOf(
            layoutAnswer(offset = 2, converged = false, points = points(4, 0.2f)),
            layoutAnswer(offset = 4, converged = true, points = points(4, 0.8f)),
        )
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)

        assertEquals(NotePaneMode.WholeVault, state.notePaneMode)
        assertEquals(listOf("graph-all", "layout", "layout"), scripts.whole.commands)
        // The second chunk continues the first: it is asked for from where the answer said it was.
        assertEquals(listOf(0, 2), scripts.whole.layoutRequests.map { it.getValue("offset").jsonPrimitive.content.toInt() })
        assertNull(state.wholeVaultProgress)
        assertNull(state.wholeVaultError)
        val picture = assertNotNull(state.wholeVault)
        assertEquals(4, picture.drawnNodes)
        assertEquals(3, picture.drawnEdges)
        assertEquals(4, picture.totalNodes)
        // The fitted positions are the last chunk's, brought into the frame the canvas draws in.
        assertEquals(0.03f, picture.nodes.first().position.x, 0.0001f)
        assertEquals(0.5f, picture.nodes.last().position.y, 0.0001f)
    }

    @Test
    fun `whole vault filters combine and clear without rereading the graph`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = filterableGraphPayload()
        scripts.whole.layouts += layoutAnswer(offset = 2, converged = true, points = points(2, 0.8f))
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)

        assertEquals(listOf("n0.md", "n1.md"), state.wholeVault?.nodes?.map { it.id })
        assertEquals(1, state.wholeVault?.drawnEdges)

        state.updateWholeVaultFilters(
            WholeVaultFilters(showAttachments = true, showTags = true, showUnresolved = true),
        )
        assertEquals(5, state.wholeVault?.drawnNodes)
        assertEquals(4, state.wholeVault?.drawnEdges)

        state.updateWholeVaultFilters(
            WholeVaultFilters(
                showAttachments = true,
                showTags = true,
                showUnresolved = true,
                showOrphans = false,
                searchQuery = "RESEARCH",
            ),
        )
        assertEquals(listOf("n0.md", "tag:research"), state.wholeVault?.nodes?.map { it.id })
        assertEquals(1, state.wholeVault?.drawnEdges)

        state.updateWholeVaultFilters(WholeVaultFilters())
        assertEquals(listOf("n0.md", "n1.md"), state.wholeVault?.nodes?.map { it.id })
        assertEquals(listOf("graph-all", "layout"), scripts.whole.commands)
    }

    @Test
    fun `a host with no whole-vault session says so instead of drawing nothing`() {
        val scripts = ScriptedEngine(wholeVaultTransport = false)
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)

        assertNull(state.wholeVault)
        assertEquals(
            "This host cannot draw the whole-vault graph: it opens no engine session for it.",
            state.wholeVaultError,
        )
    }

    @Test
    fun `a failed layout is reported and leaves the note where it was`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 2, edges = listOf(0 to 1))
        scripts.whole.failures["layout"] = EngineTransportException("the engine refused")
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.select(ALPINE)
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)

        assertNotNull(state.wholeVaultError)
        assertTrue(state.wholeVaultError!!.contains("the engine refused"), state.wholeVaultError)
        assertEquals(ALPINE.path, state.selected?.path)
        assertNotNull(state.note)
    }

    @Test
    fun `opening a note from the whole vault goes back to the document and keeps the picture`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 2, edges = listOf(0 to 1))
        scripts.whole.layouts += listOf(layoutAnswer(offset = 1, converged = true, points = points(2, 0.4f)))
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)
        state.select(ALPINE)
        awaitIdle(state)

        assertEquals(NotePaneMode.Document, state.notePaneMode)
        // The picture is cached rather than thrown away: coming back is not another engine read.
        assertNotNull(state.wholeVault)
        assertEquals(1, scripts.whole.commands.count { it == "graph-all" })
    }

    @Test
    fun `showing the whole vault again does not read it twice`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 2, edges = listOf(0 to 1))
        scripts.whole.layouts += listOf(layoutAnswer(offset = 1, converged = true, points = points(2, 0.4f)))
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)
        state.showDocument()
        state.showWholeVault()
        awaitWholeVault(state)

        assertEquals(1, scripts.whole.commands.count { it == "graph-all" })
        assertNotNull(state.wholeVault)
    }

    @Test
    fun `closing the vault while its picture is being laid out publishes nothing`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 2, edges = listOf(0 to 1))
        scripts.whole.layouts += listOf(layoutAnswer(offset = 1, converged = true, points = points(2, 0.4f)))
        val gate = CountDownLatch(1)
        scripts.whole.gates["layout"] = gate
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitTrue("the whole vault to start") { state.wholeVaultBusy }
        state.closeVault()
        gate.countDown()
        awaitTrue("the picture to be dropped") { !state.wholeVaultBusy }

        assertNull(state.wholeVault)
        assertNull(state.wholeVaultError)
    }

    @Test
    fun `a vault with notes and no relationships still draws its notes`() {
        val scripts = ScriptedEngine()
        scripts.whole.results["graph-all"] = vaultGraphPayload(notes = 3, edges = emptyList())
        scripts.whole.layouts += listOf(layoutAnswer(offset = 1, converged = true, points = points(3, 0.5f)))
        val state = state(scripts, newVaultDir())

        state.openVault()
        awaitIdle(state)
        state.showWholeVault()
        awaitWholeVault(state)

        val picture = assertNotNull(state.wholeVault)
        assertEquals(3, picture.drawnNodes)
        assertEquals(0, picture.drawnEdges)
        assertTrue(picture.kinds.isNotEmpty())
    }

    private fun state(scripts: ScriptedEngine, vault: Path): OnyxDesktopState =
        OnyxDesktopState(
            scope = scope,
            engine = object : EngineSessionFactory {
                override fun open(vault: Path): OnyxClient = OnyxClient(scripts.client)

                override fun openWholeVault(vault: Path): EngineTransport? =
                    if (scripts.wholeVaultTransport) scripts.whole else null
            },
            recent = InMemoryRecentVaultsStore(),
        ).also { it.vaultPath = vault.toString() }

    private fun awaitIdle(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.busy) {
            if (System.nanoTime() > deadline) fail("the note query stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun awaitWholeVault(state: OnyxDesktopState) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (state.wholeVaultBusy) {
            if (System.nanoTime() > deadline) fail("the whole vault stayed busy for $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("$what did not happen within $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun newVaultDir(): Path =
        Files.createTempDirectory("onyx-whole-vault").also { scratch.add(it) }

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

        /** `x, y` per note, spread along the diagonal so a fitted position is a distinguishable one. */
        fun points(count: Int, value: Float): List<Float> =
            (0 until count).flatMap { index -> listOf(value * index, value) }
    }
}

/**
 * The engine of one window, scripted: the client's own queries on one transport and the whole-vault
 * ones on another, because that is exactly how the hosts wire it.
 */
private class ScriptedEngine(wholeVaultTransport: Boolean = true) {
    val client = ScriptedWholeVaultTransport()
    val whole = ScriptedWholeVaultTransport()
    val wholeVaultTransport = wholeVaultTransport

    init {
        client.results["list"] = oneNotePayload()
        // The structure the explorer reads beside the listing; these tests do not script folders.
        client.results["tree"] = treePayload()
        client.results["show"] = buildJsonObject {
            put("id", "alpine")
            put("title", "Alpine")
            put("kind", "Note")
            put("path", "alpine.md")
            put("source", "---\ntitle: Alpine\n---\n\nCuerpo.\n")
            putJsonArray("links") {}
            putJsonArray("warnings") {}
        }
        client.results["backlinks"] = buildJsonObject {
            putJsonArray("backlinks") {}
            putJsonArray("warnings") {}
        }
    }
}

/** The `list` answer of a vault holding one note, which is all these tests read from the client. */
private fun oneNotePayload(): JsonObject = buildJsonObject {
    putJsonArray("notes") {
        addJsonObject {
            put("id", "alpine")
            put("title", "Alpine")
            put("kind", "Note")
            put("path", "alpine.md")
            putJsonArray("tags") { add("note") }
        }
    }
    putJsonArray("warnings") {}
}

/** A `graph-all` answer: [notes] notes in a chain, and the relationships [edges] names. */
private fun vaultGraphPayload(notes: Int, edges: List<Pair<Int, Int>>): JsonObject = buildJsonObject {
    putJsonArray("nodes") {
        repeat(notes) { index ->
            addJsonObject {
                put("index", index)
                put("id", "n$index.md")
                put("path", "n$index.md")
                put("title", "N$index")
                put("kind", if (index % 2 == 0) "Note" else "Project")
                put("node_type", "note")
                putJsonArray("tags") {}
            }
        }
    }
    putJsonArray("predicates") { add("LINKS") }
    putJsonArray("edges") {
        edges.forEach { (source, target) ->
            // One relationship is a triple, not an object: that is the whole point of the payload.
            add(JsonArray(listOf(JsonPrimitive(source), JsonPrimitive(target), JsonPrimitive(0))))
        }
    }
    putJsonArray("warnings") {}
}

private fun filterableGraphPayload(): JsonObject = buildJsonObject {
    putJsonArray("nodes") {
        addJsonObject {
            put("index", 0)
            put("id", "n0.md")
            put("path", "n0.md")
            put("title", "Research index")
            put("kind", "Note")
            put("node_type", "note")
            putJsonArray("tags") { add("research") }
        }
        addJsonObject {
            put("index", 1)
            put("id", "n1.md")
            put("path", "n1.md")
            put("title", "Other note")
            put("kind", "Project")
            put("node_type", "note")
            putJsonArray("tags") {}
        }
        addJsonObject {
            put("index", 2)
            put("id", "attachment:assets/photo.png")
            put("path", "assets/photo.png")
            put("title", "photo")
            put("kind", "Attachment")
            put("node_type", "attachment")
            putJsonArray("tags") {}
        }
        addJsonObject {
            put("index", 3)
            put("id", "tag:research")
            put("path", "tag:research")
            put("title", "research")
            put("kind", "Tag")
            put("node_type", "tag")
            putJsonArray("tags") { add("research") }
        }
        addJsonObject {
            put("index", 4)
            put("id", "unresolved:missing")
            put("path", "unresolved:missing")
            put("title", "Missing")
            put("kind", "Unresolved")
            put("node_type", "unresolved")
            putJsonArray("tags") {}
        }
    }
    putJsonArray("predicates") {
        add("LINKS")
        add("TAG")
    }
    putJsonArray("edges") {
        add(JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(1), JsonPrimitive(0))))
        add(JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(2), JsonPrimitive(0))))
        add(JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(3), JsonPrimitive(1))))
        add(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(4), JsonPrimitive(0))))
    }
    putJsonArray("warnings") {}
}

/** One `layout` answer: where every note is, and how far the simulation got. */
private fun layoutAnswer(offset: Int, converged: Boolean, points: List<Float>): JsonObject = buildJsonObject {
    putJsonArray("points") { points.forEach { add(it) } }
    put("nodes", points.size / 2)
    put("offset", offset)
    put("converged", converged)
    put("tolerance", 0.001f)
    put("movement", 0.0005f)
    put("seed", 1L)
    put("millis", 3L)
}

/** A transport that answers with whatever the test scripted, and counts what it was asked. */
private class ScriptedWholeVaultTransport : EngineTransport {
    val results = mutableMapOf<String, JsonObject>()
    val layouts = mutableListOf<JsonObject>()
    val layoutRequests = mutableListOf<JsonObject>()
    val failures = mutableMapOf<String, EngineException>()
    val gates = mutableMapOf<String, CountDownLatch>()
    val commands = mutableListOf<String>()
    var closeCount = 0

    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val command = request.getValue("cmd").jsonPrimitive.content
        val id = request.getValue("id")
        commands += command

        gates.remove(command)?.await(10, TimeUnit.SECONDS)
        failures[command]?.let { throw it }
        val result = when (command) {
            "layout" -> {
                layoutRequests += request
                layouts.removeFirstOrNull() ?: error("no scripted layout left for $command")
            }

            else -> results[command] ?: error("no scripted result for $command")
        }
        return buildJsonObject {
            put("id", id)
            put("ok", true)
            put("result", result)
        }.toString()
    }

    override fun close() {
        closeCount++
    }
}
