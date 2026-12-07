package com.dallay.onyx.recents

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The launcher's recent-vaults rules, pinned once for every host.
 *
 * These were the desktop window's rules in `sharedUI`, which iOS cannot link. They live here now so
 * the desktop, Android and the iOS launcher all apply the same ordering, deduplication, cap, label
 * and availability instead of three copies that drift apart. Nothing in this file touches Compose or
 * a UI framework: it is only the list, the file it is stored in, and what a folder's state means.
 */
class RecentVaultsJvmTest {
    // MARK: - Ordering

    @Test
    fun `the vault that just opened is the most recent one`() {
        val opened = recentVaultsAfterOpening(
            entries = listOf(RecentVault("/vaults/older"), RecentVault("/vaults/newest")),
            opened = RecentVault("/vaults/fresh"),
            cap = MAX_RECENT_VAULTS,
        )

        assertEquals(
            listOf("/vaults/fresh", "/vaults/older", "/vaults/newest"),
            opened.map { it.path },
        )
    }

    @Test
    fun `opening a vault already in the list moves it to the front`() {
        val reordered = recentVaultsAfterOpening(
            entries = listOf(RecentVault("/vaults/a"), RecentVault("/vaults/b")),
            opened = RecentVault("/vaults/b"),
            cap = MAX_RECENT_VAULTS,
        )

        assertEquals(listOf("/vaults/b", "/vaults/a"), reordered.map { it.path })
    }

    // MARK: - Deduplication

    @Test
    fun `a non-normalised path is the same vault and is not listed twice`() {
        val deduplicated = recentVaultsAfterOpening(
            entries = listOf(RecentVault("/vaults/./notes/")),
            opened = RecentVault("/vaults/notes"),
            cap = MAX_RECENT_VAULTS,
        )

        assertEquals(listOf("/vaults/./notes/"), deduplicated.map { it.path })
    }

    @Test
    fun `a path that climbs out and back in names the vault it resolves to`() {
        val deduplicated = recentVaultsAfterOpening(
            entries = listOf(RecentVault("/vaults/work")),
            opened = RecentVault("/vaults/other/../work"),
            cap = MAX_RECENT_VAULTS,
        )

        assertEquals(listOf("/vaults/work"), deduplicated.map { it.path })
    }

    @Test
    fun `a stored file that lists one vault twice is read as one entry`() {
        val decoded = decodeRecentVaults(
            """
            |#Onyx recent vaults, most recent first.
            |vault.1=/vaults/work
            |vault.2=/vaults/work/
            |vault.3=/vaults/journal
            |""".trimMargin(),
        )

        assertEquals(listOf("/vaults/work", "/vaults/journal"), decoded.map { it.path })
    }

    // MARK: - The cap

    @Test
    fun `the oldest entries fall off past the cap`() {
        val full = (1..MAX_RECENT_VAULTS).map { RecentVault("/vaults/$it") }

        val capped = recentVaultsAfterOpening(full, RecentVault("/vaults/fresh"), MAX_RECENT_VAULTS)

        assertEquals(MAX_RECENT_VAULTS, capped.size)
        assertEquals("/vaults/fresh", capped.first().path)
        assertEquals("/vaults/${MAX_RECENT_VAULTS - 1}", capped.last().path)
        assertFalse(capped.any { it.path == "/vaults/$MAX_RECENT_VAULTS" })
    }

    @Test
    fun `a stored file longer than the cap is read back to the cap`() {
        val entries = (1..MAX_RECENT_VAULTS + 3).joinToString("\n") { index -> "vault.$index=/vaults/$index" }

        val decoded = decodeRecentVaults(entries)

        assertEquals(MAX_RECENT_VAULTS, decoded.size)
        assertEquals("/vaults/1", decoded.first().path)
    }

    // MARK: - The label

    @Test
    fun `a blank display name falls back to the folder name`() {
        val entry = RecentVault("/Users/ada/Documents/Journal", displayName = "   ")

        assertEquals("Journal", entry.folderName)
        assertEquals("Journal", entry.name)
        assertFalse(entry.hasCustomName)
    }

    @Test
    fun `a name the user chose wins over the folder name`() {
        val entry = RecentVault("/Users/ada/Documents/Journal", displayName = " Deep Work ")

        assertEquals("Journal", entry.folderName)
        assertEquals("Deep Work", entry.name)
        assertTrue(entry.hasCustomName)
    }

