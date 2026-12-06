package com.dallay.onyx.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * S5, end to end: a note rewritten on disk is served fresh by the `serve` process that is already
 * open, without restarting it.
 *
 * The rewrite changes both the text and the length of the file, which is the pair the engine uses
 * to decide whether a cached note is stale. This is the test that proves the revalidation the
 * refresh action depends on is observable from the client.
 */
class ExternalEditJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `a note rewritten on disk is visible from the same serve process`() {
        val vault = Files.createTempDirectory("onyx-external-edit").also { scratch.add(it) }
        val note = vault.resolve("alpine.md")
        Files.writeString(note, FRONTMATTER + "\nThe original body.\n")
        val originalLength = Files.size(note)

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                val before = client.show("Alpine")
                assertEquals(FRONTMATTER + "\nThe original body.\n", before.source)
                assertEquals(listOf("Alpine"), client.list().notes.map { it.title })

                Files.writeString(
                    note,
                    FRONTMATTER + "\nA rewritten body, written outside the app and longer than the first.\n",
                )
                assertNotEquals(originalLength, Files.size(note))

                val after = client.show("Alpine")

                assertEquals(
                    FRONTMATTER + "\nA rewritten body, written outside the app and longer than the first.\n",
                    after.source,
                )
                assertFalse(after.source.contains("The original body."), after.source)
                assertEquals(before.note, after.note)
                assertTrue(transport.running, "the serve process must stay alive across the edit")

                val links = client.backlinks("Alpine")
                assertEquals(emptyList(), links.backlinks)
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
