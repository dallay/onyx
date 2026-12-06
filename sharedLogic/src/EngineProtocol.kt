package com.dallay.onyx.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The payloads of the `onyx serve` line protocol, as `engine/README.md` documents them.
 *
 * Every response carries `warnings` at the top level, so the missing or ambiguous targets of a
 * vault surface in one place instead of being spread over the call sites. The types below mirror
 * the JSON one to one: nothing is renamed, nothing is dropped.
 */

/** One note as the engine serializes it: `{id, title, kind, path, tags}`. */
@Serializable
data class NoteRef(
    /** The frontmatter `id`, or `null` when the note does not declare one. */
    val id: String? = null,
    val title: String,
    val kind: String,
    /** Path relative to `notes/`, with `/` as the separator. */
    val path: String,
    val tags: List<String> = emptyList(),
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
    override val warnings: List<String> = emptyList(),
) : WithWarnings {
    val note: NoteRef get() = NoteRef(id = id, title = title, kind = kind, path = path, tags = tags)

    /** [frontmatter] as the rows of the Properties panel, its value shapes preserved. */
    val properties: List<NoteProperty> get() = frontmatter.asNoteProperties()
}

/** `graph`: `{edges, warnings}`. */
@Serializable
data class GraphResult(
    val edges: List<GraphEdge>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** `backlinks`: `{backlinks, warnings}`. */
@Serializable
data class BacklinksResult(
    val backlinks: List<Backlink>,
    override val warnings: List<String> = emptyList(),
) : WithWarnings

/** The `direction` filter of a `graph` request. The wire value is lowercase. */
enum class EdgeDirection(val wire: String) {
    Incoming("incoming"),
    Outgoing("outgoing"),
    Both("both"),
}
