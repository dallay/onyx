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
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/** The environment variable that pre-fills the vault field when the window opens. */
const val ONYX_VAULT: String = "ONYX_VAULT"

/** The environment variable that points the recent-vaults file at another path. */
const val ONYX_RECENT_VAULTS: String = "ONYX_RECENT_VAULTS"

/** How many recent vaults the start screen keeps, newest first. */
const val MAX_RECENT_VAULTS: Int = 8

/**
 * One entry of the start screen's recent list: a folder the app opened before.
 *
 * Only the path is remembered. [name] is the label the list shows in bold, so a vault is
 * recognisable by the folder the user picked rather than by its full path.
 */
data class RecentVault(val path: Path) {
    val name: String
        get() = path.fileName?.toString()?.takeIf { it.isNotBlank() } ?: path.toString()
}

/** Remembers the recent vaults between launches. */
interface RecentVaultsStore {
    /** The vaults to show on the start screen, most recent first. */
    fun load(): List<Path>

    /** Replaces the remembered list with [vaults]. */
    fun save(vaults: List<Path>)
}

/** Keeps the recent vaults for this session only: the default, and what a test scripts. */
class InMemoryRecentVaultsStore(initial: List<Path> = emptyList()) : RecentVaultsStore {
    private var vaults: List<Path> = initial.toList()

    override fun load(): List<Path> = vaults

    override fun save(vaults: List<Path>) {
        this.vaults = vaults.toList()
    }
}

/**
 * Stores the recent vaults as a `java.util.Properties` file, one `vault.N` key per entry, most
 * recent first.
 *
 * The file is plain text under the user's application-data directory (see
 * [defaultRecentVaultsFile]), so the list survives a restart without adding a persistence
 * dependency and anyone can inspect or clear it by hand. An unreadable, malformed or absent file is
 * an empty list: a start screen with no history beats a window that will not open.
 */
