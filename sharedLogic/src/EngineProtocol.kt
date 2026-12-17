package com.dallay.onyx.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

private const val DEFAULT_TEMPLATE_FOLDER = "Templates"
private const val DEFAULT_TEMPLATE_DATE_FORMAT = "YYYY-MM-DD"
private const val DEFAULT_TEMPLATE_TIME_FORMAT = "HH:mm"

/**
 * The payloads of the `onyx serve` line protocol, as `engine/README.md` documents them.
 *
 * Every response carries `warnings` at the top level, so the missing or ambiguous targets of a
 * vault surface in one place instead of being spread over the call sites. The types below mirror
 * the JSON one to one: nothing is renamed, nothing is dropped.
 */

/** One note as the engine serializes it: `{id, title, kind, path, tags, starred}`. */
@Serializable
data class NoteRef(
    /** The frontmatter `id`, or `null` when the note does not declare one. */
    val id: String? = null,
    val title: String,
    val kind: String,
    /** Path relative to `notes/`, with `/` as the separator. */
    val path: String,
    val tags: List<String> = emptyList(),
    /** True when the vault's starred manifest contains this note path. */
    val starred: Boolean = false,
)

/** A result that publishes the warnings of the vault snapshot it was built from. */
interface WithWarnings {
    val warnings: List<String>
}

/** One directed relationship: `{source, predicate, target}`, with notes at both ends. */
@Serializable
data class GraphEdge(
    val source: NoteRef,
    val predicate: String,
    val target: NoteRef,
)

/** One note whose relationship points at the note being queried: `{source, predicate}`. */
@Serializable
data class Backlink(
    val source: NoteRef,
    val predicate: String,
)

