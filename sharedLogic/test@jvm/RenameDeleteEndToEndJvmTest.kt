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
 * The policy only holds if the disk agrees: a rename must move the file, change one frontmatter
 * value, rewrite the notes that linked here, and keep every other byte; a delete must leave the
 * note's bytes in the vault's trash rather than anywhere else.
 */
class RenameDeleteEndToEndJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `renaming moves the file, rewrites the links here, and deleting trashes it`() {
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
                assertEquals("alpine-ridge.md", renamed.path, "the file is named after the title")
                assertEquals("a1.md", renamed.previousPath)
                assertEquals(1, renamed.rewritten, "the one note that linked here")
                assertEquals(listOf("other.md"), renamed.rewrittenPaths)
                assertEquals(0, renamed.brokenLinks, "every reference was rewritten")
                // Only the title line moved: the id, the type, the status and the body are kept.
                val renamedFile = vault.resolve("alpine-ridge.md")
                assertFalse(Files.exists(note), "the old file is gone")
                val onDisk = Files.readString(renamedFile)
                assertEquals(FRONTMATTER_RENAMED + "\nBody text.\n", onDisk)
                assertTrue(onDisk.contains("status: active"), onDisk)
                // The note that linked here names the new file now, and nothing else changed.
                assertEquals(OTHER_RENAMED, Files.readString(other))
                assertEquals("Alpine ridge", client.show("Alpine ridge").title)

                val deleted = client.delete("Alpine ridge")

                assertEquals("alpine-ridge.md", deleted.path)
                assertTrue(deleted.trashed.startsWith(".trash/"), deleted.trashed)
                assertTrue(deleted.trashed.endsWith("-alpine-ridge.md"), deleted.trashed)
                assertFalse(Files.exists(renamedFile), "the note left the notes root")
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

    @Test
    fun `a created note is named after its title and the second one is numbered`() {
        val vault = Files.createTempDirectory("onyx-create-names").also { scratch.add(it) }
        Files.createDirectories(vault.resolve("notes"))

        ProcessEngineTransport.start(
            listOf(locateOnyxBinary().toString(), "-w", vault.toString(), "--notes-root", "notes", "serve"),
        ).use { transport ->
            OnyxClient(transport).use { client ->
                val first = client.create("Kotlin JVM")
                assertEquals("kotlin-jvm.md", first.path, "the file is named after the title")
                assertEquals("Kotlin JVM", first.title)
                assertTrue(Files.exists(vault.resolve("notes/kotlin-jvm.md")))

                // The title is taken, so the next file is numbered instead of replacing the first.
                val second = client.create("Kotlin JVM")
                assertEquals("kotlin-jvm-2.md", second.path)
                assertEquals("Kotlin JVM", second.title)
                assertEquals(
                    listOf("kotlin-jvm-2.md", "kotlin-jvm.md"),
                    client.list().notes.map { it.path }.sorted(),
                )
                assertTrue(
                    Files.readString(vault.resolve("notes/kotlin-jvm.md")).contains("title: Kotlin JVM"),
                    "the first note is still there",
                )

                // A title with nothing a file name can be made of is refused, and writes nothing.
                val failure = assertFailsWith<EngineRequestException> { client.create("!!!") }
                assertTrue(failure.engineMessage.contains("letter or a number"), failure.engineMessage)
                assertEquals(2, client.list().notes.size)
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

        val OTHER_RENAMED = """
            ---
            id: other
            title: Other
            ---

            Links [[alpine-ridge]].
        """.trimIndent() + "\n"
    }
}
