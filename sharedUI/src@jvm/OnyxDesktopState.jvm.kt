package com.dallay.onyx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EngineRequestException
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.ProcessEngineTransport
import com.dallay.onyx.engine.ShowResult
import com.dallay.onyx.engine.locateOnyxBinary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths

/** The environment variable that pre-fills the vault field when the window opens. */
const val ONYX_VAULT: String = "ONYX_VAULT"

/**
 * Opens the engine session of one vault.
 *
 * [OnyxDesktopState] takes one of these instead of starting its own process, so a test can drive
 * the window's state with a scripted transport. Production code passes [serveEngineSessions].
 */
fun interface EngineSessionFactory {
    /** Returns a client for the engine that serves [vault], starting it if it is not running. */
    fun open(vault: Path): OnyxClient
}

/** The factory the desktop window uses: one `onyx serve` child process per opened vault. */
fun serveEngineSessions(): EngineSessionFactory = EngineSessionFactory { vault ->
    OnyxClient(ProcessEngineTransport.launch(locateOnyxBinary(), vault))
}

/**
 * Owns the engine session of the single desktop window.
 *
 * It holds one [OnyxClient] over the session opened by [EngineSessionFactory]. The client is created
 * by [openVault] and closed by [close]; nothing else creates or closes one.
 *
 * **Threading.** Every engine call runs on [Dispatchers.IO] inside a coroutine of [scope], which is
 * the UI scope, so the window never blocks on a query. Calls are serialized on the client and the
 * latest [generation] wins: a result that arrives after the user has selected another note, opened
 * another vault, refreshed, or closed the window is dropped instead of overwriting the current
 * state.
 *
 * **Unsaved drafts.** Only [save] and [cancelEdit] ever drop [draft]. While [editing] is on, the
 * pane is pinned to the note being edited: [select] does nothing, [refresh] re-reads the file but
 * never touches the draft, and [openVault] refuses with a message instead of closing the session
 * under it. The window close handler asks before discarding, which is the one place the UI has to
 * confirm. This is the simplest rule that cannot lose text without saying so: navigation is simply
 * deferred until the user picks Save or Cancel.
 */
