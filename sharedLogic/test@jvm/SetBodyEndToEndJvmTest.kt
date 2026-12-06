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

/**
 * `set-body` against a real `onyx serve` process and a real file.
 *
 * This is the test the whole feature rests on: the frontmatter is not the client's business, so the
 * only proof that an edit keeps it is the file on disk, read back after the save.
 */
class SetBodyEndToEndJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `saving a body keeps the frontmatter byte for byte and lands the new body on disk`() {
        val vault = Files.createTempDirectory("onyx-set-body").also { scratch.add(it) }
        val note = vault.resolve("alpine.md")
        val original = FRONTMATTER + "\nThe original body.\n"
        Files.writeString(note, original)

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                val before = client.show("Alpine")
                assertEquals(original, before.source)

                val newBody = "A brand new body.\n\nWith a second paragraph that links to [[Boreal]].\n"
                val saved = client.setBody("Alpine", newBody)

                // The answer is the file as it now reads, so nothing has to be guessed after a save.
                assertEquals(FRONTMATTER + "\n" + newBody, saved.source)
                assertEquals(listOf("Boreal"), saved.links)
                assertEquals(before.note, saved.note)

                val onDisk = Files.readString(note)
                assertEquals(FRONTMATTER + "\n" + newBody, onDisk)
                assertTrue(onDisk.startsWith(FRONTMATTER + "\n"), onDisk)
                assertFalse(onDisk.contains("The original body."), onDisk)

                // A rejected write reports the engine's message and never touches the file.
                val rejected = assertFailsWith<EngineRequestException> {
                    client.setBody("Missing", "This must go nowhere.\n")
                }
                assertEquals("Note not found: \"Missing\"", rejected.engineMessage)
                assertEquals(FRONTMATTER + "\n" + newBody, Files.readString(note))

                // The session survives both writes: the fresh body is what `show` reports.
                assertEquals(FRONTMATTER + "\n" + newBody, client.show("Alpine").source)
                assertTrue(transport.running, "the serve process must stay alive across a save")
            }
        }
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

    private companion object {
        val FRONTMATTER = """
            ---
            id: alpine
            title: Alpine
            type: Note
            ---
        """.trimIndent()
    }
}
