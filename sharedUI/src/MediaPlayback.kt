package com.dallay.onyx

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Resolves a vault-relative media path to a regular file whose real path remains inside the vault. */
internal fun resolveVaultMediaPath(vaultRoot: Path, relativePath: String): Path? {
    return try {
        val root = vaultRoot.toRealPath()
        val candidate = root.resolve(relativePath).normalize()
        if (!candidate.startsWith(root)) return null

        val media = candidate.toRealPath()
        media.takeIf { it.startsWith(root) && Files.isRegularFile(it) }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    } catch (_: SecurityException) {
        null
    }
}