package com.dallay.onyx

/** The updated editor text and caret after inserting an audio attachment link. */
data class AudioAttachmentEdit(val text: String, val selectionStart: Int)

/** Inserts a safe, vault-relative WAV embed link at a UTF-16 selection. */
fun audioAttachmentEdit(
    text: String,
    selectionStart: Int,
    selectionLength: Int,
    path: String,
): AudioAttachmentEdit? {
    val parts = path.split('/')
    if (parts.size < 2 || parts.first() != "Audio" || parts.any { part ->
            part.isEmpty() || part == "." || part == ".." || part.startsWith('.') ||
                part.any { it == '[' || it == ']' || it == '\\' || it.isISOControl() }
        } || !parts.last().endsWith(".wav", ignoreCase = true)
    ) {
        return null
    }
    val start = selectionStart.coerceIn(0, text.length)
    val length = selectionLength.coerceIn(0, text.length - start)
    val link = "![[${parts.joinToString("/")}]]"
    return AudioAttachmentEdit(
        text = text.replaceRange(start, start + length, link),
        selectionStart = start + link.length,
    )
}