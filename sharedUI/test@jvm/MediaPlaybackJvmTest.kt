package com.dallay.onyx

import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaPlaybackJvmTest {
    @Test
    fun `media playback resolves only regular files inside the vault`() {
        val vault = Files.createTempDirectory("onyx-media-vault-")
        val outside = Files.createTempFile("onyx-outside-media-", ".wav")
        try {
            val audioDirectory = Files.createDirectories(vault.resolve("Audio"))
            val audio = Files.write(audioDirectory.resolve("voice.wav"), byteArrayOf(0))
            Files.createSymbolicLink(vault.resolve("escape.wav"), outside)

            assertEquals(audio.toRealPath(), resolveVaultMediaPath(vault, "Audio/voice.wav"))
            assertNull(resolveVaultMediaPath(vault, "../${outside.fileName}"))
            assertNull(resolveVaultMediaPath(vault, "escape.wav"))
            assertNull(resolveVaultMediaPath(vault, "Audio"))
            assertNull(resolveVaultMediaPath(vault, "missing.wav"))
        } finally {
            deleteCreatedTree(vault)
            Files.deleteIfExists(outside)
        }
    }

    private fun deleteCreatedTree(root: Path) {
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { path -> Files.deleteIfExists(path) }
        }
    }
}