package com.dallay.onyx.engine

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * One operation of a `set-properties` batch, exactly as the protocol names them: a key set to a
 * value, a key removed, or a key renamed to another name.
 *
 * The engine applies the operations of one batch **in order**, in a single atomic write, and a
 * refusal in the middle writes nothing (see `engine/README.md`, "Editar varias propiedades a la
 * vez"). A [Set] carries the JSON type it is sent — a string, a number, a boolean or a list of
 * those — which is the type the frontmatter ends up holding.
 */
sealed interface PropertyOperation {
    /** Writes [key] with [value], appending it to the block when the note does not have it. */
    data class Set(val key: String, val value: JsonElement) : PropertyOperation

    /** Takes [key]'s entry out of the block; removing a key the note does not have is a no-op. */
    data class Remove(val key: String) : PropertyOperation

    /** Puts [from]'s entry under [to], keeping the value's bytes exactly as they were. */
    data class Rename(val from: String, val to: String) : PropertyOperation
}

/**
 * Synchronous client for the `onyx serve` process: the queries a desktop UI needs from a warm
 * graph.
 *
 * **Threading.** Every method blocks on the child process's stdin and stdout. This class does no
 * dispatching of its own, so the caller is responsible for running it off the UI thread (for
 * example with `withContext(Dispatchers.IO)`). Calls are serialized on the client, so one instance
 * may be shared, but they never overlap.
 *
 * One request gets exactly one response: each response is matched against the `id` the client sent,
 * so a transport that goes out of order is reported instead of silently mapping another query's
 * payload. The client never reconnects; after a [EngineTransportException] the caller creates a new
 * client.
 *
 * **Failures are declared.** Every command reports a refused or broken request by throwing
 * [EngineException], and each one declares that with `@Throws` so a Swift host receives it as a
 * catchable error: Kotlin/Native ends the process for an exception that crosses into Objective-C
 * from a function that does not declare it. Kotlin callers see no difference — the annotation is
 * documentation on the JVM.
 *
 * ```kotlin
 * val client = OnyxClient(ProcessEngineTransport.launch(binary, vault))
 * try {
 *     val notes = client.list()
 * } finally {
 *     client.close()
 * }
 * ```
 */
class OnyxClient(private val transport: EngineTransport) : AutoCloseable {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** The `id` of the last request sent. Ids increase so responses stay attributable. */
    private var lastRequestId = 0L

    private var closed = false

    /** Serializes requests. Multiplatform, so the client also compiles for Kotlin/Native. */
    private val engineLock = SynchronizedObject()

    /** Note and relationship counts of the whole vault. Warnings never make this fail. */
    @Throws(EngineException::class)
    fun check(): CheckResult = call("check", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(CheckResult.serializer(), result)
    }

    /** The notes of the vault, optionally narrowed to one [type]. */
    @Throws(EngineException::class)
    fun list(type: String? = null): NotesResult = call("list", buildJsonObject {
        type?.let { put("type", it) }
    }) { result ->
        json.decodeFromJsonElement(NotesResult.serializer(), result)
    }

    /** A literal, case-insensitive search over titles, paths and text. */
    @Throws(EngineException::class)
    fun search(query: String, type: String? = null): NotesResult = call("search", buildJsonObject {
        put("query", query)
        type?.let { put("type", it) }
    }) { result ->
        json.decodeFromJsonElement(NotesResult.serializer(), result)
    }

    /** Searches notes and their Markdown bodies with the vault's global-search operators. */
    @Throws(EngineException::class)
    fun globalSearch(query: String): GlobalSearchResult = call("global-search", buildJsonObject {
        put("query", query)
    }) { result ->
        json.decodeFromJsonElement(GlobalSearchResult.serializer(), result)
    }

    /** Searches the whole vault with advanced filters and returns relative paths, never note text. */
    @Throws(EngineException::class)
    fun graphQuery(queries: List<String>): GraphQueryResult = call("graph-query", buildJsonObject {
        putJsonArray("queries") {
            queries.forEach { add(it) }
        }
    }) { result ->
        json.decodeFromJsonElement(GraphQueryResult.serializer(), result)
    }

    /** The note with its original Markdown and the `[[...]]` destinations of its body. */
    @Throws(EngineException::class)
    fun show(note: String): ShowResult = call("show", buildJsonObject {
        put("note", note)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Replaces the body of [note] with [body] and returns the note as it now reads.
     *
     * The engine keeps the frontmatter block byte for byte and replaces everything after it, so a
     * [body] that re-types a `---` block cannot overwrite or duplicate the real one. The answer is
     * the same payload `show` returns, read from the file that was just written: the caller does not
     * need a second query to see what landed, and never has to guess it.
     *
     * @throws EngineRequestException when the note does not exist or the body is rejected; the file
     *   is untouched in that case.
     */
    @Throws(EngineException::class)
    fun setBody(note: String, body: String): ShowResult = call("set-body", buildJsonObject {
        put("note", note)
        put("body", body)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Sets one frontmatter key of [note] to [value] and returns the note as it now reads.
     *
     * The engine edits the block as text over the span of that one entry, so the keys it does not
     * model, their order, their comments, the line endings and the body survive byte for byte. The
     * type sent is the type stored: a [JsonPrimitive] string stays a string, a number a number, a
     * boolean a boolean, and an array a list. A key the note does not have is appended, and a note
     * with no frontmatter gains a block.
     *
     * The answer is the same payload [show] returns, read from the file that was just written, so
     * the panel shows what landed instead of guessing it.
     *
     * @throws EngineRequestException when the key is empty or is `id`, when the value is not a
     *   string, a number, a boolean or a list of those, or when the block could not carry the edit;
     *   the file is untouched in every one of those cases.
     */
    @Throws(EngineException::class)
    fun setProperty(note: String, key: String, value: JsonElement): ShowResult =
        call(
            "set-property",
            buildJsonObject {
                put("note", note)
                put("key", key)
                put("value", value)
            },
        ) { result ->
            json.decodeFromJsonElement(ShowResult.serializer(), result)
        }

    /**
     * Removes one frontmatter key from [note] and returns the note as it now reads.
     *
     * Only that key's entry is removed: every other key, its order and every byte of the body stay
     * exactly as they were. Removing a key the note does not have changes nothing and is not an
     * error, and the file is not rewritten.
     *
     * @throws EngineRequestException when the key is empty or is `id`, or when the note does not
     *   exist; the file is untouched in those cases.
     */
    @Throws(EngineException::class)
    fun removeProperty(note: String, key: String): ShowResult =
        call(
            "set-property",
            buildJsonObject {
                put("note", note)
                put("key", key)
                put("remove", true)
            },
        ) { result ->
            json.decodeFromJsonElement(ShowResult.serializer(), result)
        }

    /**
     * Applies a batch of frontmatter operations to [note] in one atomic write and returns the note
     * as it now reads.
     *
     * The engine edits the block as text over the span of each named entry, so the keys the batch
     * does not name — modelled or not — keep their order, their comments and their spelling, and
     * the body survives byte for byte. The operations are applied in the order given: a later one
     * sees the result of the earlier ones, so a set followed by a rename of the same key chains in
     * one batch.
     *
     * The answer is the same payload [show] returns, read from the file that was just written, so
     * the caller shows what landed instead of guessing it. A batch that changes nothing answers as
     * success without rewriting the file.
     *
     * @throws EngineRequestException when any operation is refused — an empty or invalid key, the
     *   `id` key, a rename of a key the note does not have or onto a name it already has, a value
     *   of an unsupported type — or the rewritten block would not read back; nothing is written in
     *   any of those cases.
     */
    @Throws(EngineException::class)
    fun setProperties(note: String, ops: List<PropertyOperation>): ShowResult = call("set-properties", buildJsonObject {
        put("note", note)
        putJsonArray("ops") {
            ops.forEach { op ->
                addJsonObject {
                    when (op) {
                        is PropertyOperation.Set -> {
                            put("set", op.key)
                            put("value", op.value)
                        }

                        is PropertyOperation.Remove -> put("remove", op.key)

                        is PropertyOperation.Rename -> {
                            put("rename", op.from)
                            put("to", op.to)
                        }
                    }
                }
            }
        }
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /** Sets one property as a string and answers the note as it now reads. */
    @Throws(EngineException::class)
    fun setTextProperty(note: String, key: String, value: String): ShowResult =
        setProperties(note, listOf(PropertyOperation.Set(key, JsonPrimitive(value))))

    /** Sets one property as a boolean and answers the note as it now reads. */
    @Throws(EngineException::class)
    fun setBooleanProperty(note: String, key: String, value: Boolean): ShowResult =
        setProperty(note, key, JsonPrimitive(value))

    /** Sets the vault-level starred state without changing the note's frontmatter. */
    @Throws(EngineException::class)
    fun setStarred(note: String, starred: Boolean): ShowResult = call("set-starred", buildJsonObject {
        put("note", note)
        put("starred", starred)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Creates a note with [title], an optional [type], optional [tags] and an optional [body].
     *
     * The engine writes the file through the same path its `new` command uses: named after the
     * title as it was written — case, spaces and accents kept, with only the characters a file name
     * cannot hold dropped — inside the notes root, written atomically, with the id, title, type and
     * tags in its frontmatter. A title another note already has is not an error: the second note
     * becomes `<name> 1.md` instead of replacing the first, so nothing is ever overwritten.
     *
     * The answer is the created note in the same shape [show] returns, read from the file that was
     * just written, so the caller can open it without a second query. A missing `type` becomes
     * `Note`, exactly as the command line spells it.
     *
     * @throws EngineRequestException when the title is blank, holds nothing a file name can be made
     *   of, or the engine refuses the request; no file is created in that case.
     */
    @Throws(EngineException::class)
    fun create(
        title: String,
        type: String? = null,
        tags: List<String> = emptyList(),
        body: String? = null,
    ): ShowResult = call("create", buildJsonObject {
        put("title", title)
        type?.let { put("type", it) }
        if (tags.isNotEmpty()) putJsonArray("tags") { tags.forEach { add(it) } }
        body?.let { put("body", it) }
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /** Creates a ZK note with an atomically unique title suffix and answers the created note. */
    @Throws(EngineException::class)
    fun createZettel(prefix: String, body: String = ""): ShowResult = call("create-zettel", buildJsonObject {
        put("prefix", prefix)
        put("body", body)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Renames [note] to [title] the way Obsidian does: the file takes the new name, the `title` key
     * follows it, and every reference that pointed at the note is rewritten.
     *
     * The engine edits references as text, so the keys it does not model, the line endings and every
     * other byte of the files it touches survive; a reference that pointed at another note, or at
     * nothing, is left exactly as it was. The answer is the note as it now reads, in the same shape
     * [show] returns, with the path it moved from ([ShowResult.previousPath]) and the notes that
     * followed it ([ShowResult.rewritten] and [ShowResult.rewrittenPaths]).
     *
     * @throws EngineRequestException when the note does not exist or the title is blank or holds
     *   nothing a file name can be made of; nothing is written in that case.
     */
    @Throws(EngineException::class)
    fun rename(note: String, title: String): ShowResult = call("rename", buildJsonObject {
        put("note", note)
        put("title", title)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Moves [note] to `<vault>/.trash`, keeping its bytes, and answers where it landed.
     *
     * The engine never deletes a note permanently: the file is renamed into a dot-directory the
     * indexer skips, so the tree, the graph and the search stop seeing it at once while the file is
     * still there. If the move cannot be made the original stays where it was and this throws.
     *
     * @throws EngineRequestException when the note does not exist or its path is outside the
     *   vault; nothing is moved in that case.
     */
    @Throws(EngineException::class)
    fun delete(note: String): DeleteResult = call("delete", buildJsonObject {
        put("note", note)
    }) { result ->
        json.decodeFromJsonElement(DeleteResult.serializer(), result)
    }

    /**
     * The structure of the whole vault: every folder — empty ones included — and every file, as the
     * file explorer draws it.
     *
     * A Markdown file is a `note` entry, a folder a `folder` entry, and any other file an attachment
     * published as a `file` entry, all of them relative to the notes root and sorted by path. The
     * hidden entries, the in-vault `.trash` and the symbolic links never appear, exactly as the
     * indexer sees the vault; an attachment is not a note, so it never enters the graph or the
     * listing.
     *
     * The kind stays a string on the payload type, so an engine that grows another kind still
     * decodes: a kind a build does not know is simply not drawn.
     */
    @Throws(EngineException::class)
    fun tree(): TreeResult = call("tree", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(TreeResult.serializer(), result)
    }

    /** The vault's template folder and date/time formats. */
    @Throws(EngineException::class)
    fun templatesConfig(): TemplatesConfig = call("templates-config", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(TemplatesConfig.serializer(), result)
    }

    /** Saves the vault's template folder and date/time formats. */
    @Throws(EngineException::class)
    fun setTemplatesConfig(config: TemplatesConfig): TemplatesConfig = call(
        "set-templates-config",
        templatesConfigPayload(config),
    ) { result ->
        json.decodeFromJsonElement(TemplatesConfig.serializer(), result)
    }

    /** Markdown template paths relative to the notes root, in deterministic order. */
    @Throws(EngineException::class)
    fun templates(): TemplatesResult = call("templates", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(TemplatesResult.serializer(), result)
    }

    /** Reads the original Markdown of the selected template at its vault-relative [path]. */
    @Throws(EngineException::class)
    fun readTemplate(path: String): TemplateResult = call("read-template", buildJsonObject {
        put("path", path)
    }) { result ->
        json.decodeFromJsonElement(TemplateResult.serializer(), result)
    }

    /** The current vault's Daily Notes destination, date format, and optional template. */
    @Throws(EngineException::class)
    fun dailyNotesConfig(): DailyNotesConfig = call("daily-notes-config", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(DailyNotesConfig.serializer(), result)
    }

    /** Saves the Daily Notes settings for the current vault. */
    @Throws(EngineException::class)
    fun setDailyNotesConfig(config: DailyNotesConfig): DailyNotesConfig = call(
        "set-daily-notes-config",
        dailyNotesConfigPayload(config),
    ) { result ->
        json.decodeFromJsonElement(DailyNotesConfig.serializer(), result)
    }

    /** The current vault's Zettelkasten ID format and optional template path. */
    @Throws(EngineException::class)
    fun zkPrefixerConfig(): ZkPrefixerConfig = call("zk-prefixer-config", buildJsonObject {}) { result ->
        json.decodeFromJsonElement(ZkPrefixerConfig.serializer(), result)
    }

    /** Saves the Zettelkasten ID format and optional template path for this vault. */
    @Throws(EngineException::class)
    fun setZkPrefixerConfig(config: ZkPrefixerConfig): ZkPrefixerConfig = call(
        "set-zk-prefixer-config",
        zkPrefixerConfigPayload(config),
    ) { result ->
        json.decodeFromJsonElement(ZkPrefixerConfig.serializer(), result)
    }

    /** Opens today's note at [datePath], creating it with [body] only when absent. */
    @Throws(EngineException::class)
    fun dailyNote(title: String, body: String, datePath: String = title): ShowResult = call("daily-note", buildJsonObject {
        put("title", title)
        put("date_path", datePath)
        put("body", body)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    private fun templatesConfigPayload(config: TemplatesConfig): JsonObject = buildJsonObject {
        put("folder", config.folder)
        put("date_format", config.dateFormat)
        put("time_format", config.timeFormat)
    }

    private fun dailyNotesConfigPayload(config: DailyNotesConfig): JsonObject = buildJsonObject {
        put("folder", config.folder)
        put("date_format", config.dateFormat)
        put("template", config.template)
    }

    private fun zkPrefixerConfigPayload(config: ZkPrefixerConfig): JsonObject = buildJsonObject {
        put("format", config.format)
        put("template", config.template)
    }

    /**
     * Creates an empty note at [path] — creating the folders it needs on the way — and answers with
     * the file as it now reads, in the same shape [show] returns.
     *
     * Nothing is invented for it: the note has no title and no frontmatter, so its title is the
     * name of the file. A path a file or a folder already occupies is refused, and nothing is ever
     * overwritten.
     *
     * @throws EngineRequestException when the path does not end in `.md`, climbs out of the notes
     *   root, holds a hidden or control component, or is already occupied; nothing is written.
     */
    @Throws(EngineException::class)
    fun newNote(path: String): ShowResult = call("new-note", buildJsonObject {
        put("path", path)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /**
     * Creates the folder at [path], creating the folders above it too.
     *
     * @throws EngineRequestException when the path climbs out of the notes root, holds a hidden or
     *   control component, or a file or a folder already occupies it; nothing is written.
     */
    @Throws(EngineException::class)
    fun newFolder(path: String): NewFolderResult = call("new-folder", buildJsonObject {
        put("path", path)
    }) { result ->
        json.decodeFromJsonElement(NewFolderResult.serializer(), result)
    }

    /** Copies `.md` files from [source] into [destination] without replacing existing vault paths. */
    @Throws(EngineException::class)
    fun importMarkdown(source: String, destination: String = ""): ImportMarkdownResult =
        call("import-markdown", buildJsonObject {
            put("source", source)
            put("destination", destination)
        }) { result ->
            json.decodeFromJsonElement(ImportMarkdownResult.serializer(), result)
        }

    /**
     * Moves the note or folder at [path] — with everything under it — to [newPath], the way
     * Obsidian's `fileManager.renameFile` does: every `[[wikilink]]` that resolved to a moved note
     * is rewritten in the note that wrote it, and every other byte of every file touched stays
     * exactly as it was.
     *
     * The answer says where the entry sits now ([MoveResult.path]), where it was
     * ([MoveResult.previousPath] — the path an open tab still holds), how many references were
     * rewritten ([MoveResult.linksUpdated]) and in which notes ([MoveResult.updatedPaths]).
     *
     * @throws EngineRequestException when the source does not exist, the destination is already
     *   occupied or lies outside the notes root, or the move cannot be made; the source stays
     *   where it was in that case.
     */
    @Throws(EngineException::class)
    fun move(path: String, newPath: String): MoveResult = call("move", buildJsonObject {
        put("path", path)
        put("new_path", newPath)
    }) { result ->
        json.decodeFromJsonElement(MoveResult.serializer(), result)
    }

    /**
     * Sends the note or folder at [path] to the OS trash, never a permanent deletion.
     *
     * On macOS the file goes to the trash in-process; on a platform without a system trash the
     * request is refused and the file stays exactly where it was — Onyx never deletes a note
     * permanently. The answer says where the entry was and the absolute path where the trash
     * left it.
     *
     * @throws EngineRequestException when the path does not exist or lies outside the notes root;
     *   nothing is moved in that case.
     */
    @Throws(EngineException::class)
    fun trash(path: String): TrashResult = call("trash", buildJsonObject {
        put("path", path)
    }) { result ->
        json.decodeFromJsonElement(TrashResult.serializer(), result)
    }

    /**
     * Directed relationships, optionally focused on [note].
     *
     * [note] is optional because the engine accepts it, but an unfiltered graph serializes the
     * whole graph: over a large vault that is tens of megabytes and hundreds of milliseconds.
     * A UI should always pass a note and a filter.
     */
    @Throws(EngineException::class)
    fun graph(
        note: String? = null,
        direction: EdgeDirection? = null,
        predicate: String? = null,
        type: String? = null,
    ): GraphResult = call("graph", buildJsonObject {
        note?.let { put("note", it) }
        direction?.let { put("direction", it.wire) }
        predicate?.let { put("predicate", it) }
        type?.let { put("type", it) }
    }) { result ->
        json.decodeFromJsonElement(GraphResult.serializer(), result)
    }

    /** A note-centred breadth-first graph with independent direction and internal-link options. */
    @Throws(EngineException::class)
    fun localGraph(
        note: String,
        options: LocalGraphOptions = LocalGraphOptions(),
    ): LocalGraphResult = call("local-graph", buildJsonObject {
        put("note", note)
        put("depth", options.depth)
        put("outgoing", options.outgoing)
        put("backlinks", options.backlinks)
        put("internal_links", options.internalLinks)
    }) { result ->
        json.decodeFromJsonElement(LocalGraphResult.serializer(), result)
    }

    /** The notes whose relationships point at [note]. */
    @Throws(EngineException::class)
    fun backlinks(note: String): BacklinksResult = call("backlinks", buildJsonObject {
        put("note", note)
    }) { result ->
        json.decodeFromJsonElement(BacklinksResult.serializer(), result)
    }

    /** Notes whose prose mentions [note]'s title or aliases without a wikilink. */
    @Throws(EngineException::class)
    fun unlinkedMentions(note: String): UnlinkedMentionsResult = call("unlinked-mentions", buildJsonObject {
        put("note", note)
    }) { result ->
        json.decodeFromJsonElement(UnlinkedMentionsResult.serializer(), result)
    }

    /**
     * The recovery-snapshot history of [note], newest first: the content every vault write
     * replaced, one entry per snapshot.
     *
     * The engine keeps the store in the vault itself (`<vault>/.onyx/snapshots/<note-path>/`),
     * so the history survives wherever the vault is synchronized. A note without snapshots
     * answers an empty list, not an error, and [index] in each entry is the position a
     * [restoreSnapshot] names — `0` the newest.
     *
     * @throws EngineRequestException when the note does not exist; nothing is read.
     */
    @Throws(EngineException::class)
    fun snapshots(note: String): SnapshotsResult = call("snapshots", buildJsonObject {
        put("note", note)
    }) { result ->
        json.decodeFromJsonElement(SnapshotsResult.serializer(), result)
    }

    /**
     * Restores the snapshot at [index] of [note] and returns the note as it now reads.
     *
     * The engine rewrites the **whole** file with the snapshot's bytes — frontmatter included —
     * which is what makes this different from [setBody], that keeps the frontmatter the note has
     * now: a snapshot holds the full content the note had when it was taken, and restoring it
     * gives back exactly those bytes, whatever frontmatter the note has gained or lost since.
     * The restore goes through the normal write path, so the content it replaces is saved first
     * as one more snapshot (`op: "restore-snapshot"`) and the restore can always be undone.
     *
     * The answer is the same payload [show] returns, read from the file that was just written.
     *
     * @throws EngineRequestException when the note does not exist or no snapshot sits at
     *   [index]; the file is untouched in those cases.
     */
    @Throws(EngineException::class)
    fun restoreSnapshot(note: String, index: Int): ShowResult = call("restore-snapshot", buildJsonObject {
        put("note", note)
        put("index", index)
    }) { result ->
        json.decodeFromJsonElement(ShowResult.serializer(), result)
    }

    /** The outgoing targets [left] and [right] have in common. */
    @Throws(EngineException::class)
    fun shared(
        left: String,
        right: String,
        predicate: String? = null,
        type: String? = null,
    ): NotesResult = call("shared", buildJsonObject {
        put("left", left)
        put("right", right)
        predicate?.let { put("predicate", it) }
        type?.let { put("type", it) }
    }) { result ->
        json.decodeFromJsonElement(NotesResult.serializer(), result)
    }

    /** Closes the transport. Harmless when called twice. */
    override fun close() {
        if (closed) return
        closed = true
        transport.close()
    }

    /**
     * Sends one request and returns its decoded result, which is the one place the `id` echo, the
     * `ok` flag and the mapping onto the payload types are enforced.
     *
     * Synchronization runs through the one path every query takes, using a multiplatform lock
     * rather than `@Synchronized`, which exists only on the JVM and would keep this file from
     * compiling for Kotlin/Native.
     */
    private fun <T> call(
        command: String,
        params: JsonObject,
        decode: (JsonElement) -> T,
    ): T = synchronized(engineLock) { callLocked(command, params, decode) }

    private fun <T> callLocked(
        command: String,
        params: JsonObject,
        decode: (JsonElement) -> T,
    ): T {
        if (closed) {
            throw EngineTransportException("the onyx client for $command is closed")
        }
        val id = ++lastRequestId
        val request = buildJsonObject {
            put("id", id)
            put("cmd", command)
            params.forEach { (key, value) -> put(key, value) }
        }
        val responseLine = try {
            transport.exchange(json.encodeToString(JsonObject.serializer(), request))
        } catch (error: EngineTransportException) {
            throw error
        } catch (error: Exception) {
            throw EngineTransportException("could not talk to onyx while running $command: ${error.message}", error)
        }

        val response = try {
            json.parseToJsonElement(responseLine).jsonObject
        } catch (error: IllegalArgumentException) {
            throw EngineTransportException(
                "onyx $command answered with a line that is not a JSON object: $responseLine",
                error,
            )
        }

        // A rejected request is reported with the engine's own reason, before the id echo is
        // checked: the engine answers a session that could not open with `id: null` and
        // `ok: false`, and turning that into an id-mismatch error would hide the real cause.
        val ok = (response["ok"] as? JsonPrimitive)?.booleanOrNull
            ?: throw EngineTransportException("onyx $command answered without a boolean \"ok\": $responseLine")
        if (!ok) {
            val message = (response["error"] as? JsonPrimitive)?.contentOrNull
                ?: "the engine reported a failure without a message"
            throw EngineRequestException(requestId = id, command = command, engineMessage = message)
        }

        val echoedId = response["id"]
        if (echoedId == null || echoedId != JsonPrimitive(id)) {
            throw EngineTransportException(
                "onyx $command answered request $id with id ${echoedId ?: "missing"}: the response belongs to another request",
            )
        }

        val result = response["result"]
            ?: throw EngineTransportException("onyx $command answered ok without a \"result\": $responseLine")
        return try {
            decode(result)
        } catch (error: IllegalArgumentException) {
            throw EngineTransportException(
                "onyx $command answered with a result that does not match the protocol: ${error.message}",
                error,
            )
        }
    }
}
