package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef

/**
 * One row the notes pane draws, in the order it draws them.
 *
 * The pane is a tree built from the vault-relative `path` of every note: the segments before the
 * last one are folders, and the last one is the note itself. A folder exists only because a note
 * sits under it, so an empty folder can never appear.
 */
sealed interface NoteTreeRow {
    /** How deep the row sits below the root; a root-level row is 0. */
    val depth: Int

    /**
     * The row's identity, stable across a re-list: what the pane focuses and keys a row by.
     *
     * Folder and note keys carry their kind, so a note that happens to share a folder's path is
     * still a different row.
     */
    val key: String

    /** A folder derived from one or more note paths. */
    data class Folder(
        /** The vault-relative folder path, without a trailing separator: `projects/onyx`. */
        val path: String,
        /** The last segment of [path]: what the row shows. */
        val name: String,
        override val depth: Int,
        /** How many notes this folder holds, nested folders included. */
        val noteCount: Int,
        /** Whether the folder is open, so its children are on screen. */
        val expanded: Boolean,
    ) : NoteTreeRow {
        override val key: String get() = "folder:$path"
    }

    /** A note, drawn with the row presentation the flat list always used. */
    data class Note(val note: NoteRef, override val depth: Int) : NoteTreeRow {
        override val key: String get() = "note:${note.path}"
    }
}

/**
 * The notes pane's rows: [notes] arranged into folders derived from their paths, flattened to the
 * rows that are visible when exactly [expandedFolders] is open.
 *
 * **Order.** [notes] arrives in the one shared order (`notesInPaneOrder`: title without case, then
 * path) and that order is kept inside every folder. A folder's folders come before its notes, and
 * sibling folders are ordered by name without case, then by name — the same shape a file manager
 * shows. When no path contains a separator no folder exists, and the result is [notes] itself, one
 * row per note at depth 0: a vault that was a flat list looks exactly as it did.
 *
 * **The root.** The root level is always visible and is not a row of its own; a folder's children
 * appear only while that folder's path is in [expandedFolders].
 *
 * **Counts.** A folder's count is every note under it, nested folders included, which is what makes
 * a collapsed folder still say how much is inside it.
 */
fun noteTreeRows(
    notes: List<NoteRef>,
    expandedFolders: Set<String> = emptySet(),
): List<NoteTreeRow> {
    val root = Node(name = "", path = "")
    for (note in notes) {
        // A path is vault-relative with `/` between segments; the last one is the note's own file.
        // Empty segments (`a//b`, a leading or trailing separator) are ignored rather than turned
        // into unnamed folders, which is what keeps a hand-written path from inventing rows.
        val segments = note.path.split('/').filter { it.isNotEmpty() }
        var current = root
        for (index in 0 until segments.lastIndex) {
            val name = segments[index]
            val parent = current
            current = parent.folders.getOrPut(name) {
                Node(name = name, path = if (parent.path.isEmpty()) name else "${parent.path}/$name")
            }
        }
        current.notes += note
    }

    val rows = mutableListOf<NoteTreeRow>()
    root.appendRows(depth = 0, expandedFolders = expandedFolders, out = rows)
    return rows
}

/**
 * The folders a note at [path] sits inside, outermost first: `[a, a/b]` for `a/b/c.md`, and nothing
 * for a note at the root.
 *
 * This is what opens the path to the selected note — the folders containing it start expanded —
 * without opening anything deeper, so a vault whose notes are nested still opens compactly.
 */
fun folderAncestorsOf(path: String?): Set<String> {
    if (path.isNullOrEmpty()) return emptySet()
    val segments = path.split('/').filter { it.isNotEmpty() }
    // Every prefix of the segments except the whole path is a folder the note sits inside.
    return (1 until segments.size)
        .mapTo(linkedSetOf()) { segments.take(it).joinToString("/") }
}

/**
 * One node of the tree while it is being built: a folder's own notes and the folders below it.
 *
 * Deliberately not part of the public rows: the pane only needs the flattened result, and a node
 * that kept its depth would have to be kept in step with [NoteTreeRow.depth] twice.
 */
private class Node(val name: String, val path: String) {
    val folders = LinkedHashMap<String, Node>()
    val notes = mutableListOf<NoteRef>()

    /** Every note this folder holds, its own and those of the folders below it. */
    fun noteCount(): Int = notes.size + folders.values.sumOf { it.noteCount() }

    /**
     * Appends this node's children at [depth] in drawing order: folders first, ordered by name
     * without case then by name, then this folder's own notes in the order they arrived.
     *
     * A folder's children are appended only while it is open, which is what makes a closed folder
     * one row with its total inside the count.
     */
    fun appendRows(depth: Int, expandedFolders: Set<String>, out: MutableList<NoteTreeRow>) {
        folders.values
            .sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
            .forEach { folder ->
                val expanded = folder.path in expandedFolders
                out += NoteTreeRow.Folder(
                    path = folder.path,
                    name = folder.name,
                    depth = depth,
                    noteCount = folder.noteCount(),
                    expanded = expanded,
                )
                if (expanded) folder.appendRows(depth + 1, expandedFolders, out)
            }
        notes.forEach { note -> out += NoteTreeRow.Note(note, depth) }
    }
}
