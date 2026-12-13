package com.dallay.onyx

/** The active slash token under the editor's collapsed caret. */
data class SlashCommandContext(val slashStart: Int, val cursor: Int, val query: String)

/** One command the slash menu can run while the body editor is open. */
data class EditorSlashCommand(val id: String, val title: String, val aliases: List<String> = emptyList())

/** The draft text and collapsed caret after removing a command's slash token. */
data class SlashCommandEdit(val text: String, val selection: Int)

/** Returns the slash token at a collapsed caret when it begins after whitespace or at line start. */
fun slashCommandContext(text: String, selectionStart: Int, selectionEnd: Int): SlashCommandContext? {
    if (selectionStart != selectionEnd || selectionStart !in 0..text.length || selectionStart == 0) {
        return null
    }
    val slash = text.lastIndexOf('/', selectionStart - 1)
    if (slash < 0 || (slash > 0 && !text[slash - 1].isWhitespace())) return null
    val query = text.substring(slash + 1, selectionStart)
    if (query.any(Char::isWhitespace)) return null
    return SlashCommandContext(slashStart = slash, cursor = selectionStart, query = query)
}

/** Removes [context]'s token only when it still matches [text], leaving the caret at the slash. */
fun removeSlashCommandInput(text: String, context: SlashCommandContext): SlashCommandEdit? {
    if (context.slashStart !in 0 until context.cursor || context.cursor > text.length) return null
    if (text[context.slashStart] != '/') return null
    if (text.substring(context.slashStart + 1, context.cursor) != context.query) return null
    if (context.slashStart > 0 && !text[context.slashStart - 1].isWhitespace()) return null
    return SlashCommandEdit(
        text = text.removeRange(context.slashStart, context.cursor),
        selection = context.slashStart,
    )
}

/** Whether [query] is an ordered, case-insensitive subsequence of [candidate]. */
fun fuzzyMatches(query: String, candidate: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    var match = 0
    for (character in candidate.lowercase()) {
        if (character == needle[match]) {
            match += 1
            if (match == needle.length) return true
        }
    }
    return false
}

private val editorSlashCommands = listOf(
    EditorSlashCommand("draft.save", "Save draft", listOf("Save current file")),
    EditorSlashCommand("draft.cancel", "Cancel draft"),
    EditorSlashCommand("editor.bold", "Toggle bold"),
    EditorSlashCommand("editor.italic", "Toggle italic"),
    EditorSlashCommand("editor.strikethrough", "Toggle strikethrough"),
    EditorSlashCommand("editor.highlight", "Toggle highlight"),
    EditorSlashCommand("editor.inline-code", "Toggle inline code"),
    EditorSlashCommand("editor.heading-1", "Heading 1"),
    EditorSlashCommand("editor.heading-2", "Heading 2"),
    EditorSlashCommand("editor.heading-3", "Heading 3"),
    EditorSlashCommand("editor.heading-4", "Heading 4"),
    EditorSlashCommand("editor.heading-5", "Heading 5"),
    EditorSlashCommand("editor.heading-6", "Heading 6"),
    EditorSlashCommand("editor.remove-heading", "Remove heading"),
    EditorSlashCommand("editor.blockquote", "Toggle blockquote"),
    EditorSlashCommand("editor.bullet-list", "Toggle bullet list"),
    EditorSlashCommand("editor.numbered-list", "Toggle numbered list"),
    EditorSlashCommand("editor.task-checkbox", "Toggle task checkbox"),
    EditorSlashCommand("editor.markdown-link", "Insert markdown link"),
    EditorSlashCommand("editor.wikilink", "Insert wikilink"),
    EditorSlashCommand("editor.insert-template", "Insert template"),
)

/** Available editor commands whose title or alias matches [query] by fuzzy subsequence. */
fun slashCommandResults(query: String): List<EditorSlashCommand> =
    editorSlashCommands.filter { command ->
        fuzzyMatches(query, command.title) || command.aliases.any { fuzzyMatches(query, it) }
    }

/** Stable editor command ids matching [query], for hosts that dispatch commands by id. */
fun slashCommandIds(query: String): List<String> = slashCommandResults(query).map(EditorSlashCommand::id)

/** The display title for [id], or `null` when it is not an editor slash command. */
fun slashCommandTitle(id: String): String? = editorSlashCommands.firstOrNull { it.id == id }?.title