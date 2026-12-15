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
 * The five vault-structure commands against a real `onyx serve` process and a real vault.
 *
 * The hierarchy the explorer draws is only right if the disk agrees: `tree` must list folders that
 * hold no note, `new-note` must create the folders its path names, `move` must keep the moved
 * bytes and rewrite the links that pointed here, and a refused move must leave everything where it
 * was. `trash` is not driven here on purpose: it hands the file to the OS trash, which is the
 * user's own bin, so its contract stays with the engine's own tests and the scripted state tests.
 */
class VaultStructureEndToEndJvmTest {
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun removeScratch() {
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `tree, new-note and new-folder build the hierarchy the explorer draws`() {
        val vault = Files.createTempDirectory("onyx-structure").also { scratch.add(it) }

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                assertEquals(emptyList(), client.tree().entries, "an empty vault is a valid vault")

                val note = client.newNote("projects/ideas/plan.md")
                assertEquals("projects/ideas/plan.md", note.path)
                assertEquals("plan", note.title)
                assertEquals("", note.source, "the engine invents nothing: the file is empty")
                assertTrue(Files.isRegularFile(vault.resolve("projects/ideas/plan.md")))

                client.newFolder("projects/archive")
                val entries = client.tree().entries
                assertEquals(
                    listOf(
                        TreeEntry("folder", "projects"),
                        TreeEntry("folder", "projects/archive"),
                        TreeEntry("folder", "projects/ideas"),
                        TreeEntry("note", "projects/ideas/plan.md"),
                    ),
                    entries,
                    "an empty folder is part of the structure: it is a place to create a note",
                )

                // A path a file already occupies is refused, and nothing is overwritten.
                val refused = assertFailsWith<EngineRequestException> {
                    client.newNote("projects/ideas/plan.md")
                }
                assertTrue(refused.engineMessage.contains("already"), refused.engineMessage)
            }
        }
    }

    @Test
    fun `tree includes local media attachments in the vault root`() {
        val vault = Files.createTempDirectory("onyx-media-tree").also { scratch.add(it) }
        val audioDirectory = Files.createDirectories(vault.resolve("Audio"))
        Files.write(audioDirectory.resolve("voice.wav"), byteArrayOf(1, 2, 3, 4))
        Files.writeString(vault.resolve("AudioSmoke.md"), "![[Audio/voice.wav]]\n")

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                val entries = client.tree().entries

                assertTrue(TreeEntry(kind = "file", path = "Audio/voice.wav") in entries)
            }
        }
    }

    @Test
    fun `moving a note keeps its bytes and rewrites the links that pointed here`() {
        val vault = Files.createTempDirectory("onyx-structure-move").also { scratch.add(it) }
        val note = vault.resolve("plan.md")
        Files.writeString(note, FRONTMATTER + "\nBody text.\n")
        val other = vault.resolve("other.md")
        Files.writeString(other, OTHER)

        ProcessEngineTransport.launch(locateOnyxBinary(), vault).use { transport ->
            OnyxClient(transport).use { client ->
                val moved = client.move("plan.md", "projects/plan.md")

                assertEquals("projects/plan.md", moved.path)
                assertEquals("plan.md", moved.previousPath)
                assertEquals(1, moved.linksUpdated, "the one note that linked here, by its path")
                assertEquals(listOf("other.md"), moved.updatedPaths)
                assertFalse(Files.exists(note), "the old path is gone")

                // The bytes of the moved file are the bytes it had, frontmatter included.
                assertEquals(
                    FRONTMATTER + "\nBody text.\n",
                    Files.readString(vault.resolve("projects/plan.md")),
                )
                // The note that linked here names the new path, and nothing else changed.
                assertEquals(OTHER_MOVED, Files.readString(other))

                // A destination that is already occupied is refused, and the source stays put.
                val refused = assertFailsWith<EngineRequestException> {
                    client.move("other.md", "projects/plan.md")
                }
                assertTrue(refused.engineMessage.contains("already exists"), refused.engineMessage)
                assertTrue(Files.exists(vault.resolve("other.md")))
            }
        }
    }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { File(it.toString()).delete() }
        }
    }

    private companion object {
        val FRONTMATTER = """
            ---
            id: plan
            title: Plan
            type: Note
            status: active
            ---
        """.trimIndent()

        val OTHER = """
            ---
            id: other
            title: Other
            ---

            Links [[plan.md]].
        """.trimIndent() + "\n"

        val OTHER_MOVED = """
            ---
            id: other
            title: Other
            ---

            Links [[projects/plan.md]].
        """.trimIndent() + "\n"
    }
}
