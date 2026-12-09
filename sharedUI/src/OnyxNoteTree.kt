package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.TreeEntry

/**
 * One row the explorer pane draws, in the order it draws them.
 *
 * The pane is a tree of the vault the `tree` command reports: folders as rows of their own — empty
 * ones included, because an empty folder is a place to create a note — and `.md` files as leaf
 * rows. A note's title and kind come from the vault's own listing, which is the row presentation
 * the flat list always used.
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

    /** A folder of the vault, whether or not anything sits inside it. */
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

    /**
     * A file that is not a note: an attachment the vault keeps beside its notes, drawn as a leaf
     * with a generic file icon.
     *
     * It is never a selection of the note pane: a note row carries the listing's [NoteRef], a file
     * row carries only its path, and the pane's actions act on the path — opening it with the
     * system handler, moving or trashing it.
     */
    data class File(
        /** The vault-relative file path, with `/` as the separator. */
        val path: String,
        /** The last segment of [path]: what the row shows. */
        val name: String,
        override val depth: Int,
    ) : NoteTreeRow {
        override val key: String get() = "file:$path"
    }
}

/**
 * The explorer's rows: the vault structure of [entries] — with [notes] supplying every row's title
 * and kind — flattened to the rows that are visible when exactly [expandedFolders] is open.
 *
 * **The source.** [entries] is what the `tree` command answered: folders, empty ones included, and
 * `.md` files, by path. A note of [notes] whose path [entries] does not name is still drawn — the
 * listing and the structure read the same vault, so this only bridges a moment between the two
 * answers, or a payload from an engine that predates `tree` — by synthesizing its entry from the
 * path, with the file name as the title. Every folder [entries] names is drawn, whether or not a
 * note sits under it.
 *
 * **Order.** At every level folders come before notes, and each is sorted by name in natural order
 * (`plan 2` before `plan 10`), without case first and with case as the tiebreak, which is what a
 * file manager shows and what keeps the order total, locale-independent and deterministic. The
 * order never depends on the order the entries arrive in.
 *
 * **The root.** The root level is always visible and is not a row of its own; a folder's children
 * appear only while that folder's path is in [expandedFolders].
 *
 * **Counts.** A folder's count is every note under it, nested folders included, which is what makes
 * a collapsed folder still say how much is inside it.
 */
fun vaultTreeRows(
    entries: List<TreeEntry>,
    notes: List<NoteRef>,
    expandedFolders: Set<String> = emptySet(),
): List<NoteTreeRow> {
    val listed = notes.associateBy { it.path }
    val root = Node(name = "", path = "")
    notes.forEach { note ->
        if (entries.none { it.kind == KIND_NOTE && it.path == note.path }) {
            // The listing knows a note the structure has not named yet: it is still drawn, and the
            // folder it names is created for it exactly as the paths of `tree` create theirs.
            root.insert(note.path, note)
        }
    }
    entries.forEach { entry ->
        when (entry.kind) {
            KIND_NOTE -> root.insert(entry.path, listed[entry.path] ?: noteRefFor(entry.path))
            KIND_FOLDER -> root.insert(entry.path, null)
            KIND_FILE -> root.insertFile(entry.path)
            // A kind this build does not know is not drawn, not drawn as something it is not.
            else -> Unit
        }
    }

    val rows = mutableListOf<NoteTreeRow>()
    root.appendRows(depth = 0, expandedFolders = expandedFolders, out = rows)
    return rows
}

/**
 * The notes pane's rows from the listing alone: [noteTreeRows] builds the same tree
 * [vaultTreeRows] builds, out of the paths of [notes].
 *
 * Kept as the vault that `tree` cannot describe — a payload from an engine that predates it, or a
 * test that scripts only the listing — so the explorer degrades to the hierarchy the note paths
 * name rather than to nothing.
 */
fun noteTreeRows(
    notes: List<NoteRef>,
    expandedFolders: Set<String> = emptySet(),
): List<NoteTreeRow> = vaultTreeRows(entries = emptyList(), notes = notes, expandedFolders = expandedFolders)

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

/** The kinds of a `tree` entry on the wire: a folder, a Markdown note, or a non-Markdown file. */
private const val KIND_NOTE = "note"
private const val KIND_FOLDER = "folder"
private const val KIND_FILE = "file"

/**
 * The one order the explorer sorts names in: naturally, without case first and with case as the
 * tiebreak.
 *
 * Natural order is what a file manager shows and what a vault with numbered notes needs: `plan 2`
 * before `plan 10`, because the digit runs are compared as numbers. Runs that are not digits are
 * compared as text, first without case — so `alpha` and `Alpha` sit together — and then with case,
 * which is what makes the order total and the same on every machine: no collation, no locale.
 */