    @Test
    fun `renaming a recent vault with nothing drops the override`() {
        val entries = listOf(RecentVault("/vaults/journal", displayName = "Deep Work"))

        val renamed = recentVaultsAfterRenaming(entries, "/vaults/journal", "")

        assertEquals("journal", renamed.single().name)
        assertFalse(renamed.single().hasCustomName)
    }

    @Test
    fun `the folder name is read from either separator and from a root`() {
        assertEquals("notes", RecentVault("/vaults/notes/").folderName)
        assertEquals("notes", RecentVault("C:\\vaults\\notes").folderName)
        assertEquals("/", RecentVault("/").folderName)
    }

    // MARK: - Availability

    @Test
    fun `a missing directory is reported as unavailable`() {
        val vault = Files.createTempDirectory("onyx-recent-vaults")
        try {
            assertEquals(RecentVaultAvailability.Available, availabilityOf(vault))
            Files.delete(vault)
            assertEquals(RecentVaultAvailability.Missing, availabilityOf(vault))
        } finally {
            Files.deleteIfExists(vault)
        }
    }

    @Test
    fun `a path that is a file is missing, not unreadable`() {
        val file = Files.createTempFile("onyx-recent-vaults", ".md")
        try {
            assertEquals(RecentVaultAvailability.Missing, availabilityOf(file))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `a folder that exists but cannot be listed is unreadable`() {
        assertEquals(
            RecentVaultAvailability.Unreadable,
            recentVaultAvailability(exists = true, isDirectory = true, isListable = false),
        )
    }

    // MARK: - The stored file

    @Test
    fun `a file the desktop wrote is read with its names and escapes`() {
        val decoded = decodeRecentVaults(
            """
            |#Onyx recent vaults, most recent first.
            |#Mon Feb 03 12:00:00 CET 2025
            |vault.1=/Users/ada/Documents/Reisen nach K\u00f6ln
            |name.1=Reisen
            |vault.2=/Users/ada/Vaults/Work
            |""".trimMargin(),
        )

        assertEquals(
            listOf("/Users/ada/Documents/Reisen nach Köln", "/Users/ada/Vaults/Work"),
            decoded.map { it.path },
        )
        assertEquals(listOf("Reisen", "Work"), decoded.map { it.name })
    }

    @Test
    fun `what is written reads back as what was written`() {
        val entries = listOf(
            RecentVault("/Users/ada/Documents/Reisen nach Köln", displayName = "Reisen"),
            RecentVault("/Users/ada/Vaults/Work"),
        )

        val text = encodeRecentVaults(entries)

        assertTrue(text.startsWith("#"), "the file keeps its comment header")
        // Non-ASCII is escaped, exactly as `java.util.Properties.store` writes it, so a file this
        // writes is one the desktop's own reader loads.
        assertTrue(
            text.lines().contains("vault.1=/Users/ada/Documents/Reisen nach K\\u00f6ln"),
            "the path is escaped as a properties file escapes it: $text",
        )
        assertTrue(text.lines().contains("name.1=Reisen"))
        // A properties file the JVM writes is Latin-1, so nothing outside ASCII may appear in it.
        assertTrue(text.all { it.code in 0x20..0x7E || it == '\n' }, "the file stays ASCII: $text")
        assertEquals(entries, decodeRecentVaults(text))
    }

    @Test
    fun `a file that is not a recent-vaults list is an empty list`() {
        assertEquals(emptyList(), decodeRecentVaults(""))
        assertEquals(emptyList(), decodeRecentVaults("#nothing here\nother.key=value\n"))
    }

    // MARK: - Helpers

    /**
     * The state of [vault] the way a JVM host observes it: present, a folder, and listable by this
     * user. Opening the folder is the honest test — the read bit alone does not tell whether an ACL
     * will refuse the listing the engine is about to do.
     */
    private fun availabilityOf(vault: Path): RecentVaultAvailability = recentVaultAvailability(
        exists = Files.exists(vault),
        isDirectory = Files.isDirectory(vault),
        isListable = Files.isReadable(vault) && runCatching {
            Files.newDirectoryStream(vault).use { }
        }.isSuccess,
    )
}