class OnyxDesktopState(
    private val scope: CoroutineScope,
    private val engine: EngineSessionFactory,
) {
    /** The vault path in the text field, seeded from [ONYX_VAULT]. */
    var vaultPath by mutableStateOf(System.getenv(ONYX_VAULT).orEmpty().trim())

    /** The vault the open client serves, or `null` while no vault is open. */
    var openedVault by mutableStateOf<Path?>(null)
        private set

    /** The notes of the open vault, sorted by title and then by path. */
    var notes by mutableStateOf<List<NoteRef>>(emptyList())
        private set

    var selected by mutableStateOf<NoteRef?>(null)
        private set

    /** The `show` payload of [selected], or `null` while it loads or when it could not be read. */
    var note by mutableStateOf<ShowResult?>(null)
        private set

    /** The notes whose relationships point at [selected]. */
    var backlinks by mutableStateOf<List<Backlink>>(emptyList())
        private set

    /** The last failure, already described for a human; rendered as an inline banner. */
    var error by mutableStateOf<String?>(null)
        private set

    /** Why the backlinks panel is empty although a note is selected, if it failed at all. */
    var backlinksError by mutableStateOf<String?>(null)
        private set

    /** Whether a query of the current [generation] is still running. */
    var busy by mutableStateOf(false)
        private set

    /** Whether the note pane is editing the body of [selected] instead of rendering it. */
    var editing by mutableStateOf(false)
        private set

    /**
     * The body being edited, without the frontmatter of the note it belongs to; bound by the text
     * field.
     *
     * Only [startEdit], [save] and [cancelEdit] ever replace it. A refresh, a re-selection and a
     * failed save leave it alone, so no engine answer can wipe out what the user typed.
     */
    var draft by mutableStateOf("")

    /** What [startEdit] put in [draft], so an untouched editor is not reported as unsaved. */
    private var seededDraft = ""

    /** The path of the note [draft] belongs to, or `null` while nothing is being edited. */
    private var editedPath: String? = null

    /** Whether [draft] holds text that has not reached the file yet. */
    val hasUnsavedDraft: Boolean get() = editing && draft != seededDraft

    val isOpen: Boolean get() = openedVault != null

    private var client: OnyxClient? = null
    private var generation = 0

    /**
     * Opens [vaultPath] as an engine session and lists its notes.
     *
     * A previous session is closed first, so at most one engine process exists at a time. A missing
     * binary, a rejected path or a dead engine ends here as [error] instead of an exception.
     */
    fun openVault() {
        // Opening another vault drops the note being edited, and with it the draft.
        if (editing) {
            error = "Save or cancel the body of ${selected?.title ?: "the note"} before opening another vault."
            return
        }
        val entered = vaultPath.trim()
        if (entered.isEmpty()) {
            error = "Enter the path of the vault to open."
            return
        }
        val vault = try {
            Paths.get(entered).toAbsolutePath().normalize()
        } catch (failure: InvalidPathException) {
            error = "\"$entered\" is not a usable vault path: ${failure.message}"
            return
        }
        if (!Files.isDirectory(vault)) {
            error = "There is no vault directory at $vault."
            return
        }

        val previous = client
        client = null
        vaultPath = vault.toString()
        val mine = begin()
        scope.launch {
            var created: OnyxClient? = null
            try {
                val listed = withContext(Dispatchers.IO) {
                    previous?.close()
                    val opened = engine.open(vault)
                    created = opened
                    try {
                        opened.list()
                    } catch (failure: Throwable) {
                        opened.close()
                        created = null
                        throw failure
                    }
                }
                if (!isCurrent(mine)) {
                    created?.let { stale -> withContext(Dispatchers.IO) { stale.close() } }
                    return@launch
                }
                client = created
                openedVault = vault
                notes = sorted(listed.notes)
                selected = null
                note = null
                backlinks = emptyList()
                backlinksError = null
                error = null
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) error = describe(failure)
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Selects [target] and loads its note and backlinks.
     *
     * Both queries run off the UI thread; the note is rendered as soon as `show` answers, and the
     * backlinks follow. A failure keeps the previous content of the other panes and reports itself
     * in [error].
     *
     * Selecting the note that is already open asks the engine again, which is how an edit made
     * outside the app becomes visible: the engine revalidates the file, so the answer differs from
     * the one on screen. The current content stays visible until the fresh answer arrives.
     */
    fun select(target: NoteRef) {
        if (client == null) return
        // The note being edited keeps the pane until Save or Cancel, so a click in the list can
        // never drop a draft the user never sent. Refresh still re-reads the file; it never touches
        // the draft either.
        if (editing) return
        val sameNote = selected?.path == target.path
        if (sameNote && busy) return

        selected = target
        if (!sameNote) {
            note = null
            backlinks = emptyList()
        }
        backlinksError = null
        launchQuery { active, mine -> load(active, target, mine) }
    }

    /**
     * Re-lists the vault and then re-fetches [selected] with its backlinks.
     *
     * This is the explicit way to pull in files that appeared, moved or changed on disk. The list
     * and the note are read from the same warm `serve` process, so a refresh costs one `list` and
     * one `show` rather than a restart. Without a selection it only re-lists.
     *
     * Refreshing while editing re-reads the file under the editor but never touches [draft], so the
     * text the user is typing survives it.
     */
    fun refresh() {
        if (client == null) return
        val current = selected
        backlinksError = null
        launchQuery { active, mine ->
            val listed = withContext(Dispatchers.IO) { active.list() }
            if (!isCurrent(mine)) return@launchQuery
            notes = sorted(listed.notes)
            val target = current ?: return@launchQuery
            // The file may have been retitled on disk; the fresh list is the source of truth.
            val fresh = notes.firstOrNull { it.path == target.path }
            if (fresh != null) selected = fresh
            load(active, fresh ?: target, mine)
        }
    }

    /**
     * Starts editing the body of the shown note: [draft] is seeded from the file **without** its
     * frontmatter block.
     *
     * The draft is what the text field shows and what [save] sends, so the editor can never reach
     * the frontmatter: it is not seeded, not shown, and the engine replaces only what follows the
     * fence. Re-typing a `---` block therefore becomes ordinary body text instead of a second
     * frontmatter.
     */
    fun startEdit() {
        val shown = note ?: return
        draft = noteBody(shown.source)
        seededDraft = draft
        editedPath = shown.path
        editing = true
    }

    /**
     * Leaves edit mode and throws the draft away.
     *
     * No request is sent, so the file keeps the body it had: this is how the user undoes an edit
     * they did not want to keep.
     */
    fun cancelEdit() {
        if (!editing) return
        clearEdit()
    }

    /**
     * Sends [draft] as the body of [selected] with `set-body` and shows the note the engine answers.
     *
     * The answer is the file as it now reads, so the pane shows what was written rather than an
     * optimistic guess, and the rendered Markdown and the links are rebuilt from it. A failure
     * leaves edit mode and the draft exactly as they were and reports the engine's own message in
     * [error], so nothing the user typed is lost.
     */
    fun save() {
        if (!editing) return
        // The draft is only ever written back to the note it was seeded from.
        val path = editedPath ?: return
        val target = selected?.takeIf { it.path == path } ?: return
        val body = draft
        backlinksError = null
        launchQuery { active, mine ->
            val saved = withContext(Dispatchers.IO) { active.setBody(target.title, body) }
            if (!isCurrent(mine)) return@launchQuery
            note = saved
            // A note retitled on disk is listed under its new title; the list stays the truth.
            selected = notes.firstOrNull { it.path == saved.path } ?: saved.note
            clearEdit()
        }
    }

    /** The note [link] points at, when the `[[...]]` destination names a note of this vault. */
    fun resolve(link: String): NoteRef? =
        notes.firstOrNull { it.title.equals(link, ignoreCase = true) }

    /**
     * Closes the engine process and makes the window unusable for further queries.
     *
     * Called from the window close handler, so it is the only engine operation that blocks the UI
     * thread: it waits for the in-flight query to finish and for the process to exit.
     */
    fun close() {
        generation += 1
        busy = false
        val active = client
        client = null
        try {
            active?.close()
        } catch (failure: Exception) {
            error = describe(failure)
        }
    }

    /**
     * Runs one query of the current generation off the UI thread.
     *
     * [block] receives the open client and its generation. A failure that is not a
     * [CancellationException] ends as [error] instead of escaping the coroutine.
     */
    private fun launchQuery(block: suspend (active: OnyxClient, mine: Int) -> Unit) {
        val active = client ?: return
        val mine = begin()
        scope.launch {
            try {
                block(active, mine)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) error = describe(failure)
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Runs `show` and then `backlinks` for [target] and publishes both when [mine] is still current.
     *
     * A failed `show` reaches [launchQuery]'s handler; a failed `backlinks` only fills
     * [backlinksError], because the note itself is already readable.
     */
    private suspend fun load(active: OnyxClient, target: NoteRef, mine: Int) {
        val shown = withContext(Dispatchers.IO) { active.show(target.title) }
        if (!isCurrent(mine)) return
        note = shown
        try {
            val incoming = withContext(Dispatchers.IO) { active.backlinks(shown.title) }
            if (!isCurrent(mine)) return
            backlinks = incoming.backlinks
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            // The note is already readable; only the backlinks panel is missing its data.
            if (isCurrent(mine)) backlinksError = describe(failure)
        }
    }

    /** Leaves edit mode and forgets the draft; only a save or a cancel reaches here. */
    private fun clearEdit() {
        editing = false
        editedPath = null
        draft = ""
        seededDraft = ""
    }

    private fun sorted(notes: List<NoteRef>): List<NoteRef> =
        notes.sortedWith(compareBy({ it.title.lowercase() }, { it.path }))

    private fun begin(): Int {
        generation += 1
        busy = true
        error = null
        return generation
    }

    private fun isCurrent(mine: Int): Boolean = mine == generation

    private fun end(mine: Int) {
        if (isCurrent(mine)) busy = false
    }
}

private fun describe(failure: Exception): String = when (failure) {
    is EngineRequestException -> "The engine rejected ${failure.command}: ${failure.engineMessage}"
    is EngineTransportException -> failure.message ?: "The engine connection failed."
    else -> failure.message ?: failure.toString()
}
