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
 * `rename` and `delete` against a real `onyx serve` process and real files.
 *
 * The policy only holds if the disk agrees: a rename must change one frontmatter value and keep the
 * rest of the file, and a delete must leave the note's bytes in the vault's trash rather than
 * anywhere else.
 */
class RenameDeleteEndToEndJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `renaming changes the title and deleting moves the note into the vault trash`() {
        val vault = Files.createTempDirectory("onyx-rename-delete").also { scratch.add(it) }
        val note = vault.resolve("a1.md")
        Files.writeString(note, FRONTMATTER + "\nBody text.\n")
        val other = vault.resolve("other.md")
        Files.writeString(other, OTHER)

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                val renamed = client.rename("Alpine", "Alpine ridge")

                assertEquals("Alpine ridge", renamed.title)
                assertEquals("alpine", renamed.id, "the id is not rewritten")
                assertEquals("a1.md", renamed.path, "the file name is not rewritten")
                assertEquals(1, renamed.brokenLinks, "Other links to the old title")
                // Only the title line moved: the id, the type, the status and the body are kept.
                val onDisk = Files.readString(note)
                assertEquals(FRONTMATTER_RENAMED + "\nBody text.\n", onDisk)
                assertTrue(onDisk.contains("status: active"), onDisk)
                // The note that links to the renamed one is never rewritten.
                assertEquals(OTHER, Files.readString(other))
                assertEquals("Alpine ridge", client.show("Alpine ridge").title)

                val deleted = client.delete("Alpine ridge")

                assertEquals("a1.md", deleted.path)
                assertTrue(deleted.trashed.startsWith(".trash/"), deleted.trashed)
                assertTrue(deleted.trashed.endsWith("-a1.md"), deleted.trashed)
                assertFalse(Files.exists(note), "the note left the notes root")
                // The bytes are untouched, in a dot-directory the indexer never reads.
                val trashed = vault.resolve(deleted.trashed)
                assertEquals(FRONTMATTER_RENAMED + "\nBody text.\n", Files.readString(trashed))
                assertEquals(
                    listOf("other.md"),
                    client.list().notes.map { it.path },
                    "a trashed note is not listed",
                )
                assertTrue(client.search("Body text").notes.isEmpty(), "and it is not searchable")

                // Deleting a note that is already gone is refused and the trashed copy stays.
                val refused = assertFailsWith<EngineRequestException> { client.delete("Alpine ridge") }
                assertEquals("Note not found: \"Alpine ridge\"", refused.engineMessage)
                assertTrue(Files.exists(trashed))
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
            status: active
            ---
        """.trimIndent()

        val FRONTMATTER_RENAMED = """
            ---
            id: alpine
            title: Alpine ridge
            type: Note
            status: active
            ---
        """.trimIndent()

        val OTHER = """
            ---
            id: other
            title: Other
            ---

            Links [[Alpine]].
        """.trimIndent() + "\n"
    }
}
