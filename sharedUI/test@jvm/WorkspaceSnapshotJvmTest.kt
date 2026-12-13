package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkspaceSnapshotJvmTest {
    @Test
    fun `restored workspace drops stale tabs and normalizes its active state`() {
        val notes = listOf(
            NoteRef(title = "Alpha", kind = "Note", path = "alpha.md", tags = listOf("blue")),
            NoteRef(title = "Beta", kind = "Note", path = "beta.md"),
        )
        val saved = WorkspaceSnapshot(
            tabs = listOf("alpha.md", "missing.md", "alpha.md"),
            selectedPath = "missing.md",
            paneMode = "NotAView",
            selectedTag = "missing-tag",
            starredOnly = true,
        )

        val restored = normalizeWorkspace(saved, notes)

        assertEquals(listOf("alpha.md"), restored.tabs)
        assertEquals("alpha.md", restored.selectedPath)
        assertEquals("Document", restored.paneMode)
        assertNull(restored.selectedTag)
        assertEquals(true, restored.starredOnly)
    }

    @Test
    fun `restored selection becomes an open tab when its tab entry is missing`() {
        val notes = listOf(NoteRef(title = "Alpha", kind = "Note", path = "alpha.md"))
        val saved = WorkspaceSnapshot(
            tabs = emptyList(),
            selectedPath = "alpha.md",
            paneMode = "Graph",
            selectedTag = null,
            starredOnly = false,
        )

        val restored = normalizeWorkspace(saved, notes)

        assertEquals(listOf("alpha.md"), restored.tabs)
        assertEquals("alpha.md", restored.selectedPath)
        assertEquals("Graph", restored.paneMode)
    }

    @Test
    fun `workspace snapshot round trips per vault and missing snapshots stay absent`() {
        val vault = Files.createTempDirectory("onyx-workspace")
        try {
            assertNull(WorkspaceStore.load(vault))
            val snapshot = WorkspaceSnapshot(
                tabs = listOf("alpha.md", "beta.md"),
                selectedPath = "beta.md",
                paneMode = "Graph",
                selectedTag = "blue",
                starredOnly = true,
            )

            WorkspaceStore.save(vault, snapshot)

            assertEquals(snapshot, WorkspaceStore.load(vault))
        } finally {
            vault.toFile().deleteRecursively()
        }
    }

    @Test
    fun `workspace store refuses a symlinked config directory`() {
        val vault = Files.createTempDirectory("onyx-workspace-vault")
        val external = Files.createTempDirectory("onyx-workspace-external")
        try {
            Files.createSymbolicLink(vault.resolve(".onyx"), external)
            assertFailsWith<IOException> {
                WorkspaceStore.save(
                    vault,
                    WorkspaceSnapshot(
                        tabs = emptyList(),
                        selectedPath = null,
                        paneMode = "Document",
                        selectedTag = null,
                        starredOnly = false,
                    ),
                )
            }
            assertTrue(external.toFile().listFiles().orEmpty().isEmpty())
        } finally {
            vault.toFile().deleteRecursively()
            external.toFile().deleteRecursively()
        }
    }
}