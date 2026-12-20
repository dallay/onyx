package com.dallay.onyx

import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidAttachmentPathJvmTest {
    @Test
    fun `provider path allows bundled and selected vault files only`() {
        val filesDir = Files.createTempDirectory("onyx-android-files")
        try {
            val bundledFile = filesDir.resolve("vault/cover.pdf")
            val selectedVault = filesDir.resolve("selected-vaults/Research")
            val selectedFile = selectedVault.resolve("Attachments/cover.pdf")
            val outsideFile = filesDir.resolve("outside/secret.pdf")
            Files.createDirectories(bundledFile.parent)
            Files.createDirectories(selectedFile.parent)
            Files.createDirectories(outsideFile.parent)
            Files.writeString(bundledFile, "bundled")
            Files.writeString(selectedFile, "selected")
            Files.writeString(outsideFile, "outside")

            assertEquals(bundledFile.toRealPath(), resolveAndroidAttachmentForProvider(bundledFile, filesDir))
            assertEquals(selectedFile.toRealPath(), resolveAndroidAttachmentForProvider(selectedFile, filesDir))
            assertNull(resolveAndroidAttachmentForProvider(outsideFile, filesDir))
            assertNull(resolveAndroidAttachmentForProvider(selectedVault, filesDir))

            val escapingLink = selectedVault.resolve("Attachments/escape.pdf")
            Files.createSymbolicLink(escapingLink, outsideFile)
            assertNull(resolveAndroidAttachmentForProvider(escapingLink, filesDir))
        } finally {
            deleteRecursively(filesDir)
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }
}