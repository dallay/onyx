package com.dallay.onyx

import java.nio.file.Files
import java.nio.file.Path

/** Returns a regular attachment only when its real path is inside an Android FileProvider root. */
fun resolveAndroidAttachmentForProvider(path: Path, filesDir: Path): Path? {
    val realFilesDir = runCatching { filesDir.toRealPath() }.getOrNull() ?: return null
    val realFile = runCatching { path.toRealPath() }.getOrNull() ?: return null
    if (!Files.isRegularFile(realFile)) return null

    val roots = listOf("vault", "selected-vaults").mapNotNull { name ->
        val root = runCatching { realFilesDir.resolve(name).toRealPath() }.getOrNull() ?: return@mapNotNull null
        root.takeIf { it.parent == realFilesDir && Files.isDirectory(it) }
    }
    return realFile.takeIf { file -> roots.any(file::startsWith) }
}