class PropertiesRecentVaultsStore(private val file: Path) : RecentVaultsStore {
    override fun load(): List<Path> = try {
        if (!Files.isRegularFile(file)) {
            emptyList()
        } else {
            val properties = Properties()
            Files.newInputStream(file).use(properties::load)
            // Keys are read in order rather than counted, so a gap a user left while editing the
            // file skips one entry instead of hiding the rest.
            val vaults = mutableListOf<Path>()
            var index = 1
            while (true) {
                val value = properties.getProperty("$VAULT_KEY_PREFIX$index")?.trim()
                if (value == null) break
                if (value.isNotEmpty()) {
                    try {
                        vaults.add(Paths.get(value).toAbsolutePath().normalize())
                    } catch (_: InvalidPathException) {
                        // A hand-edited line that is no longer a path is skipped, not fatal.
                    }
                }
                index += 1
            }
            vaults
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    override fun save(vaults: List<Path>) {
        val properties = Properties()
        vaults.forEachIndexed { index, vault ->
            properties.setProperty("$VAULT_KEY_PREFIX${index + 1}", vault.toString())
        }
        file.parent?.let { Files.createDirectories(it) }
        Files.newOutputStream(file).use { output ->
            properties.store(output, "Onyx recent vaults, most recent first.")
        }
    }

    private companion object {
        const val VAULT_KEY_PREFIX = "vault."
    }
}

/**
 * The file the desktop app keeps its recent vaults in: `recent-vaults.properties` inside the
 * per-user application-data directory of the platform.
 *
 * [ONYX_RECENT_VAULTS] points it at another file, which is how a launch keeps its history in a
 * scratch directory instead of the user's home — the same override convention as [ONYX_VAULT] and
 * the engine's own `ONYX_BIN`.
 */
fun defaultRecentVaultsFile(): Path {
    val override = System.getenv(ONYX_RECENT_VAULTS).orEmpty().trim()
    if (override.isNotEmpty()) return Paths.get(override).toAbsolutePath().normalize()

    val home = Paths.get(System.getProperty("user.home").orEmpty())
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val directory = when {
        os.startsWith("windows") ->
            Paths.get(System.getenv("APPDATA") ?: home.resolve("AppData/Roaming").toString())
                .resolve("Onyx")

        os.startsWith("mac") -> home.resolve("Library/Application Support/Onyx")

        else -> Paths.get(System.getenv("XDG_DATA_HOME") ?: home.resolve(".local/share").toString())
            .resolve("onyx")
    }
    return directory.resolve("recent-vaults.properties")
}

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
 * Owns the state of the single desktop window: the start screen while no vault is open, and the
 * engine session of the vault that is.
 *
 * It holds one [OnyxClient] over the session opened by [EngineSessionFactory]. The client is created
 * by [start] and closed by [close], [closeVault] or by the next open; nothing else creates or closes
 * one.
 *
 * **Recent vaults.** A vault that opens successfully is remembered through [RecentVaultsStore],
 * newest first and without duplicates, so the start screen can offer it on the next launch. Only a
 * path that really opened is recorded; a path that has disappeared stays listed and reports itself
 * in [error] when clicked, and [removeRecent] is how it goes away.
 *
 * **Threading.** Every engine call runs on [Dispatchers.IO] inside a coroutine of [scope], which is
 * the UI scope, so the window never blocks on a query. Calls are serialized on the client and the
 * latest [generation] wins: a result that arrives after the user has selected another note, opened
 * another vault, refreshed, or closed the window is dropped instead of overwriting the current
 * state.
 *
 * **Unsaved drafts.** Only [save] and [cancelEdit] ever drop [draft]. While [editing] is on, the
 * pane is pinned to the note being edited: [select] does nothing, [refresh] re-reads the file but
 * never touches the draft, and [openVault], [openVaultAt], [createVault] and [closeVault] refuse
 * with a message instead of closing the session under it. The window close handler asks before
 * discarding, which is the one place the UI has to confirm. This is the simplest rule that cannot
 * lose text without saying so: navigation is simply deferred until the user picks Save or Cancel.
 */
class OnyxDesktopState(
    private val scope: CoroutineScope,
    private val engine: EngineSessionFactory,
    private val recent: RecentVaultsStore = InMemoryRecentVaultsStore(),
) {
    /** The vault path in the text field, seeded from [ONYX_VAULT]. */
    var vaultPath by mutableStateOf(System.getenv(ONYX_VAULT).orEmpty().trim())

    /** The vaults the start screen lists, most recent first. */
    var recentVaults by mutableStateOf<List<RecentVault>>(emptyList())
        private set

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

    init {
        // The start screen is readable before any engine session exists, so the file is read once
        // here rather than on every composition.
        recentVaults = recent.load().map(::RecentVault)
    }

    /**
     * Opens [vaultPath] as an engine session and lists its notes.
     *
     * A previous session is closed first, so at most one engine process exists at a time. A missing
     * binary, a rejected path or a dead engine ends here as [error] instead of an exception.
     */
    fun openVault() {
        if (refuseWhileEditing("opening another vault")) return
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
        start(vault, create = false)
    }

    /**
     * Opens [vault] as an engine session, for a folder picked in the start screen's chooser or one
     * of [recentVaults].
     *
     * A folder that has since disappeared is reported in [error] and left in [recentVaults]: the
     * start screen stays usable, and [removeRecent] is how the user drops it.
     */
    fun openVaultAt(vault: Path) {
        if (refuseWhileEditing("opening another vault")) return
        val normalized = vault.toAbsolutePath().normalize()
        if (!Files.isDirectory(normalized)) {
            error = "There is no vault directory at $normalized."
            return
        }
        start(normalized, create = false)
    }

    /**
     * Creates the folder [name] inside [parent] when it is not there yet and opens it as a vault.
     *
     * A brand-new vault with no notes is a valid vault: the engine lists nothing and that is an
     * empty list, not a failure. Creating it runs off the UI thread with the rest of the session.
     */
    fun createVault(parent: Path, name: String) {
        if (refuseWhileEditing("opening another vault")) return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            error = "Enter a name for the new vault."
            return
        }
        // A name is one folder, so it can never point at another directory or climb out of it.
        if (trimmed == "." || trimmed == ".." || trimmed.contains('/') || trimmed.contains('\\')) {
            error = "\"$trimmed\" is not a usable vault name."
            return
        }
        val base = parent.toAbsolutePath().normalize()
        if (!Files.isDirectory(base)) {
            error = "There is no folder at $base to create the vault in."
            return
        }
        start(base.resolve(trimmed), create = true)
    }

    /**
     * Closes the open session and returns the window to the start screen.
     *
     * The engine process is let go off the UI thread, and the vault stays in [recentVaults] so the
     * start screen can offer it again. An unsaved draft refuses the move, exactly like opening
     * another vault does.
     */
    fun closeVault() {
        if (refuseWhileEditing("leaving this vault")) return
        generation += 1
        val mine = generation
        busy = false
        val active = client
        client = null
        openedVault = null
        notes = emptyList()
        selected = null
        note = null
        backlinks = emptyList()
        backlinksError = null
        error = null
        clearEdit()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { active?.close() }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) error = describe(failure)
            }
        }
    }

    /** Drops [vault] from [recentVaults]; a path that no longer exists is removed the same way. */
    fun removeRecent(vault: Path) {
        val target = vault.toAbsolutePath().normalize()
        val remaining = recentVaults.filterNot { it.path == target }
        if (remaining.size == recentVaults.size) return
        recentVaults = remaining
        val paths = remaining.map { it.path }
        scope.launch { persistRecent(paths) }
    }

    /**
     * Opens the already-validated [vault], creating its directory first when [create] asks for it.
     *
     * The process is started and the first `list` runs on [Dispatchers.IO], so the window stays
     * usable while a cold engine parses the vault; the result is published only when [vault] is
     * still the session the user wants.
     */
    private fun start(vault: Path, create: Boolean) {
        val previous = client
        client = null
        vaultPath = vault.toString()
        val mine = begin()
        scope.launch {
            var created: OnyxClient? = null
            try {
                val listed = withContext(Dispatchers.IO) {
                    previous?.close()
                    if (create) Files.createDirectories(vault)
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
                // The start screen offers what actually opened, so only a live vault is recorded.
                recentVaults = (listOf(RecentVault(vault)) + recentVaults.filterNot { it.path == vault })
                    .take(MAX_RECENT_VAULTS)
                persistRecent(recentVaults.map { it.path })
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
     * Writes [paths] to the recent-vaults file off the UI thread.
     *
     * A failure is swallowed on purpose: a read-only application-data directory must not stop a
     * vault from opening, and the list still works for this session.
     */
    private suspend fun persistRecent(paths: List<Path>) {
        try {
            withContext(Dispatchers.IO) { recent.save(paths) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // See the KDoc: the recents are a convenience, not part of the vault.
        }
    }

    /**
     * Reports that the open draft blocks [action] and returns whether the action was refused.
     */
    private fun refuseWhileEditing(action: String): Boolean {
        if (!editing) return false
        // Opening another vault or leaving this one would drop the note being edited, and with it
        // the draft.
        error = "Save or cancel the body of ${selected?.title ?: "the note"} before $action."
        return true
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

    /** Leaves edit mode and forgets the draft; a save, a cancel or leaving the vault reaches here. */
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