/** `check`: `{notes, relationships, warnings}`. */
@Serializable
data class CheckResult(
    val notes: Int,
    val relationships: Int,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** `list`, `search` and `shared`: `{notes, warnings}`. */
@Serializable
data class NotesResult(
    val notes: List<NoteRef>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** One global-search result and its matching Markdown lines, or an attachment with no snippets. */
@Serializable
data class GlobalSearchResult(
    val results: List<GlobalSearchHit>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** One matching vault file. `type` is `note` or `attachment`. */
@Serializable
data class GlobalSearchHit(
    val title: String,
    val path: String,
    @SerialName("type") val type: String,
    val snippets: List<SearchSnippet> = emptyList(),
)

/** A matching Markdown line; line numbers are one-based in the complete file. */
@Serializable
data class SearchSnippet(
    val line: Int,
    val text: String,
)

/**
 * `show`: the note fields flattened next to `source` and `links`, plus `warnings`.
 *
 * The engine publishes this payload flat, so this type keeps it flat; [note] is the same data as a
 * [NoteRef] for callers that handle notes uniformly.
 */
@Serializable
data class ShowResult(
    val id: String? = null,
    val title: String,
    val kind: String,
    val path: String,
    val tags: List<String> = emptyList(),
    /** The original Markdown of the note, frontmatter included. */
    val source: String,
    /** The `[[...]]` destinations found in the note body, in document order. */
    val links: List<String> = emptyList(),
    /**
     * Every key of the note's YAML block, under its original name and in the engine's order, with
     * the shape YAML resolved each value to; `{}` for a note without frontmatter.
     *
     * Left as the published JSON rather than a type per shape, because the block is the note's own
     * data and not part of the protocol: [properties] is the decoded view the UI draws. The field
     * defaults to empty, so a payload from an engine that predates it still decodes.
     */
    val frontmatter: JsonObject = JsonObject(emptyMap()),
    /** True when the vault's starred manifest contains [path]. */
    val starred: Boolean = false,
    /**
     * How many notes had a link that resolved before the rename and does not now.
     *
     * Only a `rename` answer publishes it; every other payload leaves it at zero, which is why it
     * defaults. A rename rewrites every reference that resolved to the note, so this stays at zero
     * unless the new name cannot be resolved — an ambiguity with another note, for instance.
     */
    @SerialName("broken_links")
    val brokenLinks: Int = 0,
    /**
     * The path the note had before a rename, or `null` for every other payload.
     *
     * A rename moves the file, so this is what an open tab or a link used to name: without it a
     * caller cannot find the row it is holding to move it to [path].
     */
    @SerialName("previous_path")
    val previousPath: String? = null,
    /**
     * How many **other** notes had their references rewritten to the note's new name.
     *
     * Only a `rename` answer publishes it; every other payload leaves it at zero, which is why it
     * defaults. It is what the window turns into "Renamed Kotlin JVM; 3 notes updated."
     */
    val rewritten: Int = 0,
    /** Their paths, relative to `notes/`, sorted. Empty for every payload but a rename. */
    @SerialName("rewritten_paths")
    val rewrittenPaths: List<String> = emptyList(),
    override val warnings: List<String> = emptyList(),
) : WithWarnings {
    val note: NoteRef
        get() = NoteRef(id = id, title = title, kind = kind, path = path, tags = tags, starred = starred)

    /** [frontmatter] as the rows of the Properties panel, its value shapes preserved. */
    val properties: List<NoteProperty> get() = frontmatter.asNoteProperties()
}

/** `graph`: `{edges, warnings}`. */
@Serializable
data class GraphResult(
    val edges: List<GraphEdge>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** One result from a `graph-query` batch, with paths only and an optional query-local error. */
@Serializable
data class GraphQueryMatch(
    val matches: List<String>,
    val error: String? = null,
)

/** `graph-query`: one path result per input query, in request order. */
@Serializable
data class GraphQueryResult(val results: List<GraphQueryMatch>)

/** Options for one local breadth-first graph query. */
data class LocalGraphOptions(
    /** Number of link hops to include, from one through five. */
    val depth: Int = 1,
    /** Whether to follow links from a note to their targets. */
    val outgoing: Boolean = true,
    /** Whether to follow links from their target back to their sources. */
    val backlinks: Boolean = true,
    /** Whether to include relationships between notes already reached by the traversal. */
    val internalLinks: Boolean = false,
) {
    init {
        require(depth in 1..5) { "Local graph depth must be between 1 and 5" }
    }
}

/** One typed node in a local graph, with its hop distance and depth-derived visual weight. */
@Serializable
data class LocalGraphNodeResult(
    val index: Int,
    val id: String,
    @SerialName("note_id") val noteId: String? = null,
    val path: String,
    val title: String,
    val kind: String,
    val tags: List<String> = emptyList(),
    @SerialName("node_type") val nodeType: String,
    val hop: Int,
    val weight: Float,
)

/** `local-graph`: `{nodes, edges, warnings}`. */
@Serializable
data class LocalGraphResult(
    val nodes: List<LocalGraphNodeResult>,
    val edges: List<LocalGraphEdgeResult>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/**
 * `delete`: `{path, trashed, warnings}`.
 *
 * The note is never deleted: it is moved to `<vault>/.trash/<timestamp>-<relative path>`, so
 * [trashed] is where its bytes now sit, relative to the vault, and [path] is where they were.
 */
@Serializable
data class DeleteResult(
    val path: String,
    val trashed: String,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** One indexed edge in a local graph. */
@Serializable
data class LocalGraphEdgeResult(
    val source: Int,
    val target: Int,
    val predicate: String,
)

/** `tree`: `{entries, warnings}`, and each entry is `{kind, path}` with `folder` or `note` as kind. */
@Serializable
data class TreeResult(
    val entries: List<TreeEntry>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/**
 * One entry of the vault structure the `tree` command answers with: `{kind, path}`.
 *
 * [kind] is the engine's own wire word — `folder`, `note` or `file` (a non-Markdown attachment) —
 * a folder can be empty, and every path is relative to the notes root. The kind stays a string so
 * a payload from an engine that grows another kind still decodes.
 */
@Serializable
data class TreeEntry(
    val kind: String,
    /** The path relative to the notes root, with `/` as the separator. */
    val path: String,
)

/** `templates-config`: the vault-relative template folder and its default date/time formats. */
@Serializable
data class TemplatesConfig(
    val folder: String = DEFAULT_TEMPLATE_FOLDER,
    @SerialName("date_format")
    val dateFormat: String = DEFAULT_TEMPLATE_DATE_FORMAT,
    @SerialName("time_format")
    val timeFormat: String = DEFAULT_TEMPLATE_TIME_FORMAT,
)

/** `daily-notes-config`: the vault-relative destination, date format, and optional template path. */
@Serializable
data class DailyNotesConfig(
    val folder: String = "",
    @SerialName("date_format")
    val dateFormat: String = DEFAULT_TEMPLATE_DATE_FORMAT,
    val template: String? = null,
)

/** `zk-prefixer-config`: the format used for new Zettelkasten IDs and an optional template path. */
@Serializable
data class ZkPrefixerConfig(
    val format: String = "YYYYMMDDHHmm",
    val template: String? = null,
)

/** `templates`: Markdown paths relative to the notes root, in deterministic order. */
@Serializable
data class TemplatesResult(val templates: List<String>)

/** `read-template`: the selected vault-relative path and its original Markdown source. */
@Serializable
data class TemplateResult(val path: String, val source: String)

/** `new-folder`: `{path, warnings}`, with the path relative to the notes root. */
@Serializable
data class NewFolderResult(
    val path: String,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** `import-markdown`: the copied paths under the notes root and their count. */
@Serializable
data class ImportMarkdownResult(
    val count: Int,
    val imported: List<String>,
)

/**
 * `move`: `{path, previous_path, links_updated, updated_paths, warnings}`.
 *
 * [path] is where the entry sits now and [previousPath] is where it was, which is the path an open
 * tab still holds. [linksUpdated] counts the `[[...]]` references the engine rewrote so they kept
 * resolving to what moved, and [updatedPaths] lists the notes it rewrote, with the paths they have
 * now — a note inside the moved subtree appears where it arrived.
 */
@Serializable
data class MoveResult(
    val path: String,
    @SerialName("previous_path")
    val previousPath: String,
    @SerialName("links_updated")
    val linksUpdated: Int = 0,
    @SerialName("updated_paths")
    val updatedPaths: List<String> = emptyList(),
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/**
 * `trash`: `{path, trashed, warnings}`.
 *
 * The entry is never deleted: it goes to the OS trash, so [trashed] is the absolute path where the
 * system put it, and [path] is where it was. On a platform without an OS trash the request is
 * refused and the file stays exactly where it was.
 */
@Serializable
data class TrashResult(
    val path: String,
    val trashed: String,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** `backlinks`: `{backlinks, warnings}`. */
@Serializable
data class BacklinksResult(
    val backlinks: List<Backlink>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** One note whose prose mentions an unlinked title or alias: `{source, term}`. */
@Serializable
data class UnlinkedMention(
    val source: NoteRef,
    val term: String,
)

/** `unlinked-mentions`: `{mentions, warnings}`. */
@Serializable
data class UnlinkedMentionsResult(
    val mentions: List<UnlinkedMention>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/**
 * One entry of a note's recovery history, exactly as the engine serializes it: `{index, timestamp,
 * op}`.
 *
 * [index] is the position in the history with `0` the newest — the position a restore names — and
 * [op] is the operation that produced the snapshot (`set-body`, `restore-snapshot`, `new-note`,
 * `move`, `rename`, `delete`, `trash`), which is what the browser shows the entry was.
 */
@Serializable
data class SnapshotEntry(
    /** The position in the history, `0` the newest. */
    val index: Int,
    /** When the snapshot was taken, as the engine stamps it (`2026-07-13T10:15:30.123Z`). */
    val timestamp: String,
    /** The operation that produced the snapshot. */
    val op: String,
)

/**
 * `snapshots`: `{path, snapshots, warnings}`, newest first — index `0` is the newest.
 *
 * A note without snapshots answers an empty list, not an error: a history that has not begun is
 * the truth about the note, not a failure to read it.
 */
@Serializable
data class SnapshotsResult(
    /** The path the note answers by, relative to the notes root. */
    val path: String,
    val snapshots: List<SnapshotEntry>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** The `direction` filter of a `graph` request. The wire value is lowercase. */
enum class EdgeDirection(val wire: String) {
    Incoming("incoming"),
    Outgoing("outgoing"),
    Both("both"),
}
