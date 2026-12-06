package com.dallay.onyx.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProcessEngineTransportJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `a real serve process answers check, list, show, graph and backlinks`() {
        val binary = locateOnyxBinary()
        val vault = newVault()

        ProcessEngineTransport.launch(binary, vault).use { transport ->
            OnyxClient(transport).use { client ->
                val check = client.check()
                assertEquals(2, check.notes)
                assertEquals(2, check.relationships)
                assertEquals(emptyList(), check.warnings)

                val notes = client.list().notes
                assertEquals(listOf("a.md", "b.md"), notes.map { it.path })
                assertEquals(listOf("a", "b"), notes.mapNotNull { it.id })
                assertEquals(listOf("draft"), notes.first().tags)

                val show = client.show("Alpine")
                assertEquals(NoteRef("a", "Alpine", "Note", "a.md", listOf("draft")), show.note)
                assertTrue(show.source.contains("[[Boreal]]"), show.source)
                assertEquals(listOf("Boreal"), show.links)

                val backlinks = client.backlinks("Boreal")
                assertEquals(1, backlinks.backlinks.size)
                val backlink = backlinks.backlinks.single()
                assertEquals("Alpine", backlink.source.title)
                assertEquals("LINKS", backlink.predicate)

                val graph = client.graph("Alpine", direction = EdgeDirection.Outgoing, predicate = "links")
                val edge = graph.edges.single()
                assertEquals("Alpine", edge.source.title)
                assertEquals("LINKS", edge.predicate)
                assertEquals("Boreal", edge.target.title)

                assertEquals(listOf("Alpine"), client.search("kimberlite").notes.map { it.title })
            }
        }
    }

    @Test
    fun `an unknown note surfaces as a request error without ending the session`() {
        val binary = locateOnyxBinary()
        val vault = newVault()

        ProcessEngineTransport.launch(binary, vault).use { transport ->
            OnyxClient(transport).use { client ->
                val error = assertFailsWith<EngineRequestException> { client.show("Missing") }

                assertTrue(error.engineMessage.contains("Note not found"), error.engineMessage)
                assertEquals("show", error.command)
                assertEquals(2, client.check().notes)
            }
        }
    }

    @Test
    fun `a process that dies before answering is a typed transport error`() {
        // Read one request line and exit without writing an answer: the client must not hang
        // and must not return a null or empty response.
        val transport = ProcessEngineTransport.start(listOf("/bin/sh", "-c", "read line; exit 5"))
        val client = OnyxClient(transport)

        val error = assertFailsWith<EngineTransportException> { client.check() }

        assertTrue(error.message!!.contains("without answering"), error.message)
        assertTrue(error.message!!.contains("exit code 5"), error.message)
        client.close()
    }

    @Test
    fun `closing twice is harmless and stops the process`() {
        val binary = locateOnyxBinary()
        val vault = newVault()
        val transport = ProcessEngineTransport.launch(binary, vault)
        val client = OnyxClient(transport)
        assertEquals(2, client.check().notes)
        assertTrue(transport.running)

        client.close()
        client.close()
        transport.close()

        assertFalse(transport.running)
        assertTrue(assertFailsWith<EngineTransportException> { client.check() }.message!!.contains("closed"))
    }

    @Test
    fun `the binary is taken from ONYX_BIN when it points at an executable`() {
        val scratchDir = newScratchDir()
        val binary = scratchDir.resolve("onyx")
        writeExecutable(binary, "#!/bin/sh\nexit 0\n")

        assertEquals(
            binary,
            locateOnyxBinary(env = mapOf(ONYX_BIN to binary.toString()), startDir = scratchDir),
        )
    }

    @Test
    fun `the binary is found by walking up to the engine build directories`() {
        val scratchDir = newScratchDir()
        val debug = scratchDir.resolve("engine/target/debug/onyx")
        Files.createDirectories(debug.parent)
        writeExecutable(debug, "#!/bin/sh\nexit 0\n")
        val nested = Files.createDirectories(scratchDir.resolve("shared/test@jvm"))

        assertEquals(debug, locateOnyxBinary(env = emptyMap(), startDir = nested))

        val release = scratchDir.resolve("engine/target/release/onyx")
        Files.createDirectories(release.parent)
        writeExecutable(release, "#!/bin/sh\nexit 0\n")

        assertEquals(release, locateOnyxBinary(env = emptyMap(), startDir = nested))
    }

    @Test
    fun `a missing binary fails with an actionable message instead of skipping`() {
        val scratchDir = newScratchDir()

        val error = assertFailsWith<EngineTransportException> {
            locateOnyxBinary(env = emptyMap(), startDir = scratchDir)
        }

        val message = error.message.orEmpty()
        assertTrue(message.contains("no onyx binary found"), message)
        assertTrue(message.contains(ONYX_BIN), message)
        assertTrue(message.contains("engine/target/release/onyx"), message)
        assertTrue(message.contains("cargo build --release --locked"), message)
    }

    @Test
    fun `a stale ONYX_BIN is reported with the directories that were tried`() {
        val scratchDir = newScratchDir()

        val error = assertFailsWith<EngineTransportException> {
            locateOnyxBinary(env = mapOf(ONYX_BIN to "/nowhere/onyx"), startDir = scratchDir)
        }

        assertTrue(error.message!!.contains("/nowhere/onyx"), error.message)
        assertTrue(error.message!!.contains("engine/target/debug/onyx"), error.message)
    }

    @Test
    fun `a binary that cannot start is a typed transport error`() {
        val missing = newScratchDir().resolve("not-a-binary")

        val error = assertFailsWith<EngineTransportException> {
            ProcessEngineTransport.start(listOf(missing.toString(), "serve"))
        }

        assertTrue(error.message!!.contains("could not start"), error.message)
        assertTrue(error.message!!.contains("cargo build --release --locked"), error.message)
    }

    private fun newScratchDir(): Path {
        val directory = Files.createTempDirectory("onyx-client-test")
        scratch.add(directory)
        return directory
    }

    /** A vault with two notes that link to each other with a body wikilink. */
    private fun newVault(): Path {
        val vault = newScratchDir()
        // The vault root is the notes root by default, so the fixture lives at the root.
        val notes = Files.createDirectories(vault)
        Files.writeString(
            notes.resolve("a.md"),
            """
            ---
            id: a
            title: Alpine
            type: Note
            tags: [draft]
            ---

            See [[Boreal]].

            Kimberlite is the marker.
            """.trimIndent() + "\n",
        )
        Files.writeString(
            notes.resolve("b.md"),
            """
            ---
            id: b
            title: Boreal
            type: Project
            ---

            Back to [[Alpine]].
            """.trimIndent() + "\n",
        )
        return vault
    }

    private fun writeExecutable(path: Path, content: String) {
        Files.writeString(path, content)
        assertTrue(path.toFile().setExecutable(true), "could not mark ${path.fileName} executable")
    }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(Comparator.reverseOrder()).forEach { File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }
}
