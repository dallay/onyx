package com.dallay.onyx

/**
 * The readable text of [source]: the note's Markdown without its leading YAML frontmatter block.
 *
 * The engine returns the file verbatim, frontmatter included. A reader wants the prose, not the
 * `id:`/`tags:` lines, so everything up to and including the closing `---` fence is dropped. A
 * `---` that does not open the file is left alone, and a file without a closing fence is returned
 * unchanged, because stripping a horizontal rule in the middle of a note would lose text.
 *
 * Line endings are normalized to `\n` so the body can be laid out with plain typography.
 */
fun noteBody(source: String): String {
    val text = source.removePrefix("\uFEFF")
    val lines = text.lines()
    if (lines.size < 2 || !isFence(lines.first())) return text

    val close = lines.drop(1).indexOfFirst(::isFence)
    if (close < 0) return text

    return lines.drop(close + 2).joinToString("\n").trimStart('\n')
}

private fun isFence(line: String): Boolean {
    val trimmed = line.trimEnd()
    return trimmed == "---" || trimmed == "..."
}