internal val naturalNameOrder: Comparator<String> = Comparator { left, right ->
    naturalCompare(left, right)
}

/**
 * Compares [left] and [right] by runs of digits and runs of everything else.
 *
 * Two digit runs are compared by the number they spell — by length after the leading zeros, then
 * as text, which compares numbers of any size without overflowing — and a digit run and a text run
 * never compare equal, so the order is total: equal text with different numbers of leading zeros
 * still lands somewhere fixed.
 */
private fun naturalCompare(left: String, right: String): Int {
    var i = 0
    var j = 0
    while (i < left.length && j < right.length) {
        val leftDigit = left[i].isDigit()
        val rightDigit = right[j].isDigit()
        if (leftDigit && rightDigit) {
            val leftStart = i
            val rightStart = j
            while (i < left.length && left[i].isDigit()) i++
            while (j < right.length && right[j].isDigit()) j++
            val leftRun = left.substring(leftStart, i)
            val rightRun = right.substring(rightStart, j)
            val leftStripped = leftRun.trimStart('0')
            val rightStripped = rightRun.trimStart('0')
            val byLength = leftStripped.length.compareTo(rightStripped.length)
            if (byLength != 0) return byLength
            val byValue = leftStripped.compareTo(rightStripped)
            if (byValue != 0) return byValue
            // The same number spelled differently: fewer leading zeros first, so the order is total.
            val byZeros = (leftRun.length - leftStripped.length).compareTo(rightRun.length - rightStripped.length)
            if (byZeros != 0) return byZeros
        } else {
            val l = left[i]
            val r = right[j]
            val withoutCase = l.lowercaseChar().compareTo(r.lowercaseChar())
            if (withoutCase != 0) return withoutCase
            val withCase = l.compareTo(r)
            if (withCase != 0) return withCase
            i++
            j++
        }
    }
    // One string is a prefix of the other: the shorter one first, as text comparison would.
    return (left.length - i).compareTo(right.length - j)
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

    /** The attachments this folder holds, as the paths the `tree` answer named them. */
    val files = mutableListOf<String>()

    /** Every note this folder holds, its own and those of the folders below it. Attachments are not notes, so they are not counted. */
    fun noteCount(): Int = notes.size + folders.values.sumOf { it.noteCount() }

    /**
     * Puts [path] under this node, creating every folder its segments name on the way, and adds
     * [note] as the leaf when the path names a note rather than a folder.
     *
     * A path that names a folder makes that folder a node of its own — empty or not, which is what
     * keeps an empty folder on the tree. Empty segments (`a//b`, a leading or trailing separator)
     * are ignored rather than turned into unnamed folders, which is what keeps a hand-written path
     * from inventing rows.
     */
    fun insert(path: String, note: NoteRef?) {
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        var current = this
        for (index in 0 until segments.lastIndex) {
            current = current.child(segments[index])
        }
        if (note == null) {
            current.child(segments.last())
        } else {
            current.notes += note
        }
    }

    /**
     * Puts the attachment [path] under this node, creating every folder its segments name on the
     * way, and leaves it as a leaf of its own rather than as a note.
     */
    fun insertFile(path: String) {
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        var current = this
        for (index in 0 until segments.lastIndex) {
            current = current.child(segments[index])
        }
        current.files += segments.last()
    }

    /** The folder [name] under this node, created when it is not there yet. */
    private fun child(name: String): Node = folders.getOrPut(name) {
        Node(name = name, path = if (path.isEmpty()) name else "$path/$name")
    }

    /**
     * Appends this node's children at [depth] in drawing order: folders first, then notes, both in
     * [naturalNameOrder] of their own names.
     *
     * A folder's children are appended only while it is open, which is what makes a closed folder
     * one row with its total inside the count.
     */
    fun appendRows(depth: Int, expandedFolders: Set<String>, out: MutableList<NoteTreeRow>) {
        folders.values
            .sortedWith(compareBy(naturalNameOrder) { it.name })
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
        notes
            .sortedWith(compareBy(naturalNameOrder) { it.path.substringAfterLast('/') })
            .forEach { note -> out += NoteTreeRow.Note(note, depth) }
        // An attachment sorts after every note of its folder: a reader looks for notes first and
        // reaches for the files beside them second, which is the order a file manager names first.
        files
            .sortedWith(naturalNameOrder)
            .forEach { name -> out += NoteTreeRow.File(path = if (path.isEmpty()) name else "$path/$name", name = name, depth = depth) }
    }
}

/** The row a note without a listing entry draws: the file name is its title and it is a `Note`. */
internal fun noteRefFor(path: String): NoteRef = NoteRef(
    id = null,
    title = path.substringAfterLast('/').removeSuffix(".md"),
    kind = "Note",
    path = path,
)
