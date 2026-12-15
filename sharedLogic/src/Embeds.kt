package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.TreeEntry

/**
 * The rules an embed span resolves by: what its target names in the open vault, how a resolved file
 * classifies between an inline image, playable media and an embed card, and whether a transclusion
 * may be rendered inside the notes already on the page.
 *
 * All of it is pure, so the renderer composes it and the tests pin it: the resolution is the
 * engine's own stem rules (bare stem, path with or without `.md`, the listing's titles), read from
 * the same two answers the explorer draws with — the `tree` structure and the notes listing.
 */

/** What an embed written in the open vault names, once the vault has resolved it. */
sealed interface EmbedTarget {
    /** A note, which a transclusion renders inline. */
    data class Note(val note: NoteRef, val blockId: String? = null) : EmbedTarget

    /** A file that is not a note: an inline image, playable media or an embed card. */
    data class File(val path: String) : EmbedTarget
}

/** What the renderer draws for a resolved embed that names a file. */
enum class EmbedFileClass {
    /** A picture: drawn inline, decoded off the frame at the width it will be shown at. */
    InlineImage,

    /** Audio that the host can render with playback controls. */
    Audio,

    /** Video that the host can render with playback controls. */
    Video,

    /** Anything else: a card with the file's name and an open-externally action. */
    Card,
}

/** What a transclusion inside the chain of notes already being rendered may do. */
enum class TransclusionVerdict {
    /** The note is not on the page yet and the chain has room: render it. */
    Render,

    /** The target is already being rendered: embedding it again would repeat it forever. */
    Cycle,

    /** The chain is at the depth cap: one more note would be a page inside a page inside a page. */
    TooDeep,
}

/**
 * How many notes deep one note's embeds may nest, the page it starts from included.
 *
 * Obsidian stops its own transclusions at about this depth; the point is a bound a reader can feel —
 * eight notes of content is already a book inside a note — rather than an exact match.
 */
const val MAX_EMBED_DEPTH = 8

/** Extensions rendered inline as images, audio and video; every other file remains an embed card. */
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
private val AUDIO_EXTENSIONS = setOf(
    "3gp", "aac", "aiff", "aif", "amr", "flac", "m4a", "mid", "midi", "mp3", "oga", "ogg", "opus", "wav", "wma",
)
private val VIDEO_EXTENSIONS = setOf(
    "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "mts", "ogv", "ts", "webm", "wmv",
)

/** Whether [target] names something outside the vault, which is rendered as a plain link. */
fun isRemoteEmbedTarget(target: String): Boolean {
    val address = target.trim().lowercase()
    return address.startsWith("http://") || address.startsWith("https://")
}

/** The class an embed draws a resolved file as, by the extension it was written with. */
fun embedFileClass(path: String): EmbedFileClass =
    when (path.substringAfterLast('.', "").lowercase()) {
        in IMAGE_EXTENSIONS -> EmbedFileClass.InlineImage
        in AUDIO_EXTENSIONS -> EmbedFileClass.Audio
        in VIDEO_EXTENSIONS -> EmbedFileClass.Video
        else -> EmbedFileClass.Card
    }

/**
 * Whether a transclusion of [targetPath] may be rendered inside the notes of [chain], the note the
 * page starts from included.
 *
 * A note already in the chain is a cycle — `A` embedding `B` embedding `A` — and stops, wherever in
 * the chain it sits. A chain that has reached [MAX_EMBED_DEPTH] embeds no further, so a vault whose
 * notes embed each other cannot grow a rendering tree without end.
 */
fun transclusionVerdict(chain: List<String>, targetPath: String): TransclusionVerdict = when {
    chain.any { it == targetPath } -> TransclusionVerdict.Cycle
    chain.size >= MAX_EMBED_DEPTH -> TransclusionVerdict.TooDeep
    else -> TransclusionVerdict.Render
}

/**
 * The vault entry an embed [target] names, by the engine's own stem rules, or `null` when none does.
 *
 * **The sources.** The listing supplies every note with its title; the `tree` structure supplies the
 * notes it names that the listing has not caught up with yet, synthesized the same way the explorer
 * synthesizes a row, and every attachment as a path. A name both a note and a file could claim names
 * the note: a transclusion is a note unless it can only be a file.
 *
 * **The keys** are the engine's own, without case: a note answers to its title, its file stem, its
 * path without the extension and its full path with `.md`; a file answers to its full path, its path
 * without the extension, its file name and its stem. A key that names two notes — two bare stems in
 * two folders, say — is ambiguous exactly as the engine refuses it, and resolves to nothing.
 */
fun resolveEmbedTarget(
    entries: List<TreeEntry>,
    notes: List<NoteRef>,
    target: String,
): EmbedTarget? {
    val blockMarker = target.lastIndexOf('^')
    val blockId = target.substring(blockMarker + 1).takeIf { blockMarker >= 0 && it.isNotBlank() }
    val noteTarget = if (blockId == null) target else target.substring(0, blockMarker)
    val key = noteTarget.trim().lowercase()
    if (key.isEmpty()) return null

    val notePaths = LinkedHashMap<String, NoteRef>()
    notes.forEach { note -> notePaths[note.path] = note }
    entries.filter { it.kind == TREE_KIND_NOTE }.forEach { entry ->
        if (entry.path !in notePaths) notePaths[entry.path] = embedNoteRefFor(entry.path)
    }
    val noteMatches = notePaths.values.filter { note -> noteKeys(note).any { it == key } }
    if (noteMatches.size == 1) return EmbedTarget.Note(noteMatches.single(), blockId)

    val exactFileMatches = entries
        .filter { it.kind == TREE_KIND_FILE }
        .filter { it.path.trim().lowercase() == key }
        .map { EmbedTarget.File(it.path) }
        .distinct()
    if (exactFileMatches.size == 1) return exactFileMatches.single()
    if (exactFileMatches.size > 1) return null

    val fileMatches = entries
        .filter { it.kind == TREE_KIND_FILE }
        .filter { fileKeys(it.path).any { fileKey -> fileKey == key } }
        .map { EmbedTarget.File(it.path) }
        .distinct()
    if (fileMatches.size == 1) return fileMatches.single()

    return null
}

/** The keys a note answers to, all without case: the engine's own reference keys for body links. */
private fun noteKeys(note: NoteRef): Set<String> {
    val stem = stemOf(note.path)
    return setOf(
        note.title.trim().lowercase(),
        stem.lowercase(),
        note.path.substringBeforeLast('.', "").lowercase(),
        note.path.lowercase(),
    ).filter { it.isNotEmpty() }.toSet()
}

/** The keys a file answers to: its path, its path without the extension, its name and its stem. */
private fun fileKeys(path: String): Set<String> = setOf(
    path.lowercase(),
    path.substringBeforeLast('.', "").lowercase(),
    path.substringAfterLast('/').lowercase(),
    stemOf(path).lowercase(),
).filter { it.isNotEmpty() }.toSet()

/** The file name a relative path ends with, without its extension; the whole name when it has none. */
private fun stemOf(path: String): String = path.substringAfterLast('/').substringBeforeLast('.')

private fun embedNoteRefFor(path: String): NoteRef = NoteRef(
    id = null,
    title = path.substringAfterLast('/').removeSuffix(".md"),
    kind = "Note",
    path = path,
)

/** The `kind` of a `tree` entry this build knows: the structure supplies both kinds as sources. */
private const val TREE_KIND_NOTE = "note"
private const val TREE_KIND_FILE = "file"
