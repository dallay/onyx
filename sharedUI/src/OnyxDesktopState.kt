package com.dallay.onyx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EngineRequestException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.engine.GlobalSearchHit
import com.dallay.onyx.engine.LocalGraphOptions
import com.dallay.onyx.engine.LocalGraphResult
import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertySave
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.PropertyOperation
import com.dallay.onyx.engine.ShowResult
import com.dallay.onyx.engine.SnapshotEntry
import com.dallay.onyx.engine.TemplateProcessor
import com.dallay.onyx.engine.TemplatesConfig
import com.dallay.onyx.engine.TreeEntry
import com.dallay.onyx.engine.UnlinkedMention
import com.dallay.onyx.engine.ZkPrefixerConfig
import com.dallay.onyx.engine.ZkPrefixerProcessor
import com.dallay.onyx.engine.insertTemplateText
import com.dallay.onyx.engine.notesInPaneOrder
import com.dallay.onyx.engine.uniqueZkPrefix
import com.dallay.onyx.graphmodel.LocalNoteGraph
import com.dallay.onyx.graphmodel.WholeVaultQueryMatches
import com.dallay.onyx.graphmodel.WholeVaultFilters
import com.dallay.onyx.graphmodel.WholeVaultPicture
import com.dallay.onyx.graphmodel.VaultGraph
import com.dallay.onyx.graphmodel.fittedPositions
import com.dallay.onyx.graphmodel.localNoteGraph
import com.dallay.onyx.graphmodel.localNoteGraphPicture
import com.dallay.onyx.graphmodel.wholeVaultTimelapseNoteIndices
import com.dallay.onyx.graphmodel.wholeVaultTimelapseNotesPerSecond
import com.dallay.onyx.graphmodel.wholeVaultTimelapseRevealCount
import com.dallay.onyx.graphmodel.wholeVaultPicture
import com.dallay.onyx.recents.MAX_RECENT_VAULTS
import com.dallay.onyx.recents.RecentVault as SharedRecentVault
import com.dallay.onyx.recents.RecentVaultAvailability as SharedRecentVaultAvailability
import com.dallay.onyx.recents.decodeRecentVaults
import com.dallay.onyx.recents.encodeRecentVaults
import com.dallay.onyx.recents.recentVaultAvailability
import com.dallay.onyx.recents.recentVaultsAfterOpening
import com.dallay.onyx.recents.recentVaultsAfterRemoving
import com.dallay.onyx.recents.recentVaultsAfterRenaming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.math.ceil

/**
 * How many properties a note can hold and still open its Properties section expanded.
 *
 * A short block is the data the panel exists for, so it is shown; past this many keys the section
 * starts collapsed, because a wall of metadata would push the note itself off the first screen. The
 * user's own toggle always wins over this default (see [OnyxDesktopState.propertiesExpanded]).
 */
const val PROPERTIES_EXPANDED_MAX_KEYS: Int = 8

/**
 * How long the quick switcher waits after a keystroke before it asks the engine for matches.
 *
 * Long enough that typing a word is one request instead of one per character, short enough that the
 * palette still feels like it answers while the user types. It is a constant rather than a value
 * each composition decides, so a keystroke cannot choose a different pause than its neighbour.
 */
const val QUICK_SWITCHER_DEBOUNCE_MS: Long = 140L

/**
 * How long a closing window waits for the last recent-vaults write.
 *
 * Bounded on purpose: a file that cannot be written — a read-only application-data directory, a
 * volume that went away — must not hold quitting hostage. It is far longer than a small properties
 * file needs and short enough that a wedged write is not felt as a hang.
 */
private const val RECENTS_FLUSH_TIMEOUT_MS: Long = 2_000L
/** Time represented by one deterministic whole-vault timelapse frame. */
private const val WHOLE_VAULT_TIMELAPSE_FRAME_MS: Long = 16L

/**
 * One entry of the start screen's recent list: a folder the app opened before.
 *
 * It is this window's view of `sharedLogic`'s `RecentVault`, not a second copy of it. The label, its
 * fallback to the folder's own name, whether the name is the user's, the ordering, the deduplication
 * and the cap are all the shared rules (`com.dallay.onyx.recents`), which the desktop, Android and
 * the iOS launcher apply, so the same list cannot be read three ways. This type adds the one thing a
 * JVM host has and the others do not: the folder as a [Path], which is what the window opens, reveals
 * and compares.
 *
 * [path] is the vault itself and is never rewritten; [displayName] is the optional label the user
 * gave it and is the only part a rename touches.
 */
data class RecentVault(val path: Path, val displayName: String? = null) {
    /** The same entry as the shared model names it, which is where every rule about it lives. */
    internal fun shared(): SharedRecentVault = SharedRecentVault(path.toString(), displayName)

    /** The last segment of [path]: what the vault is called on disk. */
    val folderName: String get() = shared().folderName

    /** The label a row shows: the display name if the user set one, else [folderName]. */
    val name: String get() = shared().name

    /** Whether [name] is a name the user chose rather than the folder's own. */
    val hasCustomName: Boolean get() = shared().hasCustomName
}

/**
 * The same row as this window keeps it: the folder back as the [Path] the window opens.
 *
 * The text came from a `Path.toString()`, so reading it back is lossless, and the normalisation is
 * the one every other path in this file takes before it is compared.
 */
private fun SharedRecentVault.toDesktopVault(): RecentVault = RecentVault(
    path = Paths.get(path).toAbsolutePath().normalize(),
    displayName = displayName,
)

/**
 * What the sidebar can say about a remembered vault without touching it.
 *
 * The states are `sharedLogic`'s, and only its: `Available` is the only one a vault can be opened
 * from, and the rule that turns what a host observed about a folder into one of the three
 * (`recentVaultAvailability`) is shared too, so a folder that moved or lost its permissions does not
 * look like one that would open on any host. The alias keeps the name the screen and its tests read.
 */
typealias RecentVaultAvailability = SharedRecentVaultAvailability

/** Remembers the recent vaults between launches. */
interface RecentVaultsStore {
    /** The vaults to show on the start screen, most recent first. */
    fun load(): List<Path>

    /** The store for graph settings, which defaults to session-only storage. */
    val graphPreferencesStore: GraphPreferencesStore
        get() = InMemoryGraphPreferencesStore()

    /** Replaces the remembered list with [vaults]. */
    fun save(vaults: List<Path>)

    /**
     * The entries as stored, display names included.
     *
     * A store that only knows paths answers with the paths alone, so the display name stays an
     * addition a store can ignore rather than a requirement every implementation must carry.
     */
    fun loadEntries(): List<RecentVault> = load().map(::RecentVault)

    /** Replaces the remembered entries, display names included. */
    fun saveEntries(vaults: List<RecentVault>) = save(vaults.map { it.path })
}

/** Waits for the next frame of a graph timelapse; the owning coroutine cancels playback. */
fun interface GraphTimelapseClock {
    suspend fun awaitNextFrame()
}

private data class WholeVaultTimelapseFrame(
    val elapsedMillis: Long,
    val revealCount: Int,
    val visibleIndices: Set<Int>,
    val positions: FloatArray,
    val filters: WholeVaultFilters,
    val queryMatches: List<WholeVaultQueryMatches>,
)

/** Keeps the recent vaults for this session only: the default, and what a test scripts. */
class InMemoryRecentVaultsStore(
    initial: List<Path> = emptyList(),
    override val graphPreferencesStore: GraphPreferencesStore = InMemoryGraphPreferencesStore(),
) : RecentVaultsStore {
    private var entries: List<RecentVault> = initial.map(::RecentVault)

    override fun load(): List<Path> = entries.map { it.path }

    /**
     * Replaces the paths while keeping the display name of every vault that stays.
     *
     * Dropping the names here would make a rename vanish on the next open for no reason the caller
     * asked for, so the list is matched by path rather than rebuilt.
     */
    override fun save(vaults: List<Path>) {
        val known = entries.associateBy { it.path }
        entries = vaults.map { path -> known[path] ?: RecentVault(path) }
    }

    override fun loadEntries(): List<RecentVault> = entries

    override fun saveEntries(vaults: List<RecentVault>) {
        entries = vaults.toList()
    }
}

/**
 * Stores the recent vaults as a `java.util.Properties` file, one `vault.N` path per entry with an
 * optional `name.N` display name beside it, most recent first.
 *
 * The format and its reader/writer are `sharedLogic`'s (`encodeRecentVaults` / `decodeRecentVaults`),
 * so this class is only the file: which file, and the `Path` each entry needs when it comes back. The
 * file is plain text under the host's application-data directory (`defaultRecentVaultsFile` on
 * desktop, `filesDir` on Android), so the list survives a restart without adding a persistence
 * dependency and anyone can inspect or clear it by hand. An unreadable, malformed or absent file is
 * an empty list: a start screen with no history beats a window that will not open. A file written
 * before display names existed still loads, with the folder names.
 */
class PropertiesRecentVaultsStore(private val file: Path) : RecentVaultsStore {
    override val graphPreferencesStore: GraphPreferencesStore = PropertiesGraphPreferencesStore(
        file.resolveSibling("${file.fileName ?: "recent-vaults"}.graph-preferences.properties"),
    )

    override fun load(): List<Path> = loadEntries().map { it.path }

    override fun loadEntries(): List<RecentVault> = try {
        if (!Files.isRegularFile(file)) {
            emptyList()
        } else {
            // A properties file is Latin-1, and everything the shared codec writes outside printable
            // ASCII it writes as an escape, so the bytes are the same text either way.
            val text = String(Files.readAllBytes(file), Charsets.UTF_8)
            decodeRecentVaults(text).mapNotNull { entry ->
                try {
                    entry.toDesktopVault()
                } catch (_: InvalidPathException) {
                    // A hand-edited line that is no longer a path is skipped, not fatal.
                    null
                }
            }
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    override fun save(vaults: List<Path>) {
        val known = loadEntries().associateBy { it.path }
        saveEntries(vaults.map { path -> known[path] ?: RecentVault(path) })
    }

    override fun saveEntries(vaults: List<RecentVault>) {
        // Only a name the user chose is written, so a folder renamed on disk keeps showing through
        // until the user overrides it; that rule is the codec's.
        val text = encodeRecentVaults(vaults.map { it.shared() })
        file.parent?.let { Files.createDirectories(it) }
        Files.write(file, text.toByteArray(Charsets.UTF_8))
    }
}

/**
 * The Properties panel's inline editor: the row it belongs to and what is typed in it.
 *
 * One open editor covers the four edits the panel makes — changing a value, adding a key with its
 * type, renaming a key and naming a new one — because they are one interaction with the same two
 * controls. [value] is the row the draft belongs to, or `null` while the key being written is a new
 * one or while the editor is renaming: a row the note already has keeps its type, and a new key has
 * none to keep.
 */
data class PropertyEditor(
    /** The key of the row being edited; empty while a new key is still to be named. */
    val key: String,
    /** Whether this row is a new key rather than one the note already has. */
    val adding: Boolean,
    /** The value the row held when the editor opened, or `null` while adding or renaming. */
    val value: NotePropertyValue?,
    /** What the value field holds. */
    val draft: String,
    /** What the key field holds; only a new row's key, or a rename, can be typed into. */
    val keyDraft: String = key,
    /** Whether this editor renames the row's key rather than edits its value. */
    val renaming: Boolean = false,
    /** The type a new row is added as; Date rows require a value before they can be staged. */
    val addType: PropertyType = PropertyType.Text,
)

/**
 * Opens the engine session of one vault.
 *
 * [OnyxDesktopState] takes one of these instead of starting its own process, so a test can drive
 * the window's state with a scripted transport and each host can serve its vault its own way: the
 * desktop window spawns one `onyx serve` child process per opened vault (`serveEngineSessions`),
 * and Android answers over the in-process JNI bridge it already ships.
 */
fun interface EngineSessionFactory {
    /** Returns a client for the engine that serves [vault], starting it if it is not running. */
    fun open(vault: Path): OnyxClient

    /**
     * A raw transport for the whole-vault queries, or `null` when this host has none.
     *
     * The whole-vault commands (`graph-all` and `layout`) are newer than the payload types
     * `sharedLogic`'s client declares, and that module is not part of this change, so the screen asks
     * the host for a transport and speaks those two commands over it
     * ([com.dallay.onyx.WholeVaultEngine]). It is a second session of the same engine and not a
     * second engine: the host already knows how to start one, which is why this is the host's method
     * and not a process the window spawns itself.
     *
     * A host that cannot open one keeps everything else it has. The screen then says the whole-vault
     * graph is unavailable here instead of drawing an empty picture, so an unsupported host is a
     * sentence rather than a bug.
     */
    fun openWholeVault(vault: Path): EngineTransport? = null
}

/**
 * Which of the note pane's views is on screen.
 *
 * The pane reads one note either way; the mode only decides whether it draws the note's document, the
 * neighbourhood around it, or the whole vault — so tabs, the editor and the Properties section are
 * untouched by it. The whole-vault view is the one that is not about the selected note at all, which
 * is why opening a note from it goes back to [Document].
 */
enum class NotePaneMode {
    /** The note itself: title, properties, body and links. */
    Document,

    /** The note in the middle of the notes it links to and the notes that link to it. */
    Graph,

    /** The whole vault as one picture, laid out by the engine; not about the selected note at all. */
    WholeVault,
}

/** One request to move the note body's scroll position to a heading line. */
internal data class OutlineJumpRequest(val path: String, val line: Int, val sequence: Int)

/** A read-only deck made from one note's Markdown body. */
internal data class SlidePresentation(
    val path: String,
    val title: String,
    val slides: List<String>,
    val index: Int,
)

/**
 * Owns the state of the single desktop window: the start screen while no vault is open, and the
 * engine session of the vault that is.
 *
 * It holds one active [OnyxClient] over the session opened by [EngineSessionFactory]. The client is
 * created by [start] and closed by [close], [closeVault] or by the next successful open; nothing
 * else creates or closes one.
 *
 * **Recent vaults.** A vault that opens successfully is remembered through [RecentVaultsStore],
 * newest first and without duplicates, so the start screen can offer it on the next launch. Only a
 * path that really opened is recorded; a path that has disappeared stays listed, reports itself in
 * [error] when clicked and is marked in [recentAvailability], and [removeRecent] is how it goes
 * away. [renameRecent] changes the label the sidebar shows and nothing on disk.
 *
 * Those rules — the order, the deduplication by normalised path, the cap, the label and its
 * fallback, the availability states and the file format — are `sharedLogic`'s
 * (`com.dallay.onyx.recents`), because the iOS launcher cannot link this module and a second
 * transcription of them in Swift would drift. What stays here is the window's: when a vault is
 * recorded, which file the list is written to, and the `Path` each row opens.
 *
 * **When the list is on disk.** Every change to it is published, then written off the UI thread,
 * one write after another, so a slower older snapshot cannot overwrite a newer one. Both ends can
 * wait for that write instead of guessing: [awaitRecentVaultsPersisted] is the seam a test uses to
 * read the file straight after an action, and [close] waits for it, bounded, so the vault opened a
 * moment before quitting is still there on the next launch.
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
 *
 * **Tabs.** [tabs] holds the notes the pane has open, left to right, and [selected] is always the
 * active one: the pane reads the same property it always did. [select] opens a note in a new tab or
 * focuses the tab that already holds it, [closeTab] activates a neighbour, and closing the last tab
 * clears the selection so the pane returns to its empty state. Closing the tab of the edited note
 * goes through the draft rule above instead of dropping the text.
 *
 * **Creating and jumping.** [createNote] writes a new note through the engine and opens it, so the
 * vault is the only place the note ever lives; a blank title is refused in [createError] before any
 * request, and a title another note already has is not an error because the engine names the new
 * file `<name> 1.md` instead of replacing the one already there. The quick switcher ([openQuickSwitcher], [updateQuickSwitcherQuery]) asks the engine's
 * own `search` behind a short debounce, and only the newest query may publish: a slow answer for a
 * query the user already left is dropped instead of filling the list.
 *
 * **Properties.** A note's frontmatter is published with its `show` payload, so the pane's
 * Properties section is expanded or collapsed per note: [propertiesExpanded] answers the current
 * state and [toggleProperties] remembers the user's choice for the session.
 */
class OnyxDesktopState(
    private val scope: CoroutineScope,
    private val engine: EngineSessionFactory,
    private val recent: RecentVaultsStore = InMemoryRecentVaultsStore(),
    /**
     * What the vault field starts with.
     *
     * The host decides it — the desktop window reads `ONYX_VAULT` for a launch that pre-fills one,
     * and Android passes the app-private vault it seeded — so the state itself reads no
     * environment and behaves the same on every host.
     */
    initialVaultPath: String = "",
    private val timelapseClock: GraphTimelapseClock = GraphTimelapseClock {
        delay(WHOLE_VAULT_TIMELAPSE_FRAME_MS)
    },
) {
    private val graphPreferencesStore = recent.graphPreferencesStore

    /** The vault path in the text field, seeded from the host. */
    var vaultPath by mutableStateOf(initialVaultPath.trim())

    /** The vaults the start screen lists, most recent first. */
    var recentVaults by mutableStateOf<List<RecentVault>>(emptyList())
        private set

    /**
     * What the sidebar can say about each remembered vault, keyed by its path.
     *
     * A path is absent until it has been checked, and the check runs off the UI thread, so a slow
     * or unreachable volume cannot delay the window. A vault that is not here is still listed: the
     * sidebar shows it as unavailable, and removing it is the user's decision.
     */
    var recentAvailability by mutableStateOf<Map<Path, RecentVaultAvailability>>(emptyMap())
        private set

    /** The vault the open client serves, or `null` while no vault is open. */
    var openedVault by mutableStateOf<Path?>(null)
        private set

    /** The notes of the open vault, in the one shared order: title without case, then path. */
    var notes by mutableStateOf<List<NoteRef>>(emptyList())
        private set

    var selected by mutableStateOf<NoteRef?>(null)
        private set

    /**
     * The notes open in the pane, left to right.
     *
     * [selected] is always the active tab's note while any tab is open, so the rest of the window
     * keeps reading the one property it always read; closing the last tab clears both.
     */
    var tabs by mutableStateOf<List<NoteRef>>(emptyList())
        private set

    /** Whether a workspace snapshot is being read or written. */
    var workspaceBusy by mutableStateOf(false)
        private set

    /** Success message from the last workspace action. */
    var workspaceNotice by mutableStateOf<String?>(null)
        private set

    /** Error from the last workspace action. */
    var workspaceError by mutableStateOf<String?>(null)
        private set

    private var workspaceGeneration = 0
    private var pendingWorkspacePaneMode: NotePaneMode? = null
    private var pendingWorkspacePath: String? = null

    /** The position of the active tab in [tabs], or `-1` when no tab is open. */
    val activeTabIndex: Int
        get() = selected?.let { active -> tabs.indexOfFirst { it.path == active.path } } ?: -1

    /** The `show` payload of [selected], or `null` while it loads or when it could not be read. */
    var note by mutableStateOf<ShowResult?>(null)
        private set

    /** Top-level Markdown headings for the note currently shown in the document pane. */
    var outlineHeadings by mutableStateOf<List<MarkdownOutlineHeading>>(emptyList())
        private set

    /** The read-only slide deck currently presented, or `null` when presentation mode is closed. */
    internal var slidePresentation by mutableStateOf<SlidePresentation?>(null)
        private set

    /** Number of slides in the current note's parsed body, or zero when it has none. */
    var slideCount by mutableStateOf(0)
        private set

    /** The latest outline navigation request, or `null` when the outline has not requested a jump. */
    internal var outlineJumpRequest by mutableStateOf<OutlineJumpRequest?>(null)
        private set

    private var outlineJumpSequence = 0

    /** The notes whose relationships point at [selected]. */
    var backlinks by mutableStateOf<List<Backlink>>(emptyList())
        private set

    /** Notes whose prose mentions [selected]'s title or aliases without a wikilink. */
    var unlinkedMentions by mutableStateOf<List<UnlinkedMention>>(emptyList())
        private set

    /**
     * Whether the create-note form is on screen.
     *
     * The form belongs to the state rather than to the window, so opening it, refusing a blank
     * title and closing it on success are all testable without a composition: [beginCreate] opens
     * it, [cancelCreate] drops it and a [createNote] that succeeds closes it.
     */
    var creating by mutableStateOf(false)
        private set

    /** Whether a create request for the form on screen is running. */
    var createBusy by mutableStateOf(false)
        private set

    /** Why the form refused the last attempt or the engine rejected it, already described. */
    var createError by mutableStateOf<String?>(null)
        private set

    /** Whether the quick switcher palette is on screen. */
    var quickSwitcherOpen by mutableStateOf(false)
        private set

    /** What the user typed into the palette; [updateQuickSwitcherQuery] is the only writer. */
    var quickSwitcherQuery by mutableStateOf("")
        private set

    /** The notes the last answered search returned, in the shared vault order. */
    var quickSwitcherResults by mutableStateOf<List<NoteRef>>(emptyList())
        private set

    /** The index of the highlighted row in [quickSwitcherResults]. */
    var quickSwitcherSelection by mutableStateOf(0)
        private set

    /** Whether the palette is waiting for the answer to the query on screen. */
    var quickSwitcherBusy by mutableStateOf(false)
        private set

    /** Why the palette's last search failed, if it failed at all. */
    var quickSwitcherError by mutableStateOf<String?>(null)
        private set

    /** Whether the global-search workspace is selected in the sidebar or compact pane. */
    var globalSearchOpen by mutableStateOf(false)
        private set

    /** The query currently displayed by global search; not written to the vault or preferences. */
    var globalSearchQuery by mutableStateOf("")
        private set

    /** Global-search results in the order returned by the engine. */
    var globalSearchResults by mutableStateOf<List<GlobalSearchHit>>(emptyList())
        private set

    /** Warnings attached to the latest global-search snapshot. */
    var globalSearchWarnings by mutableStateOf<List<String>>(emptyList())
        private set

    /** Whether the current global-search query is waiting for its answer. */
    var globalSearchBusy by mutableStateOf(false)
        private set

    /** Why the last global-search query failed, if it failed. */
    var globalSearchError by mutableStateOf<String?>(null)
        private set

    /** Whether the command palette is on screen. */
    var commandPaletteOpen by mutableStateOf(false)
        private set

    /** What the user typed into the command palette; [updateCommandPaletteQuery] is the only writer. */
    var commandPaletteQuery by mutableStateOf("")
        private set

    /** The index of the highlighted command in the palette's visible list. */
    var commandPaletteSelection by mutableStateOf(0)
        private set

    /** Bumped by every keystroke and every close, so only the current query may publish. */
    private var quickSwitcherGeneration = 0

    /** The search waiting out the debounce, so the next keystroke can replace it. */
    private var quickSwitcherJob: Job? = null

    /** Bumped by each global-search query and close, so an older answer cannot replace a newer one. */
    private var globalSearchGeneration = 0

    /** The global-search request waiting out the typing debounce. */
    private var globalSearchJob: Job? = null

    /**
     * Which view of the note pane is on screen: the document, or the local graph.
     *
     * It is one switch for the pane rather than one per note, because it is how the user reads, not
     * a property of a note: the choice survives selecting another note and switching tabs.
     */
    var notePaneMode by mutableStateOf(NotePaneMode.Document)
        private set

    /** Whether the rename dialog is on screen. */
    var renaming by mutableStateOf(false)
        private set

    /**
     * The note the rename dialog is editing, or `null` while it is closed.
     *
     * Kept by path rather than as free text: the dialog is seeded from this note's current title,
     * and the request names it, so what the user renames is always what the dialog says it is.
     */
    var renameTarget by mutableStateOf<NoteRef?>(null)
        private set

    /** Whether a rename request is running. */
    var renameBusy by mutableStateOf(false)
        private set

    /** Why the rename dialog refused the last attempt or the engine rejected it, already described. */
    var renameError by mutableStateOf<String?>(null)
        private set

    /**
     * The quiet notice the last rename left behind, or `null` before the first one.
     *
     * A rename moves the file and rewrites the notes that linked to it, so the notice is the one
     * place that says what happened: the new title and how many notes followed it. It is a strip,
     * never a dialog, because the rename already succeeded and the user is looking at the note.
     */
    var renameNotice by mutableStateOf<String?>(null)
        private set

    /** The neighbourhood [selected] is drawn at the centre of, or `null` while it loads or failed. */
    var graph by mutableStateOf<LocalNoteGraph?>(null)
        private set

    /** The depth and link directions used by the next local-graph query. */
    var localGraphOptions by mutableStateOf(LocalGraphOptions())
        private set

    /** Filters and color groups saved independently for the local graph. */
    var localGraphFilters by mutableStateOf(WholeVaultFilters())
        private set

    private var localGraphOptionsChangedBeforeOpen = false
    private var localGraphFiltersChangedBeforeOpen = false
    private var wholeVaultFiltersChangedBeforeOpen = false

    private val localGraphStateLock = Any()

    /** Advanced queries successfully applied to the current local graph. */
    var localGraphQueryMatches by mutableStateOf<List<WholeVaultQueryMatches>>(emptyList())
        private set

    /** Failures for individual advanced local-graph queries, keyed by their submitted text. */
    var localGraphQueryErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Whether the active client's batch of advanced local-graph queries is still running. */
    var localGraphQueryBusy by mutableStateOf(false)
        private set

    private var localGraphAppliedSearchQuery = ""
    private var localGraphSource: LocalGraphResult? = null
    private var localGraphQueryGeneration = 0
    private var localGraphQueryJob: Job? = null

    /** Why the last graph-preferences write failed, if it failed at all. */
    var graphPreferencesError by mutableStateOf<String?>(null)
        private set

    /** Why the graph pane is empty although a note is selected, if the query failed at all. */
    var graphError by mutableStateOf<String?>(null)
        private set

    /**
     * Whether the graph of the current note is being read.
     *
     * Separate from [busy] on purpose: the graph has its own query and its own generation, so a slow
     * neighbourhood never holds up the note it belongs to and a stale answer is dropped on its own
     * rather than against the note's.
     */
    var graphBusy by mutableStateOf(false)
        private set

    /**
     * The whole vault as one picture, or `null` until it has been read and laid out.
     *
     * The picture is published as it comes to rest, not once at the end: the layout arrives in
     * chunks, so the pane draws the notes immediately and lets them settle while the user watches.
     * Once the simulation is done this stops changing, which is what lets the canvas stop drawing.
     */
    var wholeVault by mutableStateOf<WholeVaultPicture?>(null)
        private set

    /** The options that project the cached whole-vault source into [wholeVault]. */
    var wholeVaultFilters by mutableStateOf(WholeVaultFilters())
        private set

    /** The main search query whose results are currently applied to the whole-vault picture. */
    private var wholeVaultAppliedSearchQuery = ""

    /** The successful advanced queries used to project the current whole-vault picture. */
    var wholeVaultQueryMatches by mutableStateOf<List<WholeVaultQueryMatches>>(emptyList())
        private set

    /** Failures for individual advanced whole-vault queries, keyed by their submitted text. */
    var wholeVaultQueryErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Whether the active client's batch of advanced graph queries is still running. */
    var wholeVaultQueryBusy by mutableStateOf(false)
        private set

    /** Whether the whole-vault timelapse is advancing. */
    var wholeVaultTimelapsePlaying by mutableStateOf(false)
        private set

    /** Deterministic playhead elapsed time; each clock frame advances by a fixed interval. */
    var wholeVaultTimelapseElapsedMillis by mutableStateOf(0L)
        private set

    /** Number of notes revealed by the whole-vault timelapse. */
    var wholeVaultTimelapseRevealCount by mutableStateOf(0)
        private set

    /** Visible whole-vault note indices, or `null` when the timelapse is not filtering the graph. */
    var wholeVaultTimelapseVisibleNoteIndices by mutableStateOf<Set<Int>?>(null)
        private set

    /** The full graph and its fitted note positions, retained so filters never need another query. */
    private var wholeVaultSource: VaultGraph? = null
    private var wholeVaultPositions = FloatArray(0)

    /** Why the whole-vault picture could not be drawn, already described for a human. */
    var wholeVaultError by mutableStateOf<String?>(null)
        private set

    /** What the whole-vault query is doing, or `null` when it is not running. */
    internal var wholeVaultProgress by mutableStateOf<WholeVaultProgress?>(null)
        private set

    /** Whether the whole vault is being read or laid out. */
    val wholeVaultBusy: Boolean get() = wholeVaultProgress != null

    /** The last failure, already described for a human; rendered as an inline banner. */
    var error by mutableStateOf<String?>(null)
        private set

    /** Why the backlinks panel is empty although a note is selected, if it failed at all. */
    var backlinksError by mutableStateOf<String?>(null)
        private set

    /** Whether the selected note's unlinked mentions are still being read. */
    var unlinkedMentionsBusy by mutableStateOf(false)
        private set

    /** Why the unlinked-mentions section is empty although a note is selected, if it failed. */
    var unlinkedMentionsError by mutableStateOf<String?>(null)
        private set

    /** Whether a query of the current [generation] is still running. */
    var busy by mutableStateOf(false)
        private set

    /** Whether today's note is being read or created. */
    var dailyNoteBusy by mutableStateOf(false)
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

    /**
     * The caret or selection the editor's text field reports for [draft], as `first..last`
     * inclusive over the characters, where `first == last` is the caret.
     *
     * It lives beside the draft because a format command — from the keyboard or the toolbar — has
     * to know where the user was standing, and the field reports it here so a command can answer
     * the new text and the new caret together. [startEdit] seeds it and [clearEdit] clears it.
     */
    var draftSelection by mutableStateOf(0..0)

    /** The slash token under the draft caret, or `null` when the slash menu is closed. */
    var slashCommandContext by mutableStateOf<SlashCommandContext?>(null)
        private set

    /** The highlighted row in [slashCommandOptions], or zero when no menu is open. */
    var slashCommandSelection by mutableStateOf(0)
        private set

    /** Whether microphone start or stop is still running. */
    var audioRecordingBusy by mutableStateOf(false)
        private set

    /** Why this host could not start or finish the last recording. */
    var audioRecordingError by mutableStateOf<String?>(null)
        private set

    /** Whether the editor currently owns a microphone capture session. */
    val audioRecording: Boolean get() = audioRecordingSession != null

    private var audioRecordingSession: AudioRecordingSession? = null
    private var audioRecordingRelativePath: String? = null
    private val pendingAudioPaths = mutableListOf<String>()
    private var audioRecordingGeneration = 0

    /** Whether the editor's template selector is open. */
    var templateDialogOpen by mutableStateOf(false)
        private set

    /** Whether the selector is showing its folder and date/time format settings. */
    var templateSettingsOpen by mutableStateOf(false)
        private set

    /** The vault's configured template folder and date/time formats. */
    var templatesConfig by mutableStateOf(TemplatesConfig())
        private set

    /** The available templates, as vault-relative paths in display order. */
    var templatePaths by mutableStateOf<List<String>>(emptyList())
        private set

    /** Whether the selector is loading its list or a selected template. */
    var templateBusy by mutableStateOf(false)
        private set

    /** Whether the settings form is being saved. */
    var templateSaving by mutableStateOf(false)
        private set

    /** Why the last template load, read or configuration save failed. */
    var templateError by mutableStateOf<String?>(null)
        private set

    /** Whether the ZK Prefixer settings dialog is open. */
    var zkPrefixerSettingsOpen by mutableStateOf(false)
        private set

    /** The editable ID format and optional template path in the ZK Prefixer settings dialog. */
    var zkPrefixerFormat by mutableStateOf("YYYYMMDDHHmm")
        private set
    var zkPrefixerTemplate by mutableStateOf<String?>(null)
        private set
    var zkPrefixerTemplates by mutableStateOf<List<String>>(emptyList())
        private set

    /** Whether the ZK Prefixer configuration is being loaded or saved. */
    var zkPrefixerSettingsBusy by mutableStateOf(false)
        private set

    /** Why the ZK Prefixer configuration could not be loaded or saved. */
    var zkPrefixerSettingsError by mutableStateOf<String?>(null)
        private set

    /** What [startEdit] put in [draft], so an untouched editor is not reported as unsaved. */
    private var seededDraft = ""

    private var dismissedSlashCommand: Pair<String, SlashCommandContext>? = null

    /** The path of the note [draft] belongs to, or `null` while nothing is being edited. */
    private var editedPath: String? = null

    private var savedTemplatesConfig = TemplatesConfig()
    private var templateConfigVaultPath: Path? = null
    private var templateGeneration = 0
    private var zkPrefixerGeneration = 0

    /** Whether [draft] holds text that has not reached the file yet. */
    val hasUnsavedDraft: Boolean get() = editing && draft != seededDraft

    /** Editor commands matching the slash query and available in the current window context. */
    internal val slashCommandOptions: List<PaletteCommand>
        get() {
            val context = slashCommandContext ?: return emptyList()
            val available = commandPaletteCommands().associateBy { it.spec.id }
            return slashCommandResults(context.query).mapNotNull { result ->
                available[result.id]?.let { command ->
                    command.copy(spec = command.spec.copy(title = result.title))
                }
            }
        }

    /**
     * The Properties sections the user opened or closed, by note path; a path that is absent here
     * follows the default of [propertiesExpanded].
     *
     * Keyed by path so the choice is per note and lasts for the session, including across tab
     * switches and reopening the vault.
     */
    private var propertiesExpansion by mutableStateOf<Map<String, Boolean>>(emptyMap())

    /**
     * The tag the notes list is filtered to, or `null` while it shows every note of the vault.
     *
     * Chosen from the Tags section of the notes pane ([toggleTagFilter]); choosing the tag that is
     * already active is how the filter comes off, and [clearTagFilter] is the explicit way out.
     * Closing the vault clears it with everything else the vault screen holds.
     */
    var selectedTag by mutableStateOf<String?>(null)
        private set

    /** Whether the notes pane is showing only paths in the vault's starred manifest. */
    var starredFilterEnabled by mutableStateOf(false)
        private set

    /** Why the current note's starred state could not be written. */
    var starredError by mutableStateOf<String?>(null)
        private set

    /** Whether the Tags section of the notes pane is expanded; the user's choice for the session. */
    var tagsExpanded by mutableStateOf(true)
        private set

    /** The notes whose paths appear in the vault's starred manifest. */
    val starredNotes: List<NoteRef>
        get() = notes.filter { it.starred }

    /** The notes the pane lists after its optional tag and starred filters. */
    val visibleNotes: List<NoteRef>
        get() {
            val tagged = selectedTag?.let { notesTagged(notes, it) } ?: notes
            return if (starredFilterEnabled) tagged.filter { it.starred } else tagged
        }

    /**
     * The Properties row the inline editor is open on, or `null` when no row is being edited.
     *
     * It is one editor for the whole panel: editing a row, adding a key, renaming one and removing
     * one are the same interaction with the same two controls, so opening a second one is not a
     * state the panel can be in.
     */
    var propertyEditor by mutableStateOf<PropertyEditor?>(null)
        private set

    /**
     * The rows the panel has staged and not applied yet, in the order they were staged.
     *
     * A staged row is a local draft — the note on disk only changes when [applyProperties] sends
     * the rows as one `set-properties` batch and the engine accepts it. Removing a row is not
     * staged: it writes at once, the way it always has, and takes the row's staged edits with it.
     * The drafts belong to the note they were staged on; selecting another note, closing the vault
     * and an applied batch all clear them.
     */
    var propertyDrafts by mutableStateOf<List<PropertyRowDraft>>(emptyList())
        private set

    /**
     * Why the last property edit was refused, already described: the panel's own sentence when it
     * refused to send the draft, the engine's words when it refused the write.
     *
     * It is cleared by opening another editor, by cancelling and by a save that lands, and never by
     * a refresh: a refusal stays on screen while the user reads it.
     */
    var propertyError by mutableStateOf<String?>(null)
        private set

    /** Whether a property request is running, so the row's controls cannot send it twice. */
    var propertyBusy by mutableStateOf(false)
        private set

    /**
     * The structure of the open vault, as the engine's `tree` command answered it: every folder —
     * empty ones included — and every `.md` file, each with its vault-relative path.
     *
     * It is read when the vault opens, again by [refresh], and after every mutation the explorer
     * makes, because a create, a move or a trash is exactly when the structure changes. The rows
     * the pane draws come from this and from [notes] together (see `vaultTreeRows`): the structure
     * says what exists, the listing says what each note is called.
     */
    var vaultEntries by mutableStateOf<List<TreeEntry>>(emptyList())
        private set

    /** A short confirmation after Markdown files have been copied into this vault. */
    var importNotice by mutableStateOf<String?>(null)
        private set

    /** The vault-relative path of the note-creation form's target folder, or `null` while closed. */
    var creatingNoteFolder by mutableStateOf<String?>(null)
        private set

    /** Whether a `new-note` request for the form on screen is running. */
    var createNoteInBusy by mutableStateOf(false)
        private set

    /** Why the note-creation form refused the last attempt or the engine rejected it. */
    var createNoteInError by mutableStateOf<String?>(null)
        private set

    /** The vault-relative path of the folder-creation form's parent, or `null` while closed. */
    var creatingFolderParent by mutableStateOf<String?>(null)
        private set

    /** Whether a `new-folder` request for the form on screen is running. */
    var createFolderBusy by mutableStateOf(false)
        private set

    /** Why the folder-creation form refused the last attempt or the engine rejected it. */
    var createFolderError by mutableStateOf<String?>(null)
        private set

    /** Whether the tree's rename-or-move dialog is on screen. */
    var moving by mutableStateOf(false)
        private set

    /**
     * The vault-relative path the tree dialog is renaming or moving, or `null` while it is closed.
     *
     * Kept as a path rather than a free text: the dialog is seeded from this path, and the request
     * names it, so what the user moves is always what the dialog says it is.
     */
    var moveTarget by mutableStateOf<String?>(null)
        private set

    /**
     * Whether the open tree dialog renames — one name, inside the folder it is in — or moves.
     *
     * Both are the engine's `move` command; the mode only decides what the dialog asks for.
     */
    var moveRenames by mutableStateOf(false)
        private set

    /** Whether a move request is running. */
    var moveBusy by mutableStateOf(false)
        private set

    /** Why the tree dialog refused the last attempt or the engine rejected it. */
    var moveError by mutableStateOf<String?>(null)
        private set

    /**
     * The vault-relative path the trash confirmation names, or `null` while it is closed.
     *
     * The confirmation is the one step between a click and the OS trash, and it is a dialog rather
     * than an undo: the engine never deletes permanently, but the file leaves the vault all the
     * same, so the click asks first.
     */
    var trashTarget by mutableStateOf<String?>(null)
        private set

    /** Whether a trash request is running. */
    var trashBusy by mutableStateOf(false)
        private set

    /** Why the trash confirmation was refused by the engine, already described. */
    var trashError by mutableStateOf<String?>(null)
        private set

    /**
     * The quiet notice the last move left behind, or `null` before the first one.
     *
     * A move rewrites the `[[wikilink]]` references that resolved to what moved, so the notice is
     * the one place that says how many: it is a strip, never a dialog, because the move already
     * succeeded and the user is looking at the tree. A move that rewrote nothing leaves no notice.
     */
    var moveNotice by mutableStateOf<String?>(null)
        private set

    /** Whether the snapshot browser of the shown note is on screen. */
    var snapshotsOpen by mutableStateOf(false)
        private set

    /**
     * The note whose history the browser shows, by the title the query was made with.
     *
     * The restore names this note, so what the dialog restores is always the note the list it
     * shows was read for — never a note the user selected after the browser opened.
     */
    var snapshotsNote by mutableStateOf<String?>(null)
        private set

    /** The history the last `snapshots` query answered, newest first, as the engine ordered it. */
    var snapshotEntries by mutableStateOf<List<SnapshotEntry>>(emptyList())
        private set

    /** Whether the history is being read, so the browser shows it rather than a half of it. */
    var snapshotsBusy by mutableStateOf(false)
        private set

    /** Why the history could not be read, already described. */
    var snapshotsError by mutableStateOf<String?>(null)
        private set

    /** The snapshot awaiting its restore confirmation, or `null` while none is. */
    var restoreTarget by mutableStateOf<SnapshotEntry?>(null)
        private set

    /** Whether a confirmed restore is running, so the dialog cannot send it twice. */
    var restoreBusy by mutableStateOf(false)
        private set

    /** Why the confirmed restore was refused by the engine, already described. */
    var restoreError by mutableStateOf<String?>(null)
        private set

    /** Whether the vault menu of the vault bar is open; the palette's command opens it too. */
    var vaultMenuOpen by mutableStateOf(false)
        private set

    /** Whether the manage-vaults dialog is on screen. */
    var managingVaults by mutableStateOf(false)
        private set

    val isOpen: Boolean get() = openedVault != null

    private var client: OnyxClient? = null
    private var generation = 0
    private var dailyNoteGeneration = 0

    /** Bumped by every history query, so an answer for a closed browser is never published. */
    private var snapshotsGeneration = 0

    /** Bumped by every graph query, so an answer for a note the user left is dropped. */
    private var graphGeneration = 0

    /** Bumped by every unlinked-mentions query, independently of other pane requests. */
    private var unlinkedMentionsGeneration = 0

    private val wholeVaultStateLock = Any()

    /** Bumped by every whole-vault query, so a picture the user left is never published. */
    @Volatile
    private var wholeVaultGeneration = 0

    /** Bumped whenever the advanced queries for the current whole-vault source change. */
    private var wholeVaultQueryGeneration = 0

    private var wholeVaultQueryJob: Job? = null

    /** Bumped whenever playback is paused, reset or starts from a new graph. */
    private var wholeVaultTimelapseGeneration = 0

    private var wholeVaultTimelapseJob: Job? = null

    /** Bumped whenever [recentVaults] changes, so a check of an older list is not published. */
    private var recentsGeneration = 0

    init {
        // The start screen is readable before any engine session exists, so the file is read once
        // here rather than on every composition.
        recentVaults = recent.loadEntries()
        refreshRecentAvailability()
    }

    /**
     * Opens [vaultPath] as an engine session and lists its notes.
     *
     * A candidate session is prepared while the current session stays active. The current session
     * closes only after the candidate opens successfully; a missing binary, rejected path or dead
     * engine is reported in [error] instead of escaping as an exception.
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
        val problem = vaultProblem(vault)
        if (problem != null) {
            error = problem
            return
        }
        start(vault, create = false)
    }

    /**
     * Opens [vault] as an engine session, for a folder picked in the start screen's chooser or one
     * of [recentVaults].
     *
     * The folder is checked before the engine is touched, and each way it can be wrong — gone, a
     * file, unreadable — has its own sentence in [error]. The start screen stays usable either way,
     * and the entry stays in [recentVaults]: [removeRecent] is how the user drops it.
     */
    fun openVaultAt(vault: Path) {
        if (refuseWhileEditing("opening another vault")) return
        val normalized = vault.toAbsolutePath().normalize()
        val problem = vaultProblem(normalized)
        if (problem != null) {
            error = problem
            // The row the user just tried is the one whose state changed on disk.
            refreshRecentAvailability()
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
        dailyNoteGeneration += 1
        dailyNoteBusy = false
        val mine = generation
        busy = false
        val active = synchronized(wholeVaultStateLock) {
            val current = client
            client = null
            openedVault = null
            current
        }
        notes = emptyList()
        vaultEntries = emptyList()
        selected = null
        note = null
        tabs = emptyList()
        backlinks = emptyList()
        backlinksError = null
        clearUnlinkedMentions()
        error = null
        notePaneMode = NotePaneMode.Document
        selectedTag = null
        starredFilterEnabled = false
        starredError = null
        clearGraph()
        clearWholeVault()
        closeQuickSwitcher()
        resetGlobalSearch()
        closeCommandPalette()
        cancelCreate()
        cancelRename()
        renameNotice = null
        clearExplorerForms()
        moveNotice = null
        cancelSnapshots()
        vaultMenuOpen = false
        cancelManageVaults()
        clearEdit()
        clearPropertyEdit()
        clearPropertyDrafts()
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
        // Which row goes is the shared rule, so two spellings of one folder cannot both stay.
        val remaining = recentVaultsAfterRemoving(recentVaults.map { it.shared() }, target.toString())
        if (remaining.size == recentVaults.size) return
        setRecents(remaining.map { it.toDesktopVault() })
    }

    /**
     * Renames the label [vault] shows in the sidebar, leaving the folder and its notes untouched.
     *
     * Only the display name changes; the path a vault is opened from is never rewritten. A blank
     * name clears the override, so the row falls back to the folder's own name — which is how a
     * rename is undone.
     */
    fun renameRecent(vault: Path, displayName: String) {
        val target = vault.toAbsolutePath().normalize()
        // Trimming the name, clearing the override for a blank one and keeping the order are the
        // shared rules; this window only decides which file the list is written to.
        val renamed = recentVaultsAfterRenaming(
            entries = recentVaults.map { it.shared() },
            path = target.toString(),
            displayName = displayName,
        ).map { it.toDesktopVault() }
        if (renamed == recentVaults) return
        setRecents(renamed)
    }

    /**
     * The path a file manager should show to point at [vault].
     *
     * Revealing a vault that is still there means the vault itself; one that has gone away means
     * its nearest folder that still exists, because the usual reason to reveal a missing vault is
     * to see what became of it. The answer is always a path that exists, or the vault's own path
     * when nothing above it does.
     */
    fun revealTarget(vault: Path): Path {
        val start = vault.toAbsolutePath().normalize()
        var candidate: Path? = start
        while (candidate != null && !Files.exists(candidate)) candidate = candidate.parent
        return candidate ?: start
    }

    /**
     * Re-checks every remembered vault for the sidebar, off the UI thread.
     *
     * Called when the list changes and when the window opens; cheap enough to call again after an
     * open failed, which is when a folder is most likely to have moved.
     */
    fun refreshRecentAvailability() {
        val paths = recentVaults.map { it.path }
        val mine = recentsGeneration
        if (paths.isEmpty()) {
            recentAvailability = emptyMap()
            return
        }
        scope.launch {
            val checked = withContext(Dispatchers.IO) { paths.associateWith(::availabilityOf) }
            if (mine == recentsGeneration) recentAvailability = checked
        }
    }

    /**
     * Opens the already-validated [vault], creating its directory first when [create] asks for it.
     *
     * The candidate session's first `list` and `tree` run on [Dispatchers.IO], so the window stays
     * usable while a cold engine parses the vault. The session is published only after both succeed
     * and [vault] is still the session the user wants.
     */
    private fun start(vault: Path, create: Boolean) {
        dailyNoteGeneration += 1
        dailyNoteBusy = false
        workspaceGeneration += 1
        workspaceBusy = false
        workspaceNotice = null
        workspaceError = null
        pendingWorkspacePaneMode = null
        pendingWorkspacePath = null
        val previous = client
        val mine = begin()
        scope.launch {
            var candidate: OnyxClient? = null
            var published = false
            try {
                awaitGraphPreferencesPersisted()
                val (opened, listed, entries) = withContext(Dispatchers.IO) {
                    if (create) Files.createDirectories(vault)
                    val opened = engine.open(vault).also { candidate = it }
                    val listed = opened.list()
                    val entries = opened.tree().entries
                    Triple(opened, listed, entries)
                }
                val graphPreferences = withContext(Dispatchers.IO) { loadGraphPreferences(vault) }
                val preferencesToApply = GraphPreferences(
                    localGraphOptions = if (localGraphOptionsChangedBeforeOpen) {
                        localGraphOptions
                    } else {
                        graphPreferences.localGraphOptions
                    },
                    wholeVaultFilters = if (wholeVaultFiltersChangedBeforeOpen) {
                        wholeVaultFilters
                    } else {
                        graphPreferences.wholeVaultFilters
                    },
                    localGraphFilters = if (localGraphFiltersChangedBeforeOpen) {
                        localGraphFilters
                    } else {
                        graphPreferences.localGraphFilters
                    },
                )
                if (!isCurrent(mine)) {
                    return@launch
                }
                vaultPath = vault.toString()
                notes = notesInPaneOrder(listed.notes)
                vaultEntries = entries
                selected = null
                note = null
                tabs = emptyList()
                backlinks = emptyList()
                backlinksError = null
                clearUnlinkedMentions()
                error = null
                notePaneMode = NotePaneMode.Document
                selectedTag = null
                starredFilterEnabled = false
                starredError = null
                clearGraph()
                clearWholeVault()
                localGraphOptions = preferencesToApply.localGraphOptions
                localGraphFilters = preferencesToApply.localGraphFilters
                wholeVaultFilters = preferencesToApply.wholeVaultFilters
                localGraphOptionsChangedBeforeOpen = false
                localGraphFiltersChangedBeforeOpen = false
                wholeVaultFiltersChangedBeforeOpen = false
                clearPropertyEdit()
                clearPropertyDrafts()
                closeQuickSwitcher()
                resetGlobalSearch()
                closeCommandPalette()
                cancelCreate()
                cancelRename()
                renameNotice = null
                clearExplorerForms()
                moveNotice = null
                synchronized(wholeVaultStateLock) {
                    client = opened
                    openedVault = vault
                }
                published = true
                // The start screen offers what actually opened, so only a live vault is recorded.
                // The ordering, the deduplication by normalised path and the cap are the shared
                // rules, and a vault that is already on the list keeps the name the user gave it.
                setRecents(
                    recentVaultsAfterOpening(
                        entries = recentVaults.map { it.shared() },
                        opened = RecentVault(vault).shared(),
                        cap = MAX_RECENT_VAULTS,
                    ).map { it.toDesktopVault() },
                )
                previous?.let { old ->
                    withContext(NonCancellable + Dispatchers.IO) { old.close() }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) error = describe(failure)
            } finally {
                if (!published) {
                    candidate?.let { abandoned ->
                        withContext(NonCancellable + Dispatchers.IO) { abandoned.close() }
                    }
                }
                end(mine)
            }
        }
    }

    /** Serializes recent-vault writes so a slower older snapshot cannot overwrite a newer one. */
    private val persistLock = Mutex()

    /**
     * The last write of [recentVaults] the window started, or `null` before the first one.
     *
     * Every write is started after the one before it has finished, so this single job stands for
     * the whole list of them: awaiting it awaits every write the window has begun, not only the
     * newest snapshot. That is what [awaitRecentVaultsPersisted] hands out, and what turns "the
     * list reached its file" into an answerable question instead of a guess.
     */
    private var persistTail: Job? = null

    /** The last graph-preferences write, chained so older snapshots cannot win a race. */
    private var graphPreferencesPersistTail: Job? = null

    /**
     * Publishes [entries] as the new recent list, starts writing them and re-checks availability.
     *
     * Every change to the list goes through here so the three effects cannot drift apart: a list
     * the window shows without the file behind it, or with stale availability, would be a bug the
     * next reader would have to find in two places.
     *
     * The write is chained rather than fired in parallel: writes to one file are serialized on
     * [persistLock] anyway, and the chain is what lets one job — [persistTail] — name them all.
     */
    private fun setRecents(entries: List<RecentVault>) {
        recentVaults = entries
        recentsGeneration += 1
        val previous = persistTail
        // Dispatchers.IO rather than the UI scope on purpose: the write must be able to finish
        // while the thread that started it is blocked in close(), or closing the window would wait
        // out the whole timeout for a write nobody ever gave a thread to.
        persistTail = scope.launch(Dispatchers.IO) {
            previous?.join()
            persistRecent()
        }
        refreshRecentAvailability()
    }

    /**
     * Waits until the recent list on screen has reached its file.
     *
     * This is the seam between acting and reading the store: `openVaultAt(...)`, then this, then
     * read the file — no polling, no sleep, and no re-reading until a write happens to have landed.
     * A write started while this waits is waited for too, so the answer means "the file holds the
     * current list" rather than "it held one a moment ago".
     *
     * It answers normally when the write failed: a read-only application-data directory is not an
     * error here (see [persistRecent]), so there is nothing to observe and nothing to throw.
     */
    suspend fun awaitRecentVaultsPersisted() {
        while (true) {
            val pending = persistTail ?: return
            pending.join()
            // A newer write started while this one was running: only that one may end the wait, or
            // the file could still be missing the last change.
            if (pending === persistTail) return
        }
    }

    /** Waits until the current vault's graph preferences have reached their store. */
    suspend fun awaitGraphPreferencesPersisted() {
        while (true) {
            val pending = graphPreferencesPersistTail ?: return
            pending.join()
            if (pending === graphPreferencesPersistTail) return
        }
    }

    private fun persistGraphPreferences() {
        val vault = openedVault ?: return
        val preferences = GraphPreferences(localGraphOptions, wholeVaultFilters, localGraphFilters)
        graphPreferencesError = null
        val previous = graphPreferencesPersistTail
        graphPreferencesPersistTail = scope.launch {
            previous?.join()
            try {
                persistLock.withLock {
                    withContext(Dispatchers.IO) { graphPreferencesStore.save(vault, preferences) }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (openedVault == vault) graphPreferencesError = describe(failure)
            }
        }
    }

    private fun loadGraphPreferences(vault: Path): GraphPreferences = try {
        graphPreferencesStore.load(vault)
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        GraphPreferences()
    }

    /**
     * Writes the current recent-vaults list to its file off the UI thread.
     *
     * Writes are serialized and the list is read inside the lock on purpose. Two quick actions such
     * as opening one vault and removing another launch two writes; without ordering they raced on
     * the same file and the older snapshot could win, silently dropping the newer one.
     *
     * A failure is swallowed for the same reason as before: a read-only application-data directory
     * must not stop a vault from opening, and the list still works for this session.
     */
    private suspend fun persistRecent() {
        try {
            persistLock.withLock {
                val snapshot = recentVaults
                withContext(Dispatchers.IO) { recent.saveEntries(snapshot) }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // See the KDoc: the recents are a convenience, not part of the vault.
        }
    }

    /**
     * Why [vault] cannot be opened, as the sentence the user reads, or `null` when it can.
     *
     * Each way a path can be wrong has its own answer: a folder that is gone, a path that is a file
     * rather than a folder, and a folder this user cannot read. A bare "does not exist" for a file
     * would send the user looking for a missing folder that is in fact right there.
     */
    private fun vaultProblem(vault: Path): String? {
        if (Files.exists(vault) && !Files.isDirectory(vault)) {
            return "$vault is a file, not a folder. Choose a folder that holds Markdown notes."
        }
        return when (availabilityOf(vault)) {
            RecentVaultAvailability.Available -> null
            RecentVaultAvailability.Missing -> "There is no vault directory at $vault."
            RecentVaultAvailability.Unreadable ->
                "Onyx cannot read $vault. Check the folder's permissions and try again."
        }
    }

    /**
     * Probes [vault] for the sidebar: present, a folder, and listable by this user.
     *
     * Opening the folder is the honest test: the read bit alone does not tell whether an ACL will
     * refuse the listing the engine is about to do. What those observations *mean* — a folder that
     * is gone or is a file is `Missing`, one that cannot be listed is `Unreadable` — is the shared
     * rule, so a host cannot answer differently from another about the same folder.
     */
    private fun availabilityOf(vault: Path): RecentVaultAvailability {
        val listable = Files.isReadable(vault) && try {
            Files.newDirectoryStream(vault).use { }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        return recentVaultAvailability(
            exists = Files.exists(vault),
            isDirectory = Files.isDirectory(vault),
            isListable = listable,
        )
    }

    /**
     * Reports that the open draft blocks [action], reporting the sentence wherever the caller
     * decides, and returns whether the action was refused.
     */
    private fun refuseWhileEditing(action: String, report: (String) -> Unit = { error = it }): Boolean {
        if (!editing) return false
        // Opening another vault or leaving this one would drop the note being edited, and with it
        // the draft.
        report("Save or cancel the body of ${selected?.title ?: "the note"} before $action.")
        return true
    }

    /**
     * The Properties panel's side of the same rule: its actions are refused while a body draft is
     * open, and the refusal is the panel's message rather than the window's banner.
     */
    private fun refusePropertyWhileEditing(action: String): Boolean =
        refuseWhileEditing(action) { propertyError = it }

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
        if (pendingWorkspacePath != null && pendingWorkspacePath != target.path) {
            pendingWorkspacePaneMode = null
            pendingWorkspacePath = null
        }
        // The note being edited keeps the pane until Save or Cancel, so a click in the list can
        // never drop a draft the user never sent. Refresh still re-reads the file; it never touches
        // the draft either.
        if (editing) return
        starredError = null
        val sameNote = selected?.path == target.path
        if (sameNote && busy) return

        // A note that is already open has a tab; opening it again focuses that tab rather than
        // adding a second one for the same file.
        val open = tabs.firstOrNull { it.path == target.path } ?: target
        if (tabs.none { it.path == open.path }) tabs = tabs + open
        selected = open
        if (!sameNote) {
            // The editor belongs to the row it was opened on, so another note starts with no editor.
            clearPropertyEdit()
            clearPropertyDrafts()
            note = null
            outlineHeadings = emptyList()
            outlineJumpRequest = null
            slidePresentation = null
            slideCount = 0
            backlinks = emptyList()
            clearUnlinkedMentions()
            // The browser shows the history of the note it was opened for: a restore it confirms
            // names that note, so it closes rather than restoring one the pane no longer shows.
            if (snapshotsOpen) cancelSnapshots()
        }
        backlinksError = null
        // The whole-vault picture is not about any one note: opening one from it — from the tree, a
        // tab, a wikilink or a node on the canvas — is a request to read that note, so the pane goes
        // back to the document. The picture itself stays cached for the next visit.
        if (notePaneMode == NotePaneMode.WholeVault) {
            notePaneMode = NotePaneMode.Document
            clearGraph()
        }
        launchQuery { active, mine ->
            load(active, open, mine)
            if (!isCurrent(mine)) return@launchQuery
            val restoredMode = pendingWorkspacePaneMode
            if (pendingWorkspacePath == open.path && restoredMode != null) {
                pendingWorkspacePaneMode = null
                pendingWorkspacePath = null
                applyWorkspacePaneMode(restoredMode)
            } else if (notePaneMode == NotePaneMode.Graph) {
                // The graph is the pane's other view of the same note, so it follows the same
                // selection and only starts after the note payload is current.
                loadGraph()
            }
        }
    }

    /** Selects a uniformly chosen note from the open vault, if it has any. */
    internal fun openRandomNote(nextIndex: (Int) -> Int = { kotlin.random.Random.Default.nextInt(it) }) {
        if (client == null || editing) return
        chooseRandomNote(notes, nextIndex)?.let(::select)
    }

    /**
     * Switches the note pane to the graph of [selected] and reads its neighbourhood.
     *
     * Nothing is asked of the engine until a note is open, and the query is always focused on one
     * note using [localGraphOptions]. The whole-vault graph is a different feature with different
     * data and has its own query.
     */
    fun showGraph() {
        if (notePaneMode == NotePaneMode.Graph) {
            // Asking again is a reload of the same view, which is what a failed attempt needs.
            if (graph == null && graphError != null) loadGraph()
            return
        }
        notePaneMode = NotePaneMode.Graph
        loadGraph()
    }

    /** Updates the local-graph query options and reloads the pane when it is already visible. */
    fun updateLocalGraphOptions(options: LocalGraphOptions) {
        if (localGraphOptions == options) return
        localGraphOptions = options
        if (openedVault == null) {
            localGraphOptionsChangedBeforeOpen = true
        } else {
            persistGraphPreferences()
        }
        if (notePaneMode == NotePaneMode.Graph) loadGraph()
    }

    /** Updates local graph filters and saves them with the current vault's preferences. */
    fun updateLocalGraphFilters(filters: WholeVaultFilters) {
        val queryChanged: Boolean
        val generation: Int
        synchronized(localGraphStateLock) {
            if (localGraphFilters == filters) return
            val previousQueries = wholeVaultQueries(localGraphFilters)
            val queries = wholeVaultQueries(filters)
            val mainQuery = wholeVaultMainQuery(filters)
            val mainQueryRequiresEngine = requiresAdvancedWholeVaultQuery(mainQuery)
            val mainQueryAvailable = !mainQueryRequiresEngine ||
                localGraphQueryMatches.any { it.query == mainQuery }

            localGraphFilters = filters
            queryChanged = previousQueries != queries
            generation = graphGeneration
            if (mainQueryAvailable) localGraphAppliedSearchQuery = mainQuery
            if (queryChanged) {
                localGraphQueryGeneration += 1
                localGraphQueryJob?.cancel()
                localGraphQueryJob = null
                val retainedQueries = queries.toSet() +
                    listOfNotNull(localGraphAppliedSearchQuery.takeIf(String::isNotEmpty))
                localGraphQueryMatches = localGraphQueryMatches.filter { it.query in retainedQueries }
                localGraphQueryErrors = emptyMap()
                localGraphQueryBusy = queries.isNotEmpty() && localGraphSource != null
            }
            if (!queryChanged || !mainQueryRequiresEngine || mainQueryAvailable) {
                localGraphSource?.let { graph = buildCurrentLocalGraphPicture(it) }
            }
        }
        if (openedVault == null) {
            localGraphFiltersChangedBeforeOpen = true
        } else {
            persistGraphPreferences()
        }
        if (queryChanged) client?.let { active -> requestLocalGraphQueries(active, filters, generation) }
    }

    /**
     * Switches the note pane back to the document.
     *
     * The graph is dropped rather than kept: the answer a query still in flight would publish
     * belongs to a view that is no longer on screen, so the generation moves on and the pane stops
     * waiting for it.
     */
    fun showDocument() {
        if (notePaneMode == NotePaneMode.Document) return
        notePaneMode = NotePaneMode.Document
        clearGraph()
    }

    private fun applyWorkspacePaneMode(mode: NotePaneMode) {
        when (mode) {
            NotePaneMode.Document -> showDocument()
            NotePaneMode.Graph -> showGraph()
            NotePaneMode.WholeVault -> showWholeVault()
        }
    }

    /** Publishes headings only when [body] still belongs to the shown note at [path]. */
    fun publishOutline(path: String, body: String, document: MarkdownDocument) {
        if (selected?.path != path || note?.path != path || noteBody(note?.source.orEmpty()) != body) return
        outlineHeadings = markdownOutline(document)
    }

    /** Shows the document and asks its heading at [line] to scroll into view. */
    fun jumpToHeading(path: String, line: Int) {
        if (editing || selected?.path != path || outlineHeadings.none { it.line == line }) return
        if (notePaneMode != NotePaneMode.Document) showDocument()
        outlineJumpSequence += 1
        outlineJumpRequest = OutlineJumpRequest(path, line, outlineJumpSequence)
    }

    /** Opens the currently shown note as read-only slides, split at horizontal rules. */
    fun startPresentation() {
        val shown = note ?: return
        val path = selected?.path ?: return
        if (editing || busy || shown.path != path) return
        val body = noteBody(shown.source)
        scope.launch {
            val slides = withContext(Dispatchers.Default) { markdownSlides(body) }
            if (selected?.path != path || note?.path != path || slides.isEmpty()) return@launch
            slidePresentation = SlidePresentation(path, shown.title, slides, index = 0)
        }
    }

    /** Moves to a valid slide index; the deck never changes the note body. */
    fun movePresentation(delta: Int) {
        val deck = slidePresentation ?: return
        val index = (deck.index + delta).coerceIn(0, deck.slides.lastIndex)
        slidePresentation = deck.copy(index = index)
    }

    /** Closes the read-only slide deck. */
    fun closePresentation() {
        slidePresentation = null
    }

    /**
     * Switches the note pane to the whole vault and draws it, reading it first if it is not here.
     *
     * The whole vault is the one picture that is not about [selected], so it is reachable with no
     * note open at all — from the graph pane's mode switch and from the vault menu. The compact graph
     * and the layout are read in their own generation, off the UI thread, and the picture is
     * published as it is computed: the notes appear as soon as the vault has been read and settle
     * while the user watches, and nothing on the UI thread waits for the engine.
     *
     * Asking again after a failure is what the pane's own retry does; asking again once a picture is
     * here does nothing, because the vault has not changed until [refresh] says it has.
     */
    fun showWholeVault() {
        if (client == null) return
        notePaneMode = NotePaneMode.WholeVault
        if (wholeVaultError != null) {
            loadWholeVault()
            return
        }
        if (wholeVault == null && !wholeVaultBusy) loadWholeVault()
    }

    /**
     * Reads the vault again and lays the whole picture out from scratch.
     *
     * The old picture stays on screen while the new one is computed, so a refresh of a large vault is
     * a picture that is replaced rather than a pane that empties for a second.
     */
    fun reloadWholeVault() {
        if (client == null) return
        notePaneMode = NotePaneMode.WholeVault
        loadWholeVault()
    }

    /** Rebuilds the whole-vault picture from its cached source and current display options. */
    fun updateWholeVaultFilters(filters: WholeVaultFilters) {
        val currentQueries = wholeVaultQueries(filters)
        val queryChanged: Boolean
        val graphGeneration: Int
        synchronized(wholeVaultStateLock) {
            if (wholeVaultFilters == filters) return
            val previousQueries = wholeVaultQueries(wholeVaultFilters)
            val mainQueryChanged = wholeVaultMainQuery(wholeVaultFilters) != wholeVaultMainQuery(filters)
            val mainQuery = wholeVaultMainQuery(filters)
            val mainQueryRequiresEngine = requiresAdvancedWholeVaultQuery(mainQuery)
            wholeVaultFilters = filters
            queryChanged = previousQueries != currentQueries
            graphGeneration = wholeVaultGeneration
            if (!mainQueryRequiresEngine || wholeVaultQueryMatches.any { it.query == mainQuery }) {
                wholeVaultAppliedSearchQuery = mainQuery
            }
            if (queryChanged) {
                wholeVaultQueryGeneration += 1
                wholeVaultQueryJob?.cancel()
                wholeVaultQueryJob = null
                wholeVaultQueryBusy = currentQueries.isNotEmpty() && wholeVaultSource != null
                wholeVaultQueryErrors = emptyMap()
            }
            if (queryChanged || mainQueryChanged) {
                cancelWholeVaultTimelapse()
            }
            if (!queryChanged || !mainQueryRequiresEngine) {
                wholeVaultSource?.let { source -> wholeVault = buildCurrentWholeVaultPicture(source) }
            }
        }
        if (openedVault == null) {
            wholeVaultFiltersChangedBeforeOpen = true
        } else {
            persistGraphPreferences()
        }
        if (queryChanged) {
            client?.let { active -> requestWholeVaultQueries(active, filters, graphGeneration) }
        }
    }

    /** Starts the whole-vault timelapse from its current deterministic playhead. */
    fun playWholeVaultTimelapse() {
        val source: VaultGraph
        val noteIndices: List<Int>
        val durationMillis: Long
        val mine: Int
        val initialFrame: WholeVaultTimelapseFrame
        synchronized(wholeVaultStateLock) {
            source = wholeVaultSource ?: return
            if (!hasAppliedWholeVaultSearch(wholeVaultFilters)) return
            if (wholeVaultBusy || wholeVaultQueryBusy || wholeVaultTimelapsePlaying) return

            noteIndices = wholeVaultTimelapseNoteIndices(source)
            if (wholeVaultTimelapseRevealCount >= noteIndices.size || noteIndices.isEmpty()) return

            durationMillis = ceil(
                noteIndices.size / wholeVaultTimelapseNotesPerSecond(source.edgeCount) * 1_000.0,
            ).toLong().coerceAtLeast(WHOLE_VAULT_TIMELAPSE_FRAME_MS)
            mine = ++wholeVaultTimelapseGeneration
            val visibleIndices = wholeVaultTimelapseVisibleNoteIndices ?: emptySet()
            wholeVaultTimelapseVisibleNoteIndices = visibleIndices
            wholeVaultTimelapsePlaying = true
            initialFrame = WholeVaultTimelapseFrame(
                elapsedMillis = wholeVaultTimelapseElapsedMillis,
                revealCount = wholeVaultTimelapseRevealCount,
                visibleIndices = visibleIndices,
                positions = wholeVaultPositions,
                filters = wholeVaultProjectionFilters(),
                queryMatches = wholeVaultQueryMatches,
            )
        }
        val job = scope.launch {
            try {
                val initialPicture = withContext(Dispatchers.Default) {
                    pictureForTimelapse(source, initialFrame)
                }
                ensureActive()
                synchronized(wholeVaultStateLock) {
                    if (isCurrentTimelapseFrame(mine, source, initialFrame)) {
                        wholeVault = initialPicture
                    }
                }

                while (synchronized(wholeVaultStateLock) {
                        mine == wholeVaultTimelapseGeneration &&
                            source === wholeVaultSource &&
                            wholeVaultTimelapseElapsedMillis < durationMillis
                    }
                ) {
                    timelapseClock.awaitNextFrame()
                    ensureActive()
                    val frame = synchronized(wholeVaultStateLock) {
                        if (mine != wholeVaultTimelapseGeneration || source !== wholeVaultSource) {
                            null
                        } else {
                            val elapsed =
                                (wholeVaultTimelapseElapsedMillis + WHOLE_VAULT_TIMELAPSE_FRAME_MS)
                                    .coerceAtMost(durationMillis)
                            val revealCount = wholeVaultTimelapseRevealCount(source, elapsed)
                            WholeVaultTimelapseFrame(
                                elapsedMillis = elapsed,
                                revealCount = revealCount,
                                visibleIndices = noteIndices.take(revealCount).toSet(),
                                positions = wholeVaultPositions,
                                filters = wholeVaultProjectionFilters(),
                                queryMatches = wholeVaultQueryMatches,
                            )
                        }
                    } ?: return@launch
                    val picture = withContext(Dispatchers.Default) {
                        pictureForTimelapse(source, frame)
                    }
                    ensureActive()
                    val published = synchronized(wholeVaultStateLock) {
                        if (!isCurrentTimelapseFrame(mine, source, frame)) {
                            false
                        } else {
                            wholeVaultTimelapseElapsedMillis = frame.elapsedMillis
                            wholeVaultTimelapseRevealCount = frame.revealCount
                            wholeVaultTimelapseVisibleNoteIndices = frame.visibleIndices
                            wholeVault = picture
                            true
                        }
                    }
                    if (!published) continue
                }
            } catch (failure: CancellationException) {
                throw failure
            } finally {
                synchronized(wholeVaultStateLock) {
                    if (mine == wholeVaultTimelapseGeneration) {
                        wholeVaultTimelapsePlaying = false
                        wholeVaultTimelapseJob = null
                    }
                }
            }
        }
        synchronized(wholeVaultStateLock) {
            if (mine == wholeVaultTimelapseGeneration && source === wholeVaultSource && job.isActive) {
                wholeVaultTimelapseJob = job
            } else {
                job.cancel()
            }
        }
    }

    /** Stops playback without changing the current playhead or the visible nodes. */
    fun pauseWholeVaultTimelapse() {
        cancelWholeVaultTimelapse()
    }

    /** Resets playback to its start and filters the current picture to no revealed notes. */
    fun resetWholeVaultTimelapse() {
        val source: VaultGraph
        val mine: Int
        val frame: WholeVaultTimelapseFrame
        synchronized(wholeVaultStateLock) {
            cancelWholeVaultTimelapse()
            wholeVaultTimelapseElapsedMillis = 0L
            wholeVaultTimelapseRevealCount = 0
            source = wholeVaultSource ?: run {
                wholeVaultTimelapseVisibleNoteIndices = null
                return
            }
            wholeVaultTimelapseVisibleNoteIndices = emptySet()
            mine = wholeVaultTimelapseGeneration
            frame = WholeVaultTimelapseFrame(
                elapsedMillis = 0L,
                revealCount = 0,
                visibleIndices = emptySet(),
                positions = wholeVaultPositions,
                filters = wholeVaultProjectionFilters(),
                queryMatches = wholeVaultQueryMatches,
            )
        }
        scope.launch {
            val picture = withContext(Dispatchers.Default) {
                pictureForTimelapse(source, frame)
            }
            synchronized(wholeVaultStateLock) {
                if (isCurrentTimelapseFrame(mine, source, frame)) wholeVault = picture
            }
        }
    }

    /**
     * Reads the whole vault compactly and lays it out in chunks, publishing each step.
     *
     * The transport is the host's ([EngineSessionFactory.openWholeVault]) and is closed when the run
     * ends, however it ends: it is one session for one picture, not a second client the window keeps.
     * A generation moves first, so a vault closed or another query started under this one leaves its
     * answers on the floor.
     */
    private fun loadWholeVault() {
        val (vault, active) = synchronized(wholeVaultStateLock) {
            val vault = openedVault ?: return
            val active = client ?: return
            vault to active
        }
        pauseWholeVaultTimelapse()
        val factory = engine
        val mine = synchronized(wholeVaultStateLock) {
            if (openedVault != vault || client !== active) return
            wholeVaultGeneration += 1
            wholeVaultQueryGeneration += 1
            wholeVaultQueryJob?.cancel()
            wholeVaultQueryJob = null
            wholeVaultQueryBusy = false
            wholeVaultError = null
            wholeVaultProgress = WholeVaultProgress(reading = true, notes = 0, edges = 0, done = 0, total = 0)
            wholeVaultGeneration
        }
        scope.launch {
            var transport: EngineTransport? = null
            try {
                val answered = withContext(Dispatchers.IO) {
                    val opened = factory.openWholeVault(vault) ?: return@withContext null
                    transport = opened
                    WholeVaultEngine(opened)
                }
                if (answered == null) {
                    synchronized(wholeVaultStateLock) {
                        if (mine == wholeVaultGeneration) {
                            wholeVaultError =
                                "This host cannot draw the whole-vault graph: it opens no engine session for it."
                        }
                    }
                    return@launch
                }
                val graph = withContext(Dispatchers.IO) { answered.graph() }
                val vaultGraph = graph.toVaultGraph()
                val initialized = synchronized(wholeVaultStateLock) {
                    if (mine != wholeVaultGeneration) {
                        false
                    } else {
                        resetWholeVaultTimelapseState()
                        wholeVaultSource = vaultGraph
                        wholeVaultPositions = FloatArray(0)
                        wholeVaultQueryGeneration += 1
                        wholeVaultQueryJob?.cancel()
                        wholeVaultQueryJob = null
                        wholeVaultQueryBusy = false
                        wholeVaultAppliedSearchQuery = wholeVaultMainQuery(wholeVaultFilters)
                            .takeUnless(::requiresAdvancedWholeVaultQuery)
                            .orEmpty()
                        wholeVaultQueryMatches = emptyList()
                        wholeVaultQueryErrors = emptyMap()
                        wholeVaultProgress = WholeVaultProgress(
                            reading = true,
                            notes = graph.noteCount,
                            edges = graph.edges.size,
                            done = 0,
                            total = WHOLE_VAULT_LAYOUT_BUDGET,
                        )
                        // The nodes are visible before the simulation has positioned its notes.
                        wholeVault = buildCurrentWholeVaultPicture(vaultGraph)
                        true
                    }
                }
                if (!initialized) return@launch
                requestWholeVaultQueries(active, wholeVaultFilters, mine)
                var points = FloatArray(0)
                var offset = 0
                var converged = false
                while (!converged && offset < WHOLE_VAULT_LAYOUT_BUDGET) {
                    val answer = withContext(Dispatchers.IO) {
                        answered.layout(
                            seed = WHOLE_VAULT_LAYOUT_SEED,
                            iterations = WHOLE_VAULT_LAYOUT_CHUNK,
                            budget = WHOLE_VAULT_LAYOUT_BUDGET,
                            offset = offset,
                            points = points,
                        )
                    }
                    points = answer.points.toFloatArray()
                    offset = answer.offset
                    converged = answer.converged
                    val published = synchronized(wholeVaultStateLock) {
                        if (mine != wholeVaultGeneration) {
                            false
                        } else {
                            wholeVaultPositions = fittedPositions(points)
                            wholeVault = buildCurrentWholeVaultPicture(vaultGraph)
                            wholeVaultProgress = WholeVaultProgress(
                                reading = false,
                                notes = graph.noteCount,
                                edges = graph.edges.size,
                                done = offset,
                                total = WHOLE_VAULT_LAYOUT_BUDGET,
                            )
                            true
                        }
                    }
                    if (!published) return@launch
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                synchronized(wholeVaultStateLock) {
                    if (mine == wholeVaultGeneration) wholeVaultError = describe(failure)
                }
            } finally {
                transport?.let { closed ->
                    withContext(Dispatchers.IO) {
                        try {
                            closed.close()
                        } catch (_: Exception) {
                            // Closing a session that is already gone is not a failure worth a banner.
                        }
                    }
                }
                synchronized(wholeVaultStateLock) {
                    if (mine == wholeVaultGeneration) wholeVaultProgress = null
                }
            }
        }
    }

    /** Forgets the whole-vault picture and stops waiting for one. */
    private fun clearWholeVault() {
        resetWholeVaultTimelapseState()
        synchronized(wholeVaultStateLock) {
            wholeVaultGeneration += 1
            wholeVaultQueryGeneration += 1
            wholeVault = null
            wholeVaultSource = null
            wholeVaultPositions = FloatArray(0)
            wholeVaultFilters = WholeVaultFilters()
            wholeVaultAppliedSearchQuery = ""
            wholeVaultQueryMatches = emptyList()
            wholeVaultQueryErrors = emptyMap()
            wholeVaultQueryBusy = false
            wholeVaultQueryJob?.cancel()
            wholeVaultQueryJob = null
            wholeVaultError = null
            wholeVaultProgress = null
        }
    }

    private fun cancelWholeVaultTimelapse() {
        synchronized(wholeVaultStateLock) {
            wholeVaultTimelapseGeneration += 1
            wholeVaultTimelapseJob?.cancel()
            wholeVaultTimelapseJob = null
            wholeVaultTimelapsePlaying = false
        }
    }

    private fun resetWholeVaultTimelapseState() {
        synchronized(wholeVaultStateLock) {
            cancelWholeVaultTimelapse()
            wholeVaultTimelapseElapsedMillis = 0L
            wholeVaultTimelapseRevealCount = 0
            wholeVaultTimelapseVisibleNoteIndices = null
        }
    }

    private fun buildCurrentWholeVaultPicture(source: VaultGraph): WholeVaultPicture = wholeVaultPicture(
        source,
        wholeVaultPositions,
        filters = wholeVaultProjectionFilters(),
        queryMatches = wholeVaultQueryMatches,
        visibleNoteIndices = wholeVaultTimelapseVisibleNoteIndices,
    )

    private fun pictureForTimelapse(
        source: VaultGraph,
        frame: WholeVaultTimelapseFrame,
    ): WholeVaultPicture = wholeVaultPicture(
        source,
        frame.positions,
        filters = frame.filters,
        queryMatches = frame.queryMatches,
        visibleNoteIndices = frame.visibleIndices,
    )

    private fun isCurrentTimelapseFrame(
        generation: Int,
        source: VaultGraph,
        frame: WholeVaultTimelapseFrame,
    ): Boolean = generation == wholeVaultTimelapseGeneration &&
        source === wholeVaultSource &&
        frame.positions === wholeVaultPositions &&
        frame.filters == wholeVaultProjectionFilters() &&
        frame.queryMatches == wholeVaultQueryMatches

    private fun requestWholeVaultQueries(
        active: OnyxClient,
        filters: WholeVaultFilters,
        graphGeneration: Int,
    ) {
        val queries = wholeVaultQueries(filters)
        val (mine, source) = synchronized(wholeVaultStateLock) {
            if (
                graphGeneration != wholeVaultGeneration ||
                queries != wholeVaultQueries(wholeVaultFilters)
            ) return
            wholeVaultQueryJob?.cancel()
            wholeVaultQueryJob = null
            wholeVaultQueryGeneration += 1
            val mine = wholeVaultQueryGeneration
            val source = wholeVaultSource
            val retainedQueries = queries.toSet() +
                listOfNotNull(wholeVaultAppliedSearchQuery.takeIf(String::isNotEmpty))
            wholeVaultQueryMatches = wholeVaultQueryMatches.filter { it.query in retainedQueries }
            wholeVaultQueryErrors = emptyMap()
            source?.let { wholeVault = buildCurrentWholeVaultPicture(it) }
            wholeVaultQueryBusy = queries.isNotEmpty() && source != null
            mine to source
        }

        if (queries.isEmpty() || source == null) return

        val job = scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { active.graphQuery(queries) }
                val applied = synchronized(wholeVaultStateLock) {
                    if (mine != wholeVaultQueryGeneration || graphGeneration != wholeVaultGeneration) {
                        false
                    } else {
                        val previousMatches = wholeVaultQueryMatches.associateBy { it.query }
                        val errors = mutableMapOf<String, String>()
                        val queryResults = queries.mapIndexed { index, query ->
                            query to answer.results.getOrNull(index)
                        }
                        queryResults.forEach { (query, result) ->
                            if (result == null) {
                                errors[query] = "No result was returned for this query."
                            } else {
                                result.error?.let { queryError -> errors[query] = queryError }
                            }
                        }
                        val mainQuery = wholeVaultMainQuery(wholeVaultFilters)
                        val mainResult = queryResults.firstOrNull { (query, _) -> query == mainQuery }?.second
                        val mainQueryValid = !requiresAdvancedWholeVaultQuery(mainQuery) ||
                            (mainResult != null && mainResult.error == null)
                        if (mainQueryValid) {
                            wholeVaultAppliedSearchQuery = mainQuery
                            wholeVaultQueryMatches = queryResults.mapNotNull { (query, result) ->
                                when {
                                    result != null && result.error == null -> {
                                        WholeVaultQueryMatches(query, result.matches.toSet())
                                    }

                                    else -> previousMatches[query]
                                }
                            }
                        }
                        wholeVaultQueryErrors = errors
                        wholeVault = buildCurrentWholeVaultPicture(source)
                        true
                    }
                }
                if (!applied) return@launch
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                synchronized(wholeVaultStateLock) {
                    if (mine == wholeVaultQueryGeneration && graphGeneration == wholeVaultGeneration) {
                        wholeVaultQueryErrors = queries.associateWith { describe(failure) }
                        wholeVaultSource?.let { wholeVault = buildCurrentWholeVaultPicture(it) }
                    }
                }
            } finally {
                synchronized(wholeVaultStateLock) {
                    if (mine == wholeVaultQueryGeneration) {
                        wholeVaultQueryBusy = false
                        wholeVaultQueryJob = null
                    }
                }
            }
        }
        synchronized(wholeVaultStateLock) {
            if (mine == wholeVaultQueryGeneration && source === wholeVaultSource && job.isActive) {
                wholeVaultQueryJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun wholeVaultProjectionFilters(): WholeVaultFilters =
        wholeVaultFilters.copy(searchQuery = wholeVaultAppliedSearchQuery)

    private fun wholeVaultMainQuery(filters: WholeVaultFilters): String = filters.searchQuery.trim()

    private fun requiresAdvancedWholeVaultQuery(query: String): Boolean =
        ':' in query || (query.length >= 2 && query.startsWith('/') && query.endsWith('/'))

    private fun hasAppliedWholeVaultSearch(filters: WholeVaultFilters): Boolean =
        wholeVaultMainQuery(filters) == wholeVaultAppliedSearchQuery

    private fun wholeVaultQueries(filters: WholeVaultFilters): List<String> = buildList {
        wholeVaultMainQuery(filters)
            .takeIf(::requiresAdvancedWholeVaultQuery)
            ?.let(::add)
        filters.colorGroups.mapNotNullTo(this) { it.query.trim().takeIf(String::isNotEmpty) }
    }.distinct()

    /**
     * Reads the neighbourhood of [selected] and lays it out, replacing the current graph.
     *
     * Runs off the UI thread like every other query. A failed `local-graph` fills [graphError] and
     * leaves the note, its backlinks and the rest of the window exactly as they were: only the
     * pane's graph is missing its data.
     */
    private fun loadGraph() {
        val active = client
        val target = selected
        if (active == null || target == null) {
            clearGraph()
            return
        }
        graphGeneration += 1
        val mine = graphGeneration
        val options = localGraphOptions
        synchronized(localGraphStateLock) {
            localGraphQueryGeneration += 1
            localGraphQueryJob?.cancel()
            localGraphQueryJob = null
            localGraphSource = null
            localGraphQueryMatches = emptyList()
            localGraphQueryErrors = emptyMap()
            localGraphQueryBusy = false
            localGraphAppliedSearchQuery = wholeVaultMainQuery(localGraphFilters)
                .takeUnless(::requiresAdvancedWholeVaultQuery)
                .orEmpty()
        }
        graphBusy = true
        graphError = null
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    active.localGraph(note = target.title, options = options)
                }
                if (mine != graphGeneration) return@launch
                synchronized(localGraphStateLock) {
                    localGraphSource = answer
                    graph = buildCurrentLocalGraphPicture(answer)
                }
                requestLocalGraphQueries(active, localGraphFilters, mine)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (mine == graphGeneration) graphError = describe(failure)
            } finally {
                if (mine == graphGeneration) graphBusy = false
            }
        }
    }

    private fun buildCurrentLocalGraphPicture(source: LocalGraphResult): LocalNoteGraph? {
        val focus = selected ?: return null
        return localNoteGraphPicture(
            focus = focus,
            result = source,
            knownNotes = notes,
            filters = localGraphFilters.copy(searchQuery = localGraphAppliedSearchQuery),
            queryMatches = localGraphQueryMatches,
        )
    }

    private fun requestLocalGraphQueries(
        active: OnyxClient,
        filters: WholeVaultFilters,
        graphGenerationAtRequest: Int,
    ) {
        val queries = wholeVaultQueries(filters)
        val (mine, source) = synchronized(localGraphStateLock) {
            if (
                graphGenerationAtRequest != graphGeneration ||
                queries != wholeVaultQueries(localGraphFilters)
            ) return
            localGraphQueryJob?.cancel()
            localGraphQueryJob = null
            localGraphQueryGeneration += 1
            val mine = localGraphQueryGeneration
            val source = localGraphSource
            val retainedQueries = queries.toSet() +
                listOfNotNull(localGraphAppliedSearchQuery.takeIf(String::isNotEmpty))
            localGraphQueryMatches = localGraphQueryMatches.filter { it.query in retainedQueries }
            localGraphQueryErrors = emptyMap()
            source?.let { graph = buildCurrentLocalGraphPicture(it) }
            localGraphQueryBusy = queries.isNotEmpty() && source != null
            mine to source
        }

        if (queries.isEmpty() || source == null) return

        val job = scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { active.graphQuery(queries) }
                val applied = synchronized(localGraphStateLock) {
                    if (
                        mine != localGraphQueryGeneration ||
                        graphGenerationAtRequest != graphGeneration ||
                        source !== localGraphSource
                    ) {
                        false
                    } else {
                        val previousMatches = localGraphQueryMatches.associateBy { it.query }
                        val errors = mutableMapOf<String, String>()
                        val queryResults = queries.mapIndexed { index, query ->
                            query to answer.results.getOrNull(index)
                        }
                        queryResults.forEach { (query, result) ->
                            if (result == null) {
                                errors[query] = "No result was returned for this query."
                            } else {
                                result.error?.let { queryError -> errors[query] = queryError }
                            }
                        }
                        val mainQuery = wholeVaultMainQuery(localGraphFilters)
                        val mainResult = queryResults.firstOrNull { (query, _) -> query == mainQuery }?.second
                        val mainQueryValid = !requiresAdvancedWholeVaultQuery(mainQuery) ||
                            (mainResult != null && mainResult.error == null)
                        if (mainQueryValid) {
                            localGraphAppliedSearchQuery = mainQuery
                            localGraphQueryMatches = queryResults.mapNotNull { (query, result) ->
                                when {
                                    result != null && result.error == null -> {
                                        WholeVaultQueryMatches(query, result.matches.toSet())
                                    }

                                    else -> previousMatches[query]
                                }
                            }
                        }
                        localGraphQueryErrors = errors
                        localGraphSource?.let { graph = buildCurrentLocalGraphPicture(it) }
                        true
                    }
                }
                if (!applied) return@launch
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                synchronized(localGraphStateLock) {
                    if (mine == localGraphQueryGeneration && graphGenerationAtRequest == graphGeneration) {
                        localGraphQueryErrors = queries.associateWith { describe(failure) }
                        localGraphSource?.let { graph = buildCurrentLocalGraphPicture(it) }
                    }
                }
            } finally {
                synchronized(localGraphStateLock) {
                    if (mine == localGraphQueryGeneration) {
                        localGraphQueryBusy = false
                        localGraphQueryJob = null
                    }
                }
            }
        }
        synchronized(localGraphStateLock) {
            if (mine == localGraphQueryGeneration && source === localGraphSource && job.isActive) {
                localGraphQueryJob = job
            } else {
                job.cancel()
            }
        }
    }

    /**
     * Forgets the graph and stops waiting for one.
     *
     * The generation moves on first, so an answer that arrives afterwards cannot repopulate a pane
     * that has already moved on.
     */
    private fun clearGraph() {
        graphGeneration += 1
        synchronized(localGraphStateLock) {
            localGraphQueryGeneration += 1
            localGraphQueryJob?.cancel()
            localGraphQueryJob = null
            localGraphQueryBusy = false
            localGraphSource = null
            localGraphQueryMatches = emptyList()
            localGraphQueryErrors = emptyMap()
            localGraphAppliedSearchQuery = wholeVaultMainQuery(localGraphFilters)
                .takeUnless(::requiresAdvancedWholeVaultQuery)
                .orEmpty()
        }
        graphBusy = false
        graph = null
        graphError = null
    }

    /**
     * Closes the tab of [target], leaving the pane empty when it was the last one.
     *
     * Closing the active tab activates the tab that was on its right, or the one on its left when
     * it was the last: a close never leaves the pane blank while another tab is open. A tab that is
     * not the active one is simply removed, and the note on screen does not move.
     *
     * The unsaved-draft rule is the one the rest of the state already uses: while the note is being
     * edited, closing **its** tab is refused with a message and nothing changes. A tab that is not
     * the edited note carries no draft, so closing it takes nothing away.
     */
    fun closeTab(target: NoteRef) {
        val index = tabs.indexOfFirst { it.path == target.path }
        if (index < 0) return
        val active = selected?.path == target.path
        if (editing && active) {
            refuseWhileEditing("closing its tab")
            return
        }
        val remaining = tabs.toMutableList().also { it.removeAt(index) }
        tabs = remaining
        if (!active) return
        val neighbour = remaining.getOrNull(index) ?: remaining.lastOrNull()
        if (neighbour == null) showNothing() else select(neighbour)
    }

    /** Closes the active tab: what `Cmd+W` on macOS and `Ctrl+W` elsewhere call. */
    fun closeActiveTab() {
        selected?.let(::closeTab)
    }

    /** Activates the next tab, wrapping from the last to the first. */
    fun nextTab() {
        cycleTabs(1)
    }

    /** Activates the previous tab, wrapping from the first to the last. */
    fun previousTab() {
        cycleTabs(-1)
    }

    /**
     * Whether the Properties section of the note at [path] is expanded.
     *
     * Until the user says otherwise, a note with [PROPERTIES_EXPANDED_MAX_KEYS] keys or fewer opens
     * expanded — the data is the point of the section — and a longer block opens collapsed so it
     * does not push the note down. A choice made here is kept for the session.
     */
    fun propertiesExpanded(path: String, propertyCount: Int): Boolean =
        propertiesExpansion[path] ?: (propertyCount <= PROPERTIES_EXPANDED_MAX_KEYS)

    /** Folds the Properties section of the note at [path] out, or away when it is already out. */
    fun toggleProperties(path: String, propertyCount: Int) {
        propertiesExpansion = propertiesExpansion + (path to !propertiesExpanded(path, propertyCount))
    }

    /** Folds the Tags section of the notes pane out, or away when it is already out. */
    fun toggleTagsPane() {
        tagsExpanded = !tagsExpanded
    }

    /**
     * Filters the notes list to [tag], or clears the filter when [tag] is the one already active.
     *
     * The filter is a view of the listing, never a new query: the state already holds every note
     * with its tags, and the pane order is the one the list was read in.
     */
    fun toggleTagFilter(tag: String) {
        if (client == null) return
        val candidate = tag.trim()
        if (candidate.isEmpty()) return
        selectedTag = if (selectedTag.equals(candidate, ignoreCase = true)) null else candidate
    }

    /** Clears the tag filter, showing every note of the vault again. */
    fun clearTagFilter() {
        selectedTag = null
    }

    /** Shows only manifest-starred notes, or returns to the current tag-filtered list. */
    fun toggleStarredFilter() {
        if (client == null) return
        starredFilterEnabled = !starredFilterEnabled
    }

    /** Updates the vault-level starred manifest without changing the note's frontmatter. */
    fun toggleStarred() {
        val active = client ?: return
        val shown = note ?: return
        if (refusePropertyWhileEditing("changing its starred state") || busy || propertyBusy) return

        val shouldStar = !shown.note.starred
        val mine = begin()
        starredError = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    active.setStarred(shown.path, shouldStar)
                }
                if (!isCurrent(mine)) return@launch
                note = saved
                notes = notes.map { listed -> if (listed.path == saved.path) saved.note else listed }
                selected = saved.note
                refreshTab(saved.path, saved.note)

                val refreshed = withContext(Dispatchers.IO) { active.list() }
                if (!isCurrent(mine)) return@launch
                notes = refreshed.notes
                val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
                selected = fresh
                refreshTab(saved.path, fresh)
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) starredError = describe(failure)
            } finally {
                end(mine)
            }
        }
    }

    /**
     * The rows the pane draws for the shown note: the note's frontmatter with the panel's staged
     * rows over it.
     *
     * A staged row replaces its original in place — renamed or not — and the rows added in this
     * draft come last. This is the preview of what [applyProperties] would write, and it is what
     * the panel's rows are read from, so an editor reopens on the staged value and the user never
     * has to guess which half of an edit is on disk and which is only on screen.
     */
    val displayedProperties: List<NoteProperty>
        get() = applyPropertyDrafts(note?.properties.orEmpty(), propertyDrafts)

    /**
     * Opens the inline editor on [property]'s row, seeded with the text that reads back as its
     * value — the value the preview shows, which is the staged one when the row has one.
     *
     * A value the panel cannot carry faithfully — a nested mapping — opens nothing and says so
     * instead. An editor that quietly turned a mapping into text would be worse than no editor at
     * all. A row that is a checkbox is not edited here: its control toggles it directly.
     */
    fun beginPropertyEdit(property: NoteProperty) {
        if (refusePropertyWhileEditing("editing its properties")) return
        val text = propertyDraftText(property.value)
        if (text == null) {
            propertyEditor = null
            propertyError = "This value cannot be edited here without changing what it is."
            return
        }
        propertyError = null
        propertyEditor = PropertyEditor(
            key = property.key,
            adding = false,
            value = property.value,
            draft = text,
        )
    }

    /** Opens the editor on a new row: an empty key, the type to add it as, and nothing staged yet. */
    fun beginPropertyAdd() {
        if (refusePropertyWhileEditing("adding a property")) return
        if (client == null) return
        propertyError = null
        propertyEditor = PropertyEditor(key = "", adding = true, value = null, draft = "")
    }

    /** Replaces the value the open editor holds. */
    fun updatePropertyDraft(text: String) {
        val editor = propertyEditor ?: return
        propertyEditor = editor.copy(draft = text)
    }

    /** Replaces the key of the row being added, or of the rename in progress. */
    fun updatePropertyKeyDraft(text: String) {
        val editor = propertyEditor ?: return
        if (!editor.adding && !editor.renaming) return
        propertyEditor = editor.copy(keyDraft = text)
    }

    /** Replaces the type a new row is being added as. */
    fun updatePropertyAddType(type: PropertyType) {
        val editor = propertyEditor ?: return
        if (!editor.adding) return
        propertyEditor = editor.copy(addType = type)
    }

    /** Closes the open editor without staging anything, which is how a cancelled edit is undone. */
    fun cancelPropertyEdit() {
        if (propertyEditor == null && propertyError == null) return
        clearPropertyEdit()
    }

    /**
     * Stages the open row's draft, or a new row with its key and the default value of its type.
     *
     * Two refusals happen here, before anything is staged: a row with no usable key name, and a
     * draft that does not fit its row's own type — a number row only takes a number, a checkbox row
     * `true` or `false`. Both are the panel's sentences in [propertyError], the editor stays open
     * and nothing is staged. The row's own type decides, never the shape of the text.
     *
     * Nothing is sent: the staged row joins [propertyDrafts] and the preview shows it, until
     * [applyProperties] hands the batch to the engine in one call.
     */
    fun stageProperty() {
        val editor = propertyEditor ?: return
        if (editor.adding) {
            stageAddedProperty(editor)
            return
        }
        if (editor.renaming) return
        val displayed = displayedProperties.firstOrNull { it.key == editor.key } ?: return
        when (val staged = stagedPropertyValue(propertyTypeOf(displayed.value), displayed.value, editor.draft)) {
            is NotePropertySave.Refused -> {
                // The editor stays open with the draft in it, so the value is not retyped.
                propertyError = staged.message
            }

            is NotePropertySave.Value -> {
                propertyError = null
                stagePropertyValue(editor.key, staged.json)
                clearPropertyEdit()
            }
        }
    }

    /** Stages the new row the adding editor holds: its key and the value required by its type. */
    private fun stageAddedProperty(editor: PropertyEditor) {
        val key = editor.keyDraft.trim()
        if (key.isEmpty()) {
            propertyError = "A property needs a key."
            return
        }
        if (displayedProperties.any { it.key == key }) {
            propertyError = "A property named $key is already on this note."
            return
        }
        val value = if (editor.addType == PropertyType.Date) {
            when (val staged = stagedPropertyValue(PropertyType.Date, null, editor.draft)) {
                is NotePropertySave.Refused -> {
                    propertyError = staged.message
                    return
                }

                is NotePropertySave.Value -> staged.json
            }
        } else {
            defaultStagedValue(editor.addType)
        }
        propertyError = null
        propertyDrafts = propertyDrafts + PropertyRowDraft(
            originalKey = null,
            key = key,
            value = value,
        )
        clearPropertyEdit()
    }

    /** The default for a new row; a Date row instead needs an explicit valid date. */
    private fun defaultStagedValue(type: PropertyType): JsonElement = when (type) {
        PropertyType.Text -> JsonPrimitive("")
        PropertyType.Number -> JsonUnquotedLiteral("0")
        PropertyType.Checkbox -> JsonPrimitive(false)
        PropertyType.List -> buildJsonArray { }
        PropertyType.Date -> error("A date property needs an explicit value before it can be staged")
    }

    /** Opens the editor on [key]'s name: the row's value is untouched, only the key is typed. */
    fun beginPropertyRename(key: String) {
        if (refusePropertyWhileEditing("renaming it")) return
        if (client == null) return
        if (key.isBlank()) return
        propertyError = null
        propertyEditor = PropertyEditor(
            key = key,
            adding = false,
            renaming = true,
            value = null,
            draft = "",
            keyDraft = key,
        )
    }

    /**
     * Stages the rename the open editor holds: the row keeps its value and takes the new name.
     *
     * A rename onto the name the row already has stages nothing and closes the editor; a blank one
     * is refused in [propertyError]. A name another row already carries is not refused here — the
     * engine refuses the batch and the panel shows its words verbatim, which is the one rule both
     * surfaces share.
     */
    fun stagePropertyRename() {
        val editor = propertyEditor ?: return
        if (!editor.renaming) return
        val to = editor.keyDraft.trim()
        if (to.isEmpty()) {
            propertyError = "A property needs a key."
            return
        }
        if (to == editor.key) {
            clearPropertyEdit()
            return
        }
        propertyError = null
        val staged = stagedRow(editor.key)
        if (staged != null) {
            propertyDrafts = propertyDrafts.map { row ->
                if (row === staged) row.copy(key = to) else row
            }
        } else {
            val displayed = displayedProperties.firstOrNull { it.key == editor.key } ?: return
            propertyDrafts = propertyDrafts + PropertyRowDraft(
                originalKey = originalKeyOf(editor.key),
                key = to,
                value = displayed.value.toStagedJson(),
            )
        }
        clearPropertyEdit()
    }

    /**
     * Toggles the checkbox of [key]'s row: the flipped boolean joins the draft, and Apply sends it.
     *
     * Only a row whose value is a boolean can be toggled; anything else is refused with the panel's
     * sentence rather than converted in silence.
     */
    fun togglePropertyCheckbox(key: String) {
        if (refusePropertyWhileEditing("toggling it")) return
        if (client == null) return
        val displayed = displayedProperties.firstOrNull { it.key == key } ?: return
        val bool = displayed.value as? NotePropertyValue.Bool
        if (bool == null) {
            propertyError = "Only a true or false property can be toggled."
            return
        }
        propertyError = null
        stagePropertyValue(key, JsonPrimitive(!bool.value))
    }

    /**
     * Stages [key]'s row as [to]: the value the preview shows is converted, or the refusal is the
     * panel's sentence and nothing is staged.
     */
    fun changePropertyType(key: String, to: PropertyType) {
        if (refusePropertyWhileEditing("changing its type")) return
        if (client == null) return
        val displayed = displayedProperties.firstOrNull { it.key == key } ?: return
        when (val converted = convertedPropertyValue(displayed.value, to)) {
            is NotePropertySave.Refused -> propertyError = converted.message
            is NotePropertySave.Value -> {
                propertyError = null
                stagePropertyValue(key, converted.json)
            }
        }
    }

    /** Clears the staged rows without sending anything, which is how a discarded draft is undone. */
    fun discardPropertyDrafts() {
        if (propertyDrafts.isEmpty()) return
        propertyDrafts = emptyList()
        propertyError = null
    }

    /**
     * Sends the staged rows to the engine as one `set-properties` batch and shows the note it
     * answers with.
     *
     * The batch is the one the op builder derives from the staged rows — no duplicate set, no set
     * left behind on a renamed key — and a batch with nothing to write sends nothing. A refusal is
     * the engine's own message, verbatim in [propertyError]: the engine validates the batch
     * atomically and writes nothing when it refuses, so the staged rows stay exactly as they were
     * for the user to fix. A landed batch is cleared, and the note on screen is the file as the
     * engine just wrote it.
     */
    fun applyProperties() {
        val active = client ?: return
        val shown = note ?: return
        if (refusePropertyWhileEditing("applying its properties")) return
        val ops = buildPropertyOps(shown.properties, propertyDrafts)
        if (ops.isEmpty()) return
        propertyError = null
        propertyBusy = true
        val mine = begin()
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { active.setProperties(shown.title, ops) }
                if (!isCurrent(mine)) return@launch
                note = saved
                val listed = notes.firstOrNull { it.path == saved.path }
                if (listed != null && listed != saved.note) {
                    notes = notesInPaneOrder(withContext(Dispatchers.IO) { active.list() }.notes)
                    if (!isCurrent(mine)) return@launch
                }
                val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
                selected = fresh
                refreshTab(saved.path, fresh)
                propertyDrafts = emptyList()
                propertyEditor = null
                propertyError = null
                propertyBusy = false
                reloadUnlinkedMentions(active, fresh)
                // The graph is the pane's other view of the same note, so its labels follow.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: EngineRequestException) {
                if (isCurrent(mine)) {
                    // The engine wrote nothing; its own words are what the panel shows.
                    propertyError = failure.engineMessage
                    propertyBusy = false
                }
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    propertyError = describe(failure)
                    propertyBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /** Removes the row [key] from the shown note at once, and its staged edits go with it. */
    fun removeProperty(key: String) {
        val active = client ?: return
        val shown = note ?: return
        if (refusePropertyWhileEditing("removing a property")) return
        if (key.isBlank()) {
            propertyError = "A property needs a key."
            return
        }
        propertyError = null
        propertyDrafts = propertyDrafts.filterNot { it.originalKey == key || it.key == key }
        // A row that was only added in this draft has no entry in the file to remove: dropping its
        // staged row is the whole removal, and no request is sent.
        if (shown.properties.none { it.key == key }) return
        propertyBusy = true
        launchProperty(active) { client -> client.removeProperty(shown.title, key) }
    }

    /**
     * Runs one property request and publishes the note it answers with.
     *
     * The pane shows the file the engine just read back, and the listing is re-read when the answer
     * says the note now has another title or type, because the tree is ordered and labelled by them.
     */
    private fun launchProperty(active: OnyxClient, send: suspend (OnyxClient) -> ShowResult) {
        val mine = begin()
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { send(active) }
                if (!isCurrent(mine)) return@launch
                note = saved
                val listed = notes.firstOrNull { it.path == saved.path }
                if (listed != null && listed != saved.note) {
                    notes = notesInPaneOrder(withContext(Dispatchers.IO) { active.list() }.notes)
                    if (!isCurrent(mine)) return@launch
                }
                val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
                selected = fresh
                refreshTab(saved.path, fresh)
                propertyEditor = null
                propertyError = null
                propertyBusy = false
                reloadUnlinkedMentions(active, fresh)
                // The graph is the pane's other view of the same note, so its labels follow.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    // The row keeps the value the file holds and the engine's own sentence goes in
                    // the panel, so a refused edit can never show a value that is not there.
                    propertyError = describe(failure)
                    propertyBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /** Drops the inline editor and its message; a save, a cancel or a moved pane reaches here. */
    private fun clearPropertyEdit() {
        propertyEditor = null
        propertyError = null
        propertyBusy = false
    }

    /** The staged row the panel's [key] names, by the name it carries now or by its original. */
    private fun stagedRow(key: String): PropertyRowDraft? =
        propertyDrafts.firstOrNull { it.originalKey == key || (it.originalKey == null && it.key == key) }

    /** The key the row named [key] in the note's frontmatter, or `null` when the row was added here. */
    private fun originalKeyOf(key: String): String? =
        note?.properties?.firstOrNull { it.key == key }?.key

    /**
     * Stages [value] for the row the preview names [key]: an already staged row takes the value,
     * and a row that has none starts one, remembering which frontmatter key it came from.
     */
    private fun stagePropertyValue(key: String, value: JsonElement) {
        val staged = stagedRow(key)
        if (staged != null) {
            propertyDrafts = propertyDrafts.map { row ->
                if (row === staged) row.copy(value = value) else row
            }
            return
        }
        propertyDrafts = propertyDrafts + PropertyRowDraft(
            originalKey = originalKeyOf(key),
            key = key,
            value = value,
        )
    }

    /** Forgets the staged rows; they belong to the note they were staged on, and it is gone. */
    private fun clearPropertyDrafts() {
        propertyDrafts = emptyList()
    }

    /**
     * Moves the active tab [delta] places along [tabs], wrapping at either end.
     *
     * The editor pins the pane to the note it holds, exactly as it does for a click in the list, so
     * a shortcut that would navigate away does nothing while a draft is unsaved.
     */
    private fun cycleTabs(delta: Int) {
        if (editing) return
        if (tabs.size < 2) return
        val index = activeTabIndex
        if (index < 0) return
        val next = ((index + delta) % tabs.size + tabs.size) % tabs.size
        if (next == index) return
        select(tabs[next])
    }

    /**
     * Returns the pane to its empty state: no note, no backlinks, and no answer from a closed tab.
     *
     * The generation moves on so a `show` still running for the tab that was just closed cannot
     * repopulate a pane the user emptied.
     */
    private fun showNothing() {
        generation += 1
        busy = false
        selected = null
        note = null
        backlinks = emptyList()
        backlinksError = null
        clearUnlinkedMentions()
        clearGraph()
        clearEdit()
        clearPropertyEdit()
        clearPropertyDrafts()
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
        // A refresh is the way to pull in a file edited outside the app, so the neighbourhood is
        // re-read too while the pane is showing it, and the whole-vault picture is laid out again
        // from the vault the refresh just read.
        val reloadsGraph = notePaneMode == NotePaneMode.Graph
        val reloadsVault = notePaneMode == NotePaneMode.WholeVault
        launchQuery { active, mine ->
            val listed = withContext(Dispatchers.IO) { active.list() }
            if (!isCurrent(mine)) return@launchQuery
            notes = notesInPaneOrder(listed.notes)
            // The structure is what the explorer draws, and a refresh is the way files that were
            // created, moved or trashed outside the app reach it.
            vaultEntries = withContext(Dispatchers.IO) { active.tree() }.entries
            if (!isCurrent(mine)) return@launchQuery
            val target = current ?: return@launchQuery
            // The file may have been retitled on disk; the fresh list is the source of truth.
            val fresh = notes.firstOrNull { it.path == target.path }
            if (fresh != null) {
                selected = fresh
                refreshTab(target.path, fresh)
            }
            load(active, fresh ?: target, mine)
        }
        if (reloadsGraph) loadGraph()
        if (reloadsVault) loadWholeVault()
    }

    /** Saves the current tab, pane and note-list filters beside the open vault. */
    fun saveWorkspace() {
        if (refuseWhileEditing("saving a workspace") || busy || workspaceBusy) return
        val vault = openedVault ?: return
        val snapshot = WorkspaceSnapshot(
            tabs = tabs.map { it.path },
            selectedPath = selected?.path,
            paneMode = notePaneMode.name,
            selectedTag = selectedTag,
            starredOnly = starredFilterEnabled,
        )
        val mine = ++workspaceGeneration
        workspaceBusy = true
        workspaceNotice = null
        workspaceError = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { WorkspaceStore.save(vault, snapshot) }
                if (isCurrentWorkspaceOperation(mine, vault)) workspaceNotice = "Workspace saved."
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentWorkspaceOperation(mine, vault)) workspaceError = describe(failure)
            } finally {
                if (mine == workspaceGeneration) workspaceBusy = false
            }
        }
    }

    /** Restores a validated workspace snapshot without applying stale paths to the current vault. */
    fun restoreWorkspace() {
        if (refuseWhileEditing("restoring a workspace") || busy || workspaceBusy) return
        val vault = openedVault ?: return
        val mine = ++workspaceGeneration
        workspaceBusy = true
        workspaceNotice = null
        workspaceError = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { WorkspaceStore.load(vault) }
                if (!isCurrentWorkspaceOperation(mine, vault)) return@launch
                if (saved == null) {
                    workspaceNotice = "No saved workspace for this vault."
                    return@launch
                }
                val restored = normalizeWorkspace(saved, notes)
                val restoredTabs = restored.tabs.mapNotNull { path -> notes.firstOrNull { it.path == path } }
                val restoredSelection = restored.selectedPath?.let { path -> notes.firstOrNull { it.path == path } }
                val mode = NotePaneMode.valueOf(restored.paneMode)
                tabs = restoredTabs
                selectedTag = restored.selectedTag
                starredFilterEnabled = restored.starredOnly
                workspaceNotice = "Workspace restored."

                if (restoredSelection == null) {
                    selected = null
                    note = null
                    notePaneMode = NotePaneMode.Document
                    clearGraph()
                    if (mode == NotePaneMode.WholeVault) showWholeVault()
                } else if (selected?.path == restoredSelection.path && note?.path == restoredSelection.path && !busy) {
                    applyWorkspacePaneMode(mode)
                } else {
                    pendingWorkspacePaneMode = mode
                    pendingWorkspacePath = restoredSelection.path
                    notePaneMode = NotePaneMode.Document
                    select(restoredSelection)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentWorkspaceOperation(mine, vault)) workspaceError = describe(failure)
            } finally {
                if (mine == workspaceGeneration) workspaceBusy = false
            }
        }
    }

    /** Dismisses the last workspace confirmation or error. */
    fun dismissWorkspaceMessage() {
        workspaceNotice = null
        workspaceError = null
    }

    /** Imports Markdown files from [source] into [destination] without changing existing vault files. */
    fun importMarkdown(source: Path, destination: String) {
        if (editing) {
            error = "Save or cancel the body of ${selected?.title ?: "the note"} before importing files."
            return
        }
        val active = client ?: return
        importNotice = null
        launchQuery { active, mine ->
            val imported = withContext(Dispatchers.IO) {
                active.importMarkdown(source.toString(), destination)
            }
            if (!isCurrent(mine)) return@launchQuery
            val listed = withContext(Dispatchers.IO) { active.list() }
            if (!isCurrent(mine)) return@launchQuery
            val tree = withContext(Dispatchers.IO) { active.tree() }
            if (!isCurrent(mine)) return@launchQuery
            notes = notesInPaneOrder(listed.notes)
            vaultEntries = tree.entries
            importNotice = "Imported ${imported.count} Markdown files."
        }
    }

    /** Dismisses the last import confirmation. */
    fun dismissImportNotice() {
        importNotice = null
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
        draftSelection = 0..0
        audioRecordingError = null
        clearSlashCommandState()
        editing = true
    }

    /** Updates the body and caret from the editor, and detects an active slash token. */
    fun updateDraft(text: String, selection: IntRange) {
        draft = text
        draftSelection = selection
        val detected = slashCommandContext(text, selection.first, selection.last)
        val dismissed = dismissedSlashCommand
        val next = if (dismissed != null && dismissed.first == text && dismissed.second == detected) {
            null
        } else {
            detected
        }
        if (next != slashCommandContext) slashCommandSelection = 0
        if (dismissed != null && (detected != dismissed.second || text != dismissed.first)) {
            dismissedSlashCommand = null
        }
        slashCommandContext = next
    }

    private fun clearSlashCommandState() {
        slashCommandContext = null
        slashCommandSelection = 0
        dismissedSlashCommand = null
    }

    /** Moves the highlighted slash command by [delta], wrapping around the available results. */
    fun moveSlashCommandSelection(delta: Int) {
        val count = slashCommandOptions.size
        if (count == 0) return
        slashCommandSelection = (slashCommandSelection + delta).mod(count)
    }

    /** Closes the menu for the current text/caret without changing the draft. */
    fun dismissSlashCommand() {
        val context = slashCommandContext ?: return
        dismissedSlashCommand = draft to context
        slashCommandContext = null
        slashCommandSelection = 0
    }

    /** Removes the current slash token and runs the matching editor command. */
    fun runSlashCommand(id: String) {
        val command = slashCommandOptions.firstOrNull { it.spec.id == id } ?: return
        val context = slashCommandContext ?: return
        val edit = removeSlashCommandInput(draft, context) ?: return
        updateDraft(edit.text, edit.selection..edit.selection)
        command.run()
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

    /** Starts a WAV capture and stores the host session until Stop or Cancel. */
    fun startAudioRecording(services: HostServices) {
        if (!editing || busy || audioRecordingBusy || audioRecording) return
        if (!services.supportsAudioRecording) {
            audioRecordingError = "Audio recording is not available on this device."
            return
        }
        val vault = openedVault ?: return
        val notePath = editedPath ?: return
        val relative = nextAudioAttachmentPath(vault)
        if (relative == null) {
            audioRecordingError = "The vault's Audio folder is not a regular directory."
            return
        }
        val destination = vault.resolve(relative)
        val mine = ++audioRecordingGeneration
        audioRecordingBusy = true
        audioRecordingError = null
        scope.launch {
            try {
                when (val result = services.startAudioRecording(destination)) {
                    is AudioCaptureResult.Failure -> {
                        if (isCurrentAudioRecording(mine, vault, notePath)) audioRecordingError = result.message
                    }

                    is AudioCaptureResult.Started -> {
                        if (!isCurrentAudioRecording(mine, vault, notePath)) {
                            withContext(Dispatchers.IO) { result.session.cancel() }
                            return@launch
                        }
                        audioRecordingSession = result.session
                        audioRecordingRelativePath = relative
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentAudioRecording(mine, vault, notePath)) {
                    audioRecordingError = failure.message ?: "Audio recording could not start."
                }
            } finally {
                if (mine == audioRecordingGeneration) audioRecordingBusy = false
            }
        }
    }

    /** Stops capture, adds a wikilink at the draft caret and refreshes the explorer. */
    fun stopAudioRecording() {
        val session = audioRecordingSession ?: return
        val relative = audioRecordingRelativePath ?: return
        val active = client ?: return
        val vault = openedVault ?: return
        val notePath = editedPath ?: return
        val mine = ++audioRecordingGeneration
        audioRecordingBusy = true
        audioRecordingError = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { session.stop() }
                if (!isCurrentAudioRecording(mine, vault, notePath)) {
                    withContext(Dispatchers.IO) { Files.deleteIfExists(session.destination) }
                    return@launch
                }
                insertAudioAttachmentLink(relative)
                audioRecordingSession = null
                audioRecordingRelativePath = null
                pendingAudioPaths += relative
                val tree = withContext(Dispatchers.IO) { active.tree() }
                if (isCurrentAudioRecording(mine, vault, notePath)) vaultEntries = tree.entries
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentAudioRecording(mine, vault, notePath)) {
                    audioRecordingError = failure.message ?: "Audio recording could not be saved."
                    runCatching { withContext(Dispatchers.IO) { session.cancel() } }
                    audioRecordingSession = null
                    audioRecordingRelativePath = null
                }
            } finally {
                if (mine == audioRecordingGeneration) audioRecordingBusy = false
            }
        }
    }

    /** Cancels capture without adding an embed link. */
    fun cancelAudioRecording() {
        audioRecordingGeneration += 1
        val session = audioRecordingSession
        audioRecordingSession = null
        audioRecordingRelativePath = null
        audioRecordingBusy = false
        if (session != null) scope.launch(Dispatchers.IO) { session.cancel() }
    }

    /** Inserts a link to a saved WAV in the active draft at its current caret or selection. */
    fun insertAudioAttachmentLink(relativePath: String) {
        if (!editing) return
        val first = minOf(draftSelection.first, draftSelection.last)
        val last = maxOf(draftSelection.first, draftSelection.last)
        val selectionLength = if (first == last) 0 else last - first + 1
        val edit = audioAttachmentEdit(draft, first, selectionLength, relativePath)
        if (edit == null) {
            audioRecordingError = "The audio attachment path is invalid."
            return
        }
        updateDraft(edit.text, edit.selectionStart..edit.selectionStart)
    }

    /** Opens today's configured note, creating it only when the engine finds no existing file. */
    fun openDailyNote() {
        if (refuseWhileEditing("opening today's note") || busy || dailyNoteBusy) return
        val active = client ?: return
        val targetVault = openedVault ?: return
        val mine = ++dailyNoteGeneration
        val vaultGeneration = generation
        dailyNoteBusy = true
        error = null
        scope.launch {
            try {
                val config = withContext(Dispatchers.IO) { active.dailyNotesConfig() }
                if (!isCurrentDailyNote(mine, active, targetVault, vaultGeneration)) return@launch
                val datePath = TemplateProcessor().expand(
                    template = "{{date:${config.dateFormat}}}",
                    title = "",
                    config = TemplatesConfig(dateFormat = config.dateFormat),
                )
                val title = datePath.substringAfterLast('/')
                val body = config.template?.let { templatePath ->
                    withContext(Dispatchers.IO) {
                        val templateConfig = active.templatesConfig()
                        val template = active.readTemplate(templatePath)
                        TemplateProcessor().expand(template.source, title, templateConfig)
                    }
                } ?: ""
                if (!isCurrentDailyNote(mine, active, targetVault, vaultGeneration)) return@launch

                val opened = withContext(Dispatchers.IO) { active.dailyNote(title, body, datePath) }
                if (!isCurrentDailyNote(mine, active, targetVault, vaultGeneration)) return@launch
                val (listed, tree) = withContext(Dispatchers.IO) {
                    active.list() to active.tree()
                }
                if (!isCurrentDailyNote(mine, active, targetVault, vaultGeneration)) return@launch
                notes = notesInPaneOrder(listed.notes)
                vaultEntries = tree.entries
                select(opened.note)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentDailyNote(mine, active, targetVault, vaultGeneration)) {
                    error = describe(failure)
                }
            } finally {
                if (mine == dailyNoteGeneration && client === active && openedVault == targetVault) {
                    dailyNoteBusy = false
                }
            }
        }
    }

    /** Creates a uniquely prefixed Zettelkasten note, optionally expanded from its configured template. */
    fun createZettel() {
        if (refuseWhileEditing("creating a Zettelkasten note")) return
        val active = client ?: return
        launchQuery { active, mine ->
            val config = withContext(Dispatchers.IO) { active.zkPrefixerConfig() }
            if (!isCurrent(mine)) return@launchQuery
            val templatesConfig = withContext(Dispatchers.IO) { active.templatesConfig() }
            if (!isCurrent(mine)) return@launchQuery
            val processor = ZkPrefixerProcessor()
            val prefix = processor.prefix(config, templatesConfig)
            val title = uniqueZkPrefix(prefix, notes.map { it.path }.toSet())
            val templateSource = config.template?.let { path ->
                val template = withContext(Dispatchers.IO) { active.readTemplate(path) }
                if (!isCurrent(mine)) return@launchQuery
                template.source
            }
            val body = templateSource?.let { processor.expandTemplate(it, title, templatesConfig) }.orEmpty()
            var created = withContext(Dispatchers.IO) { active.createZettel(prefix, body) }
            if (!isCurrent(mine)) return@launchQuery
            if (created.title != title && templateSource != null) {
                val updatedBody = processor.expandTemplate(templateSource, created.title, templatesConfig)
                created = withContext(Dispatchers.IO) { active.setBody(created.path, updatedBody) }
                if (!isCurrent(mine)) return@launchQuery
            }
            val (listed, tree) = withContext(Dispatchers.IO) { active.list() to active.tree() }
            if (!isCurrent(mine)) return@launchQuery
            notes = notesInPaneOrder(listed.notes)
            vaultEntries = tree.entries
            select(created.note)
        }
    }

    /** Opens the ZK Prefixer settings and loads the vault's format and template choices. */
    fun openZkPrefixerSettings() {
        if (refuseWhileEditing("editing ZK Prefixer settings") || busy || zkPrefixerSettingsBusy) return
        val active = client ?: return
        val targetVault = openedVault ?: return
        val mine = ++zkPrefixerGeneration
        val vaultGeneration = generation
        zkPrefixerSettingsOpen = true
        zkPrefixerSettingsBusy = true
        zkPrefixerSettingsError = null
        scope.launch {
            try {
                val config = withContext(Dispatchers.IO) { active.zkPrefixerConfig() }
                if (!isCurrentZkPrefixerSettings(mine, active, targetVault, vaultGeneration)) return@launch
                val templates = withContext(Dispatchers.IO) { active.templates().templates.sorted() }
                if (!isCurrentZkPrefixerSettings(mine, active, targetVault, vaultGeneration)) return@launch
                zkPrefixerFormat = config.format
                zkPrefixerTemplate = config.template
                zkPrefixerTemplates = templates
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentZkPrefixerSettings(mine, active, targetVault, vaultGeneration)) {
                    zkPrefixerSettingsError = describe(failure)
                }
            } finally {
                if (mine == zkPrefixerGeneration) zkPrefixerSettingsBusy = false
            }
        }
    }

    /** Updates the unsaved ZK ID format in the settings dialog. */
    fun updateZkPrefixerFormat(format: String) {
        if (!zkPrefixerSettingsOpen || zkPrefixerSettingsBusy) return
        zkPrefixerFormat = format
        zkPrefixerSettingsError = null
    }

    /** Selects a template path, or `null` to create an empty body. */
    fun updateZkPrefixerTemplate(template: String?) {
        if (!zkPrefixerSettingsOpen || zkPrefixerSettingsBusy) return
        zkPrefixerTemplate = template
        zkPrefixerSettingsError = null
    }

    /** Saves the ZK ID format and optional template path to the current vault. */
    fun saveZkPrefixerSettings() {
        if (!zkPrefixerSettingsOpen || zkPrefixerSettingsBusy) return
        val active = client ?: return
        val targetVault = openedVault ?: return
        val config = ZkPrefixerConfig(zkPrefixerFormat, zkPrefixerTemplate)
        val mine = ++zkPrefixerGeneration
        val vaultGeneration = generation
        zkPrefixerSettingsBusy = true
        zkPrefixerSettingsError = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { active.setZkPrefixerConfig(config) }
                if (!isCurrentZkPrefixerSettings(mine, active, targetVault, vaultGeneration)) return@launch
                zkPrefixerFormat = saved.format
                zkPrefixerTemplate = saved.template
                zkPrefixerSettingsOpen = false
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrentZkPrefixerSettings(mine, active, targetVault, vaultGeneration)) {
                    zkPrefixerSettingsError = describe(failure)
                }
            } finally {
                if (mine == zkPrefixerGeneration) zkPrefixerSettingsBusy = false
            }
        }
    }

    /** Closes the settings dialog without saving its edits. */
    fun closeZkPrefixerSettings() {
        zkPrefixerGeneration += 1
        zkPrefixerSettingsOpen = false
        zkPrefixerSettingsBusy = false
        zkPrefixerSettingsError = null
    }

    /** Opens the selector and reads the current vault's template settings and relative paths. */
    fun openTemplateSelector() {
        if (!editing) return
        val active = client ?: return
        val targetPath = editedPath ?: return
        val configVaultPath = openedVault ?: return
        val mine = ++templateGeneration
        val vaultGeneration = generation
        if (templateConfigVaultPath != configVaultPath) {
            templateConfigVaultPath = configVaultPath
            savedTemplatesConfig = TemplatesConfig()
        }
        templateDialogOpen = true
        templateSettingsOpen = false
        templateBusy = true
        templateError = null
        templatePaths = emptyList()
        templatesConfig = savedTemplatesConfig
        scope.launch {
            try {
                val config = withContext(Dispatchers.IO) { active.templatesConfig() }
                if (!isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) return@launch
                templatesConfig = config
                savedTemplatesConfig = config
                val paths = withContext(Dispatchers.IO) { active.templates().templates.sorted() }
                if (!isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) return@launch
                templatePaths = paths
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                recordTemplateError(
                    mine = mine,
                    active = active,
                    vaultGeneration = vaultGeneration,
                    targetPath = targetPath,
                    failure = failure,
                )
            } finally {
                if (mine == templateGeneration) templateBusy = false
            }
        }
    }

    /** Opens the selector's configuration form. */
    fun openTemplateSettings() {
        if (!templateDialogOpen) return
        templateSettingsOpen = true
        templateError = null
    }

    /** Updates the configuration form without writing to the vault. */
    fun updateTemplatesConfig(config: TemplatesConfig) {
        if (!templateSettingsOpen) return
        templatesConfig = config
        templateError = null
    }

    /** Saves the settings to the vault; a rejected write leaves the form values in place. */
    fun saveTemplatesConfig() {
        if (!templateDialogOpen || !templateSettingsOpen || templateSaving) return
        val active = client ?: return
        val targetPath = editedPath ?: return
        val configVaultPath = openedVault ?: return
        val config = templatesConfig
        val mine = ++templateGeneration
        val vaultGeneration = generation
        templateSaving = true
        templateError = null
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { active.setTemplatesConfig(config) }
                if (!isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) return@launch
                templatesConfig = saved
                savedTemplatesConfig = saved
                templateConfigVaultPath = configVaultPath
                templateSettingsOpen = false
                templatePaths = emptyList()
                templateBusy = true
                val paths = withContext(Dispatchers.IO) { active.templates().templates.sorted() }
                if (!isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) return@launch
                templatePaths = paths
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                recordTemplateError(
                    mine = mine,
                    active = active,
                    vaultGeneration = vaultGeneration,
                    targetPath = targetPath,
                    failure = failure,
                )
            } finally {
                if (mine == templateGeneration) {
                    templateSaving = false
                    templateBusy = false
                }
            }
        }
    }

    /** Discards unsubmitted settings edits and returns to the template list. */
    fun closeTemplateSettings() {
        if (!templateSettingsOpen) return
        templatesConfig = savedTemplatesConfig
        templateSettingsOpen = false
        templateError = null
    }

    /** Closes the selector and makes any reply already in flight stale. */
    fun closeTemplateSelector() {
        templateGeneration += 1
        templateDialogOpen = false
        templateSettingsOpen = false
        templateBusy = false
        templateSaving = false
        templateError = null
        templatesConfig = savedTemplatesConfig
    }

    /** Reads, expands and inserts [path] into the draft without sending a note-write request. */
    fun insertTemplate(path: String) {
        if (!editing || !templateDialogOpen || templateBusy || path !in templatePaths) return
        val active = client ?: return
        val targetPath = editedPath ?: return
        val mine = ++templateGeneration
        val vaultGeneration = generation
        val config = templatesConfig
        templateBusy = true
        templateError = null
        scope.launch {
            try {
                val template = withContext(Dispatchers.IO) { active.readTemplate(path) }
                if (!isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) return@launch
                val title = selected?.takeIf { it.path == targetPath }?.title ?: return@launch
                val expanded = TemplateProcessor().expand(template.source, title, config)
                val first = minOf(draftSelection.first, draftSelection.last)
                val last = maxOf(draftSelection.first, draftSelection.last)
                val end = if (first == last) last else last + 1
                val insertion = insertTemplateText(draft, expanded, first, end)
                updateDraft(insertion.text, insertion.cursorUtf16..insertion.cursorUtf16)
                templateDialogOpen = false
                templateSettingsOpen = false
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                recordTemplateError(
                    mine = mine,
                    active = active,
                    vaultGeneration = vaultGeneration,
                    targetPath = targetPath,
                    failure = failure,
                )
            } finally {
                if (mine == templateGeneration) templateBusy = false
            }
        }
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
        if (audioRecording || audioRecordingBusy) {
            audioRecordingError = "Stop or cancel the recording before saving the note."
            return
        }
        // The draft is only ever written back to the note it was seeded from.
        val path = editedPath ?: return
        val target = selected?.takeIf { it.path == path } ?: return
        val body = draft
        backlinksError = null
        launchQuery { active, mine ->
            val saved = withContext(Dispatchers.IO) { active.setBody(target.title, body) }
            if (!isCurrent(mine)) return@launchQuery
            note = saved
            slideCount = withContext(Dispatchers.Default) { markdownSlides(noteBody(saved.source)).size }
            if (!isCurrent(mine)) return@launchQuery
            // A note retitled on disk is listed under its new title; the list stays the truth.
            val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
            selected = fresh
            refreshTab(saved.path, fresh)
            clearEdit(deletePendingAudio = false)
        }
    }

    /**
     * Toggles the task checkbox on one line of the shown note's body — the one write a rendered
     * checkbox makes.
     *
     * The click names the line the item was rendered from ([MarkdownListItem.line]); the toggle
     * edits exactly that line's `[ ]`↔`[x]` and sends the whole body through the same engine
     * `set-body` path the editor's save uses, so the frontmatter — which the body never carries —
     * stays byte-identical, and the note on screen is refreshed from the engine's answer.
     *
     * **When the note is not editable.** A click is refused while the editor holds a draft of the
     * note (the draft owns the body), when no vault is open or no note is shown, and when the line
     * the click names is not a task in the body as the engine last read it — which is what a click
     * on a stale render, or on a note whose body changed underneath it, is.
     */
    fun toggleTaskCheckbox(line: Int) {
        val active = client ?: return
        val shown = note ?: return
        if (editing) return
        val body = noteBody(shown.source)
        val updated = toggleTaskCheckboxLine(body, line) ?: return
        launchQuery { active, mine ->
            val saved = withContext(Dispatchers.IO) { active.setBody(shown.title, updated) }
            if (!isCurrent(mine)) return@launchQuery
            note = saved
            slideCount = withContext(Dispatchers.Default) { markdownSlides(noteBody(saved.source)).size }
            if (!isCurrent(mine)) return@launchQuery
            // A note retitled on disk is listed under its new title; the list stays the truth.
            val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
            selected = fresh
            refreshTab(saved.path, fresh)
            if (notePaneMode == NotePaneMode.Graph) loadGraph()
        }
    }

    /** Moves an outline section to [toLine] and refreshes the note from the engine's answer. */
    fun moveOutlineHeading(path: String, fromLine: Int, toLine: Int) {
        val active = client ?: return
        val shown = note ?: return
        if (editing || busy || selected?.path != path || shown.path != path) return
        val body = noteBody(shown.source)
        launchQuery { client, mine ->
            val updated = withContext(Dispatchers.Default) {
                moveMarkdownSection(body, fromLine, toLine)
            }
            if (updated == body || !isCurrent(mine)) return@launchQuery
            backlinksError = null
            val saved = withContext(Dispatchers.IO) { client.setBody(shown.path, updated) }
            if (!isCurrent(mine)) return@launchQuery
            note = saved
            val fresh = notes.firstOrNull { it.path == saved.path } ?: saved.note
            selected = fresh
            refreshTab(saved.path, fresh)
            reloadBacklinks(client, fresh, mine)
            reloadUnlinkedMentions(client, fresh, saved.title)
        }
    }

    /**
     * The type the create form starts on: the kind this vault uses most, or `Note` when it is not
     * clear.
     *
     * Counting the listing is enough: a vault where most notes are `Project` is one where the next
     * note probably is too, and a vault that is empty, or whose kinds are all blank, has no
     * preference to honour. Ties fall back to the alphabetically first kind so the field never
     * changes between two openings of the same vault.
     */
    fun suggestedType(): String =
        notes
            .groupingBy { it.kind.trim() }
            .eachCount()
            .entries
            .filter { it.key.isNotEmpty() }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .firstOrNull()
            ?.key
            ?: "Note"

    /** Opens the create-note form, unless there is no vault or a draft is pinned to the pane. */
    fun beginCreate() {
        if (client == null) return
        if (refuseWhileEditing("creating a note")) return
        // The form and the palette both own the keyboard, so opening one puts the other away.
        closeQuickSwitcher()
        closeCommandPalette()
        createError = null
        createBusy = false
        creating = true
    }

    /** Closes the create-note form without sending anything. */
    fun cancelCreate() {
        if (!creating) return
        creating = false
        createBusy = false
        createError = null
    }

    /**
     * Creates a note with [title], an optional [type] and optional [tags], and opens it in a tab.
     *
     * The title is validated here, before any request: a blank one is refused in [createError] and
     * nothing is sent, so the form can say what is missing instead of the engine echoing it back.
     * A duplicate title is deliberately not checked — the engine numbers the second file and never
     * replaces the first, so two notes may share a title — and a successful create closes the form.
     *
     * The answer is the note as `show` publishes it, so the new note is opened from the engine's own
     * text and the listing is refreshed behind it: the tree gains the note in the folder its path
     * names, which for a created note is the notes root. A create that fails leaves the form open
     * with the engine's message in [createError] and opens no tab.
     */
    fun createNote(title: String, type: String? = null, tags: List<String> = emptyList()) {
        val active = client ?: return
        if (refuseWhileEditing("creating a note")) return
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            createError = "A note needs a title."
            return
        }
        val kind = type?.trim()?.takeIf { it.isNotEmpty() }
        createError = null
        createBusy = true
        val mine = begin()
        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) { active.create(trimmed, kind, tags) }
                if (!isCurrent(mine)) return@launch
                // The vault holds one more file, so the listing is re-read before the tab opens:
                // the tree and the switcher both read the vault, not the note that was just made.
                val listed = withContext(Dispatchers.IO) { active.list() }
                if (!isCurrent(mine)) return@launch
                notes = notesInPaneOrder(listed.notes)
                val fresh = notes.firstOrNull { it.path == created.path } ?: created.note
                tabs = tabs.filterNot { it.path == fresh.path } + fresh
                selected = fresh
                note = created
                // A note that did not exist a moment ago cannot have backlinks yet.
                backlinks = emptyList()
                backlinksError = null
                clearUnlinkedMentions()
                creating = false
                createBusy = false
                createError = null
                reloadUnlinkedMentions(active, fresh)
                // The pane keeps its view: a create from the graph replaces what it is centred on.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    // The form stays open with the engine's own words, so the title is not retyped.
                    createError = describe(failure)
                    createBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Opens the rename dialog on [target], seeded with the title the note has now.
     *
     * The form belongs to the state for the same reason the create form does: opening it, refusing
     * a blank title, sending the request and closing it on success are all reachable without a
     * composition. A draft pins the pane to the note being edited, so renaming is refused with the
     * same sentence the rest of the pane uses until the draft is saved or cancelled.
     */
    fun beginRename(target: NoteRef? = selected) {
        if (client == null) return
        val note = target ?: return
        if (refuseWhileEditing("renaming it")) return
        // The palette and the two forms all own the keyboard, so opening one puts the others away.
        closeQuickSwitcher()
        closeCommandPalette()
        cancelCreate()
        renameError = null
        renameBusy = false
        renameTarget = note
        renaming = true
    }

    /** Closes the rename dialog without sending anything. */
    fun cancelRename() {
        if (!renaming && renameTarget == null) return
        renaming = false
        renameTarget = null
        renameBusy = false
        renameError = null
    }

    /** Drops the notice a rename left behind, which is what its own dismiss control does. */
    fun dismissRenameNotice() {
        renameNotice = null
    }

    /**
     * Renames [renameTarget] to [title]: the file takes the new name, the tab and the tree row
     * follow it, and the notes that linked here are rewritten by the engine.
     *
     * The title is validated here, before any request: a blank one is refused in [renameError] and
     * nothing is sent, exactly as the create form refuses one. The vault is re-listed afterwards
     * because the tree is ordered by title and the row's path changed, so a rename can move the row
     * as well as relabel it. The open tab is found by the path the note **had** — the engine
     * publishes it as `previous_path`, because a tab cannot be looked up by a path that did not
     * exist a moment ago — and is edited in place, so it keeps its position in the strip.
     *
     * The engine answers with how many notes it rewrote to follow the new name, and that count is
     * [renameNotice] — a quiet strip, never a dialog. Links are what the Backlinks pane lists, so it
     * is re-read rather than left naming a path that no longer exists.
     */
    fun renameNote(title: String) {
        val active = client ?: return
        val target = renameTarget ?: return
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            renameError = "A note needs a title."
            return
        }
        renameError = null
        renameBusy = true
        val mine = begin()
        scope.launch {
            try {
                val renamed = withContext(Dispatchers.IO) { active.rename(target.title, trimmed) }
                if (!isCurrent(mine)) return@launch
                // The tree is sorted by title, so the listing decides where the row belongs now.
                val listed = withContext(Dispatchers.IO) { active.list() }
                if (!isCurrent(mine)) return@launch
                notes = notesInPaneOrder(listed.notes)
                // A rename is a path change, so the structure is re-read with the listing: the row
                // the note had must not outlive it.
                vaultEntries = withContext(Dispatchers.IO) { active.tree() }.entries
                if (!isCurrent(mine)) return@launch
                val fresh = notes.firstOrNull { it.path == renamed.path } ?: renamed.note
                // The file moved: the tab is the one that held the old path, and it keeps its place.
                val previous = renamed.previousPath ?: target.path
                val wasActive = selected?.path == previous
                refreshTab(previous, fresh)
                if (wasActive) {
                    selected = fresh
                    note = renamed
                }
                renaming = false
                renameTarget = null
                renameBusy = false
                renameNotice = renamedNotice(renamed.title, renamed.rewritten, renamed.brokenLinks)
                if (wasActive) {
                    clearUnlinkedMentions()
                    reloadBacklinks(active, fresh, mine)
                    reloadUnlinkedMentions(active, fresh)
                } else {
                    selected?.let { reloadUnlinkedMentions(active, it) }
                }
                // The graph is the pane's other view of the same note, so its labels follow.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    // The dialog stays open with the engine's own words, so the title is not retyped.
                    renameError = describe(failure)
                    renameBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Moves [target] to the vault's trash, closes every tab showing it and re-lists the vault.
     *
     * The engine never deletes the file, so a mistake is recoverable from `<vault>/.trash`; that is
     * also why the window asks nothing before doing it. A failed delete changes nothing: the
     * listing, the tabs, the selection and the pane are only written once the engine has answered,
     * so a refusal leaves everything exactly as it was and only the error banner says why.
     *
     * The note being edited keeps the pane until it is saved or cancelled, exactly as closing its
     * tab does; deleting another note while a draft is open takes nothing away from the draft.
     */
    fun delete(target: NoteRef) {
        val active = client ?: return
        if (editing && selected?.path == target.path) {
            refuseWhileEditing("deleting it")
            return
        }
        val mine = begin()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { active.delete(target.title) }
                if (!isCurrent(mine)) return@launch
                val listed = withContext(Dispatchers.IO) { active.list() }
                if (!isCurrent(mine)) return@launch
                notes = notesInPaneOrder(listed.notes)
                val wasActive = selected?.path == target.path
                val index = tabs.indexOfFirst { it.path == target.path }
                if (index >= 0) tabs = tabs.toMutableList().also { it.removeAt(index) }
                // A notice about links the deleted note took part in would outlive the note.
                renameNotice = null
                if (!wasActive) {
                    // The deleted note may have been one of the notes pointing at the one on
                    // screen, so that panel is re-read instead of keeping a row that cannot open.
                    selected?.let {
                        reloadBacklinks(active, it, mine)
                        reloadUnlinkedMentions(active, it)
                    }
                    return@launch
                }
                // The tab that was on the right takes over, then the one on the left, as closing a
                // tab already does; with none left the pane returns to its empty state.
                val neighbour = tabs.getOrNull(index) ?: tabs.lastOrNull()
                if (neighbour == null) showNothing() else select(neighbour)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) error = describe(failure)
            } finally {
                end(mine)
            }
        }
    }

    /** Moves the note on screen to the trash: what the pane's action and `Cmd+Backspace` call. */
    fun deleteSelected() {
        selected?.let(::delete)
    }

    /**
     * Closes every explorer form and its busy and error state, without touching anything else.
     *
     * Opening a vault, closing it and leaving one form for another all reach here, so the five
     * forms cannot be on screen at once and a closed vault cannot leave a form behind.
     */
    private fun clearExplorerForms() {
        creatingNoteFolder = null
        createNoteInBusy = false
        createNoteInError = null
        creatingFolderParent = null
        createFolderBusy = false
        createFolderError = null
        moving = false
        moveTarget = null
        moveRenames = false
        moveBusy = false
        moveError = null
        trashTarget = null
        trashBusy = false
        trashError = null
    }

    /** Opens the note-creation form on [folder]; an empty string is the vault root. */
    fun beginCreateNoteIn(folder: String) {
        if (client == null) return
        if (refuseWhileEditing("creating a note")) return
        // The five forms all own the keyboard, so opening one puts the others away.
        closeQuickSwitcher()
        closeCommandPalette()
        cancelCreate()
        cancelCreateFolderIn()
        cancelTreeMove()
        cancelTrash()
        createNoteInError = null
        createNoteInBusy = false
        creatingNoteFolder = folder
    }

    /** Closes the note-creation form without sending anything. */
    fun cancelCreateNoteIn() {
        if (creatingNoteFolder == null) return
        creatingNoteFolder = null
        createNoteInBusy = false
        createNoteInError = null
    }

    /** Closes the folder-creation form without sending anything. */
    fun cancelCreateFolderIn() {
        if (creatingFolderParent == null) return
        creatingFolderParent = null
        createFolderBusy = false
        createFolderError = null
    }

    /** Closes the tree's rename-or-move dialog without sending anything. */
    fun cancelTreeMove() {
        if (!moving && moveTarget == null) return
        moving = false
        moveTarget = null
        moveRenames = false
        moveBusy = false
        moveError = null
    }

    /** Closes the trash confirmation without sending anything. */
    fun cancelTrash() {
        if (trashTarget == null) return
        trashTarget = null
        trashBusy = false
        trashError = null
    }

    /** Drops the notice a move left behind, which is what its own dismiss control does. */
    fun dismissMoveNotice() {
        moveNotice = null
    }

    /**
     * Opens the snapshot browser of the shown note and reads its history.
     *
     * The browser is refused while a draft is open, with the same sentence every other dialog
     * uses: its restore rewrites the whole file of the note the draft belongs to, and a history
     * read beside an unsaved draft would invite exactly that. Opening it puts the palettes away,
     * as every other owner of the keyboard does.
     */
    fun beginSnapshots() {
        if (client == null) return
        val shown = note ?: return
        if (refuseWhileEditing("viewing its snapshots")) return
        closeQuickSwitcher()
        closeCommandPalette()
        restoreError = null
        restoreBusy = false
        restoreTarget = null
        snapshotsOpen = true
        loadSnapshots(shown.title)
    }

    /** Closes the browser and its restore confirmation without sending anything. */
    fun cancelSnapshots() {
        if (!snapshotsOpen && snapshotsNote == null) return
        snapshotsGeneration += 1
        snapshotsOpen = false
        snapshotsNote = null
        snapshotEntries = emptyList()
        snapshotsBusy = false
        snapshotsError = null
        restoreError = null
        restoreBusy = false
        restoreTarget = null
    }

    /**
     * Reads the history of [title] off the UI thread, in the engine's own order.
     *
     * The query carries its own generation rather than the window's, so a slow history never
     * holds up the note it belongs to and an answer for a closed browser is dropped on its own.
     */
    private fun loadSnapshots(title: String) {
        val active = client ?: return
        snapshotsGeneration += 1
        val mine = snapshotsGeneration
        snapshotsNote = title
        snapshotsBusy = true
        snapshotsError = null
        scope.launch {
            try {
                val history = withContext(Dispatchers.IO) { active.snapshots(title) }
                if (mine != snapshotsGeneration) return@launch
                snapshotEntries = history.snapshots
                snapshotsBusy = false
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (mine == snapshotsGeneration) {
                    snapshotsError = describe(failure)
                    snapshotsBusy = false
                }
            }
        }
    }

    /**
     * Opens the restore confirmation on [entry], the step between the click and the engine.
     *
     * Nothing is sent until [confirmRestore] says so: the restore rewrites the whole file —
     * frontmatter included — so the click asks first, exactly as trashing does.
     */
    fun beginRestore(entry: SnapshotEntry) {
        if (client == null) return
        restoreError = null
        restoreTarget = entry
    }

    /** Closes the restore confirmation without sending anything. */
    fun cancelRestore() {
        if (restoreTarget == null && !restoreBusy) return
        restoreTarget = null
        restoreBusy = false
        restoreError = null
    }

    /**
     * Sends the confirmed restore of [restoreTarget] and settles the note behind it.
     *
     * The engine rewrites the whole file — frontmatter included — so a draft open on the note is
     * refused first, with the same sentence every other mutation of that file uses. A landed
     * restore publishes the note the engine answered with, re-lists the vault when the frontmatter
     * the note had changed its title or kind, and re-reads the history: the restore itself is now
     * the newest snapshot, and the browser the user is looking at is where that shows.
     */
    fun confirmRestore() {
        val active = client ?: return
        val target = restoreTarget ?: return
        val title = snapshotsNote ?: note?.title ?: return
        if (refuseWhileEditing("restoring a snapshot")) return
        restoreError = null
        restoreBusy = true
        val mine = begin()
        scope.launch {
            try {
                val restored = withContext(Dispatchers.IO) { active.restoreSnapshot(title, target.index) }
                if (!isCurrent(mine)) return@launch
                note = restored
                // The frontmatter the note had is back now, so its title or kind may have changed
                // with it: the listing is the truth about the row the tree shows.
                val listed = notes.firstOrNull { it.path == restored.path }
                if (listed != null && listed != restored.note) {
                    notes = notesInPaneOrder(withContext(Dispatchers.IO) { active.list() }.notes)
                    if (!isCurrent(mine)) return@launch
                    vaultEntries = withContext(Dispatchers.IO) { active.tree() }.entries
                    if (!isCurrent(mine)) return@launch
                }
                val fresh = notes.firstOrNull { it.path == restored.path } ?: restored.note
                selected = fresh
                refreshTab(restored.path, fresh)
                reloadUnlinkedMentions(active, fresh)
                restoreTarget = null
                restoreBusy = false
                restoreError = null
                // The browser is the one place the restore shows itself: the entry it just wrote
                // is the newest one the engine answers with now.
                loadSnapshots(restored.title)
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: EngineRequestException) {
                if (isCurrent(mine)) {
                    // The engine wrote nothing; its own words are what the dialog shows.
                    restoreError = failure.engineMessage
                    restoreBusy = false
                }
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    restoreError = describe(failure)
                    restoreBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /** Opens the vault menu of the vault bar — the glyph and the palette command share it. */
    fun openVaultMenu() {
        if (client == null) return
        closeQuickSwitcher()
        closeCommandPalette()
        vaultMenuOpen = true
    }

    /** Closes the vault menu. */
    fun closeVaultMenu() {
        vaultMenuOpen = false
    }

    /** Opens the manage-vaults dialog over the vault screen. */
    fun beginManageVaults() {
        if (client == null) return
        closeVaultMenu()
        managingVaults = true
    }

    /** Closes the manage-vaults dialog without removing anything. */
    fun cancelManageVaults() {
        if (!managingVaults) return
        managingVaults = false
    }

    /**
     * Creates an empty note named [name] inside [creatingNoteFolder] with `new-note` and opens it.
     *
     * The name is turned into the path the command takes: the form's folder in front, and the
     * `.md` the note needs appended when the user did not type it — a name the user wrote as
     * `plan.md` reaches the engine exactly as it was typed. The engine creates the folders the
     * path names and answers with the file as it reads, so the new note is opened from the
     * engine's own text and the structure and the listing are refreshed behind it.
     *
     * A blank name is refused here, before any request. A path a file already occupies, a folder
     * that would climb out of the notes root and every other refusal are the engine's own words in
     * [createNoteInError], with the form left open so the name is not retyped.
     */
    fun createNoteIn(name: String) {
        val active = client ?: return
        val folder = creatingNoteFolder ?: return
        if (refuseWhileEditing("creating a note")) return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            createNoteInError = "A note needs a name."
            return
        }
        val fileName = if (trimmed.endsWith(".md")) trimmed else "$trimmed.md"
        val path = if (folder.isEmpty()) fileName else "$folder/$fileName"
        createNoteInError = null
        createNoteInBusy = true
        val mine = begin()
        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) { active.newNote(path) }
                if (!isCurrent(mine)) return@launch
                settleAfterMutation(active, mine)
                if (!isCurrent(mine)) return@launch
                val fresh = notes.firstOrNull { it.path == created.path } ?: created.note
                tabs = tabs.filterNot { it.path == fresh.path } + fresh
                selected = fresh
                note = created
                // A note that did not exist a moment ago cannot have backlinks yet.
                backlinks = emptyList()
                backlinksError = null
                clearUnlinkedMentions()
                creatingNoteFolder = null
                createNoteInBusy = false
                createNoteInError = null
                reloadUnlinkedMentions(active, fresh)
                // The pane keeps its view: a create from the graph replaces what it is centred on.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    createNoteInError = describe(failure)
                    createNoteInBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /** Opens the folder-creation form on [parent]; an empty string is the vault root. */
    fun beginCreateFolderIn(parent: String) {
        if (client == null) return
        if (refuseWhileEditing("creating a folder")) return
        closeQuickSwitcher()
        closeCommandPalette()
        cancelCreate()
        cancelCreateNoteIn()
        cancelTreeMove()
        cancelTrash()
        createFolderError = null
        createFolderBusy = false
        creatingFolderParent = parent
    }

    /**
     * Creates a folder named [name] inside [creatingFolderParent] with `new-folder`.
     *
     * The engine creates the folders the path names, above the last one too, and the structure is
     * refreshed so the new folder is on screen at once: an empty folder is a place to create a
     * note, which is why it is part of the tree at all. Nothing else changes — no note is selected
     * or read — and a refusal is the engine's own words in [createFolderError] with the form left
     * open.
     */
    fun createFolderIn(name: String) {
        val active = client ?: return
        val parent = creatingFolderParent ?: return
        if (refuseWhileEditing("creating a folder")) return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            createFolderError = "A folder needs a name."
            return
        }
        val path = if (parent.isEmpty()) trimmed else "$parent/$trimmed"
        createFolderError = null
        createFolderBusy = true
        val mine = begin()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { active.newFolder(path) }
                if (!isCurrent(mine)) return@launch
                settleAfterMutation(active, mine)
                if (!isCurrent(mine)) return@launch
                creatingFolderParent = null
                createFolderBusy = false
                createFolderError = null
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    createFolderError = describe(failure)
                    createFolderBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Opens the tree's dialog on [target] in its rename mode: one name, inside the folder it is in.
     *
     * [target] is the vault-relative path of a note or a folder; the dialog is seeded with the
     * path's own name. Renaming is a move within the folder, so it is the same command the move is,
     * and the engine rewrites the links that resolved here either way.
     */
    fun beginTreeRename(target: String) {
        beginTreeMoveOn(target, renames = true)
    }

    /**
     * Opens the tree's dialog on [target] in its move mode: a destination folder, with the name it
     * already has.
     *
     * The dialog is the way a move happens here, rather than a drag: one field the destination
     * folder is typed into — empty for the vault root — is the interaction a test can pin and a
     * keyboard can drive, and the engine's own refusals — an occupied destination, a path that
     * climbs out of the notes root — come back as words in it instead of as a drag that quietly
     * did nothing.
     */
    fun beginTreeMove(target: String) {
        beginTreeMoveOn(target, renames = false)
    }

    private fun beginTreeMoveOn(target: String, renames: Boolean) {
        if (client == null) return
        closeQuickSwitcher()
        closeCommandPalette()
        cancelCreate()
        cancelCreateNoteIn()
        cancelCreateFolderIn()
        cancelTrash()
        moveError = null
        moveBusy = false
        moveTarget = target
        moveRenames = renames
        moving = true
    }

    /**
     * Renames the dialog's target to [name]: a move within the folder it is in.
     *
     * A note keeps its `.md`: a name without it is refused here, before any request, because a
     * note the indexer can no longer see is not a rename. The structure and the listing are
     * refreshed afterwards, and the tab and the selection follow the note to its new path.
     */
    fun commitTreeRename(name: String) {
        val from = moveTarget ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            moveError = "A name cannot be empty."
            return
        }
        val parent = from.substringBeforeLast('/', missingDelimiterValue = "")
        val newPath = if (parent.isEmpty()) trimmed else "$parent/$trimmed"
        if (from.endsWith(".md") && !newPath.endsWith(".md")) {
            moveError = "A note's name ends with .md."
            return
        }
        commitTreeMoveTo(newPath)
    }

    /**
     * Moves the dialog's target into [destinationFolder], keeping the name it has.
     *
     * An empty destination is the vault root. The path is composed here and refused only by the
     * engine when it cannot be made — an occupied destination, a path outside the notes root — so
     * the dialog's words are always the engine's reasons.
     */
    fun commitTreeMove(destinationFolder: String) {
        val from = moveTarget ?: return
        val destination = destinationFolder.trim().trim('/')
        val name = from.substringAfterLast('/')
        val newPath = if (destination.isEmpty()) name else "$destination/$name"
        commitTreeMoveTo(newPath)
    }

    /**
     * Sends the dialog's move of [moveTarget] to [newPath] and settles the vault behind it.
     *
     * A move onto the path it already has is nothing: the dialog closes and no request is sent,
     * because the engine answers a move like that with counters at zero and nothing touched. The
     * selection follows the note it was on — to its new path when it moved, or when the folder
     * holding it did — and the pane re-reads the note and its backlinks there, since the file the
     * pane was reading has a new path now. The quiet notice counts the links the engine rewrote.
     */
    private fun commitTreeMoveTo(newPath: String) {
        val active = client ?: return
        val from = moveTarget ?: return
        if (blocksDraft(from)) {
            refuseWhileEditing("moving it")
            return
        }
        if (newPath == from) {
            cancelTreeMove()
            return
        }
        moveError = null
        moveBusy = true
        val mine = begin()
        scope.launch {
            try {
                val moved = withContext(Dispatchers.IO) { active.move(from, newPath) }
                if (!isCurrent(mine)) return@launch
                settleAfterMutation(
                    active = active,
                    mine = mine,
                    movedFrom = moved.previousPath,
                    movedTo = moved.path,
                )
                if (!isCurrent(mine)) return@launch
                moving = false
                moveTarget = null
                moveRenames = false
                moveBusy = false
                moveError = null
                if (moved.linksUpdated > 0) {
                    moveNotice = movedNotice(
                        name = moved.path.substringAfterLast('/'),
                        linksUpdated = moved.linksUpdated,
                        updatedNotes = moved.updatedPaths.size,
                    )
                }
                // The graph is the pane's other view of the same note, so its labels follow.
                if (notePaneMode == NotePaneMode.Graph) loadGraph()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    // The dialog stays open with the engine's own words, so the path is not retyped.
                    moveError = describe(failure)
                    moveBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Opens the trash confirmation on [target], the vault-relative path of a note or a folder.
     *
     * Nothing is sent until [confirmTrash] says so: the confirmation is the one step between the
     * click and the OS trash, and cancelling it sends nothing at all.
     */
    fun beginTrash(target: String) {
        if (client == null) return
        if (blocksDraft(target)) {
            refuseWhileEditing("trashing it")
            return
        }
        closeQuickSwitcher()
        closeCommandPalette()
        cancelCreate()
        cancelCreateNoteIn()
        cancelCreateFolderIn()
        cancelTreeMove()
        trashError = null
        trashBusy = false
        trashTarget = target
    }

    /**
     * Sends the confirmed trash of [trashTarget] and settles the vault behind it.
     *
     * The engine hands the file to the OS trash — never a permanent deletion, and a refusal leaves
     * it exactly where it was, with the engine's own words in [trashError] and the confirmation
     * still on screen. The structure and the listing are refreshed only once the engine has
     * answered, so a refused trash changes nothing at all; the settlement is the same one every
     * mutation uses, with the trashed path as what the tabs and the selection have to let go of.
     */
    fun confirmTrash() {
        val active = client ?: return
        val target = trashTarget ?: return
        if (blocksDraft(target)) {
            refuseWhileEditing("trashing it")
            return
        }
        trashError = null
        trashBusy = true
        val mine = begin()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { active.trash(target) }
                if (!isCurrent(mine)) return@launch
                settleAfterMutation(active, mine, removedPath = target)
                // The settlement may select a surviving tab, and a selection moves the generation
                // on — that staleness is about vault-wide state, not about this confirmation,
                // which has already succeeded. The dialog closes while the confirmation it shows
                // is still this one; a newer confirmation owns the dialog by then and keeps it.
                if (trashTarget == target) {
                    trashTarget = null
                    trashBusy = false
                    trashError = null
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (isCurrent(mine)) {
                    trashError = describe(failure)
                    trashBusy = false
                }
            } finally {
                end(mine)
            }
        }
    }

    /**
     * Whether the draft the pane is editing pins [target], so the mutation would take the file the
     * text belongs to away: the note itself, or a folder that holds it.
     *
     * Moving or trashing anything else leaves the draft alone, exactly as closing another note's
     * tab does; this is the one file a mutation may not take while its text is unsaved.
     */
    private fun blocksDraft(target: String): Boolean {
        val path = editedPath ?: return false
        return editing && (path == target || path.startsWith("$target/"))
    }

    /**
     * Re-reads the vault after a mutation and settles the listing, the structure, the tabs and the
     * selection from what the engine answered.
     *
     * Every explorer mutation reaches here exactly once it has succeeded, so the tree on screen is
     * always the vault as the engine left it and never an optimistic guess. [movedFrom] and
     * [movedTo] are the paths a move answered with; [removedPath] is what a trash took. The
     * selection follows the note it was on: to its new path when the move moved it — the note
     * itself, or a folder that held it — kept where it was when it survived untouched, and let go
     * of, with the tab beside it taking over, when the trash took it away.
     */
    private suspend fun settleAfterMutation(
        active: OnyxClient,
        mine: Int,
        movedFrom: String? = null,
        movedTo: String? = null,
        removedPath: String? = null,
    ) {
        val listed = withContext(Dispatchers.IO) { active.list() }
        if (!isCurrent(mine)) return
        notes = notesInPaneOrder(listed.notes)
        vaultEntries = withContext(Dispatchers.IO) { active.tree() }.entries
        if (!isCurrent(mine)) return
        val selectedPath = selected?.path ?: return
        val movedHere = movedFrom != null && movedTo != null &&
            (selectedPath == movedFrom || selectedPath.startsWith("$movedFrom/"))
        val targetPath = when {
            movedFrom != null && movedTo != null && movedHere ->
                movedTo + selectedPath.removePrefix(movedFrom)
            else -> selectedPath
        }
        val fresh = notes.firstOrNull { it.path == targetPath }
        if (fresh != null) {
            selected = fresh
            refreshTab(selectedPath, fresh)
            if (removedPath != null) {
                // A trashed folder takes the tabs of every note under it with it.
                tabs = tabs.filterNot { it.path.startsWith("$removedPath/") }
            }
            if (movedHere) {
                // The file the pane was reading has a new path now, so the note and its backlinks
                // are read again where it is.
                load(active, fresh, mine)
            } else {
                reloadUnlinkedMentions(active, fresh)
            }
            return
        }
        // The note the pane was reading is gone — the trash took it, or a folder that held it.
        // Its tab goes with it, and the tab that was beside it takes over, as closing a tab does.
        val index = tabs.indexOfFirst { it.path == selectedPath }
        tabs = tabs.filterNot { tab ->
            tab.path == selectedPath || (removedPath != null && tab.path.startsWith("$removedPath/"))
        }
        val neighbour = tabs.getOrNull(index) ?: tabs.lastOrNull()
        if (neighbour == null) showNothing() else select(neighbour)
    }

    /**
     * The one sentence a move leaves behind: where the file went, and how many links followed it.
     *
     * It reports what the engine did — [linksUpdated] `[[...]]` references rewritten in
     * [updatedNotes] notes — in the same quiet voice the rename notice uses, because the move
     * already succeeded and the reader only needs to be told what changed around them.
     */
    internal fun movedNotice(name: String, linksUpdated: Int, updatedNotes: Int): String {
        val base = "Moved $name."
        if (linksUpdated <= 0) return base
        val links = if (linksUpdated == 1) "1 link" else "$linksUpdated links"
        val notes = when (updatedNotes) {
            1 -> "1 note"
            else -> "$updatedNotes notes"
        }
        return "$base Updated $links in $notes."
    }

    /** Opens the quick switcher, unless there is no vault or a draft is pinned to the pane. */
    fun openQuickSwitcher() {
        if (client == null) return
        if (refuseWhileEditing("opening the quick switcher")) return
        closeGlobalSearch()
        closeCommandPalette()
        quickSwitcherOpen = true
        updateQuickSwitcherQuery("")
    }

    /** Opens the persistent global-search surface, unless there is no vault or a draft is pinned. */
    fun openGlobalSearch() {
        if (client == null) return
        if (refuseWhileEditing("searching the vault")) return
        closeQuickSwitcher()
        closeCommandPalette()
        globalSearchOpen = true
    }

    /** Closes global search and cancels in-flight work, while retaining the query for this session. */
    fun closeGlobalSearch() {
        if (!globalSearchOpen && globalSearchJob == null && !globalSearchBusy) return
        globalSearchJob?.cancel()
        globalSearchJob = null
        globalSearchGeneration += 1
        globalSearchOpen = false
        globalSearchBusy = false
        globalSearchError = null
    }

    /** Replaces the global-search query and asks the engine after typing pauses. */
    fun updateGlobalSearchQuery(text: String) {
        if (!globalSearchOpen) return
        globalSearchQuery = text
        globalSearchJob?.cancel()
        globalSearchJob = null
        globalSearchGeneration += 1
        val mine = globalSearchGeneration
        globalSearchError = null
        globalSearchWarnings = emptyList()
        val query = text.trim()
        val active = client
        if (query.isEmpty() || active == null) {
            globalSearchResults = emptyList()
            globalSearchBusy = false
            return
        }
        globalSearchResults = emptyList()
        globalSearchBusy = true
        globalSearchJob = scope.launch {
            delay(QUICK_SWITCHER_DEBOUNCE_MS)
            if (mine != globalSearchGeneration) return@launch
            try {
                val found = withContext(Dispatchers.IO) { active.globalSearch(query) }
                if (mine != globalSearchGeneration) return@launch
                globalSearchResults = found.results
                globalSearchWarnings = found.warnings
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (mine == globalSearchGeneration) {
                    globalSearchResults = emptyList()
                    globalSearchWarnings = emptyList()
                    globalSearchError = describe(failure)
                }
            } finally {
                if (mine == globalSearchGeneration) globalSearchBusy = false
            }
        }
    }

    /** Opens a matching note while leaving global search visible; attachment opening belongs to a host. */
    fun openGlobalSearchResult(result: GlobalSearchHit) {
        if (result.type != "note") return
        notes.firstOrNull { it.path == result.path }?.let(::select)
    }

    private fun resetGlobalSearch() {
        closeGlobalSearch()
        globalSearchQuery = ""
        globalSearchResults = emptyList()
        globalSearchWarnings = emptyList()
        globalSearchError = null
    }

    /** Closes the palette and forgets its query, its results and any answer still in flight. */
    fun closeQuickSwitcher() {
        quickSwitcherJob?.cancel()
        quickSwitcherJob = null
        // Moving the generation on is what makes an answer already on its way a stale answer.
        quickSwitcherGeneration += 1
        quickSwitcherOpen = false
        quickSwitcherQuery = ""
        quickSwitcherResults = emptyList()
        quickSwitcherSelection = 0
        quickSwitcherBusy = false
        quickSwitcherError = null
    }

    /**
     * Replaces the palette's query and asks the engine for matches once the typing pauses.
     *
     * Every keystroke replaces the search it supersedes and moves the generation on, so a slow
     * answer to an older query is dropped instead of filling the list with notes that do not match
     * what is on screen. The search runs on [Dispatchers.IO] like every other query, so a large
     * vault never holds a frame, and an empty query is answered locally instead of asked for.
     */
    fun updateQuickSwitcherQuery(text: String) {
        if (!quickSwitcherOpen) return
        quickSwitcherQuery = text
        quickSwitcherJob?.cancel()
        quickSwitcherJob = null
        quickSwitcherGeneration += 1
        val mine = quickSwitcherGeneration
        quickSwitcherSelection = 0
        quickSwitcherError = null
        val query = text.trim()
        val active = client
        if (query.isEmpty() || active == null) {
            quickSwitcherResults = emptyList()
            quickSwitcherBusy = false
            return
        }
        quickSwitcherBusy = true
        quickSwitcherJob = scope.launch {
            delay(QUICK_SWITCHER_DEBOUNCE_MS)
            if (mine != quickSwitcherGeneration) return@launch
            try {
                val found = withContext(Dispatchers.IO) { active.search(query) }
                if (mine != quickSwitcherGeneration) return@launch
                quickSwitcherResults = notesInPaneOrder(found.notes)
                quickSwitcherSelection = 0
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                if (mine == quickSwitcherGeneration) {
                    quickSwitcherResults = emptyList()
                    quickSwitcherError = describe(failure)
                }
            } finally {
                if (mine == quickSwitcherGeneration) quickSwitcherBusy = false
            }
        }
    }

    /** Moves the palette's highlight [delta] rows, wrapping at either end. */
    fun moveQuickSwitcherSelection(delta: Int) {
        val count = quickSwitcherResults.size
        if (count == 0) return
        quickSwitcherSelection = ((quickSwitcherSelection + delta) % count + count) % count
    }

    /** Opens the note the palette highlights in a tab and closes the palette. */
    fun openQuickSwitcherSelection() {
        val target = quickSwitcherResults.getOrNull(quickSwitcherSelection)
        closeQuickSwitcher()
        if (target != null) select(target)
    }

    /**
     * Opens the command palette, unless there is no vault.
     *
     * Unlike the quick switcher, the palette opens while a draft is on purpose: its editor commands
     * — saving, cancelling, the format toggles — are exactly what the user needs mid-edit. Opening
     * it puts the quick switcher away, as every other keyboard owner does.
     */
    fun openCommandPalette() {
        if (client == null) return
        closeQuickSwitcher()
        closeGlobalSearch()
        commandPaletteOpen = true
        updateCommandPaletteQuery("")
    }

    /** Closes the command palette and forgets its query and highlight. */
    fun closeCommandPalette() {
        if (!commandPaletteOpen && commandPaletteQuery.isEmpty()) return
        commandPaletteOpen = false
        commandPaletteQuery = ""
        commandPaletteSelection = 0
    }

    /** Replaces the palette's query; a new query restarts the highlight at the first command. */
    fun updateCommandPaletteQuery(text: String) {
        if (!commandPaletteOpen) return
        commandPaletteQuery = text
        commandPaletteSelection = 0
    }

    /** Moves the palette's highlight [delta] rows over the visible list, wrapping at either end. */
    fun moveCommandPaletteSelection(delta: Int) {
        val count = commandPaletteResults().size
        if (count == 0) return
        commandPaletteSelection = ((commandPaletteSelection + delta) % count + count) % count
    }

    /** Runs the command the palette highlights and closes the palette, whatever the command does. */
    fun runCommandPaletteSelection() {
        val command = commandPaletteResults().getOrNull(commandPaletteSelection) ?: run {
            closeCommandPalette()
            return
        }
        closeCommandPalette()
        command.run()
    }

    /** The note [link] points at, when the `[[...]]` destination names a note of this vault. */
    fun resolve(link: String): NoteRef? =
        notes.firstOrNull { it.title.equals(link, ignoreCase = true) }

    /**
     * What an embed `![[target]]` written in this vault names, by the engine's own stem rules, or
     * `null` when nothing in the vault answers to it — the state the embed draws as missing.
     *
     * It reads the same two answers the explorer draws with, the structure and the listing, so an
     * embed never resolves to something the tree does not show and the other way round.
     */
    fun resolveEmbed(target: String): EmbedTarget? = resolveEmbedTarget(vaultEntries, notes, target)

    /**
     * The body of the note at [path], without its frontmatter, read for a transclusion to render.
     *
     * Read off the UI thread like every engine query. A closed vault, a note the engine cannot read,
     * or a refused request is an answer of `null`, which the embed draws as missing rather than an
     * error: a note that cannot be read is a note the page cannot show, not a broken window.
     */
    suspend fun embedNoteBody(path: String): String? {
        val active = client ?: return null
        return try {
            withContext(Dispatchers.IO) { active.show(path) }.let { noteBody(it.source) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reports [message] in the vault screen's banner, for an action the screen's own controls ran
     * that did not go through one of the state's queries — opening a file with the system handler
     * and being told the host cannot, for instance.
     */
    internal fun report(message: String) {
        if (message.isNotBlank()) error = message
    }

    /**
     * Closes the engine process and makes the window unusable for further queries.
     *
     * Called from the window close handler, so it is the only engine operation that blocks the UI
     * thread: it waits for the in-flight query to finish and for the process to exit. It also
     * waits — bounded — for the last recent-vaults write ([flushRecentVaults]): a write still in
     * flight when the process exits is the vault the user opened a moment ago, gone.
     */
    fun close() {
        generation += 1
        dailyNoteGeneration += 1
        audioRecordingGeneration += 1
        val recording = audioRecordingSession
        audioRecordingSession = null
        audioRecordingRelativePath = null
        audioRecordingBusy = false
        recording?.let { session ->
            try {
                session.cancel()
            } catch (failure: Exception) {
                error = describe(failure)
            }
        }
        workspaceGeneration += 1
        workspaceBusy = false
        workspaceNotice = null
        workspaceError = null
        pendingWorkspacePaneMode = null
        pendingWorkspacePath = null
        dailyNoteBusy = false
        busy = false
        pauseWholeVaultTimelapse()
        val active = client
        client = null
        try {
            active?.close()
        } catch (failure: Exception) {
            error = describe(failure)
        }
        flushRecentVaults()
        flushGraphPreferences()
    }

    /**
     * Waits, bounded, for the pending recent-vaults write before the window goes away.
     *
     * Blocking, because the close handler is not a coroutine and the process may exit as soon as it
     * returns; bounded, because a write that cannot finish must not hold quitting hostage; and
     * silent, for the same reason [persistRecent] is — the recents are a convenience, not part of
     * the vault.
     */
    private fun flushRecentVaults() {
        try {
            runBlocking { withTimeoutOrNull(RECENTS_FLUSH_TIMEOUT_MS) { awaitRecentVaultsPersisted() } }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // See the KDoc above: a list that could not be written is not a reason to block a quit.
        }
    }

    /** Waits, bounded, for pending graph-preferences writes before the window goes away. */
    private fun flushGraphPreferences() {
        try {
            runBlocking {
                withTimeoutOrNull(RECENTS_FLUSH_TIMEOUT_MS) { awaitGraphPreferencesPersisted() }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // A read-only application-data directory must not hold the window open.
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
        slideCount = withContext(Dispatchers.Default) { markdownSlides(noteBody(shown.source)).size }
        if (!isCurrent(mine)) return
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
        if (isCurrent(mine)) reloadUnlinkedMentions(active, target, shown.title)
    }

    /**
     * Re-reads the Backlinks pane for [target], leaving the note and the draft alone.
     *
     * A rename breaks the links that pointed at the old title and a delete removes a note that may
     * have pointed at the open one, so the panel would otherwise list a row that no longer resolves
     * — or keep one for a note that is gone. A failure only fills [backlinksError], exactly as it
     * does when the panel is first read.
     */
    private suspend fun reloadBacklinks(active: OnyxClient, target: NoteRef, mine: Int) {
        try {
            val incoming = withContext(Dispatchers.IO) { active.backlinks(target.title) }
            if (!isCurrent(mine)) return
            backlinks = incoming.backlinks
            backlinksError = null
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (isCurrent(mine)) backlinksError = describe(failure)
        }
    }

    /** Re-reads the selected note's title and aliases without changing the backlink result. */
    private suspend fun reloadUnlinkedMentions(
        active: OnyxClient,
        target: NoteRef,
        title: String = target.title,
    ) {
        val mine = ++unlinkedMentionsGeneration
        unlinkedMentionsBusy = true
        unlinkedMentionsError = null
        try {
            val incoming = withContext(Dispatchers.IO) { active.unlinkedMentions(title) }
            if (!isCurrentUnlinkedMentions(mine, active, target)) return
            unlinkedMentions = incoming.mentions
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (isCurrentUnlinkedMentions(mine, active, target)) {
                unlinkedMentionsError = describe(failure)
            }
        } finally {
            if (mine == unlinkedMentionsGeneration) unlinkedMentionsBusy = false
        }
    }

    /** Forgets answers that belong to a note the pane no longer shows. */
    private fun clearUnlinkedMentions() {
        unlinkedMentionsGeneration += 1
        unlinkedMentions = emptyList()
        unlinkedMentionsBusy = false
        unlinkedMentionsError = null
    }

    private fun isCurrentUnlinkedMentions(mine: Int, active: OnyxClient, target: NoteRef): Boolean =
        mine == unlinkedMentionsGeneration && client === active && selected?.path == target.path

    /**
     * Replaces the open tab of [path] with [fresh], keeping its place in the strip.
     *
     * A note retitled or re-kinded on disk is still the same tab: only what the tab shows changed,
     * so the strip is edited in place instead of being rebuilt from the new list.
     */
    private fun refreshTab(path: String, fresh: NoteRef) {
        if (tabs.none { it.path == path }) return
        tabs = tabs.map { tab -> if (tab.path == path) fresh else tab }
    }

    /** Leaves edit mode and forgets the draft; a save, a cancel or leaving the vault reaches here. */
    private fun clearEdit(deletePendingAudio: Boolean = true) {
        cancelAudioRecording()
        if (deletePendingAudio) {
            openedVault?.let { vault ->
                pendingAudioPaths.forEach { path -> runCatching { Files.deleteIfExists(vault.resolve(path)) } }
            }
        }
        pendingAudioPaths.clear()
        closeTemplateSelector()
        editing = false
        editedPath = null
        draft = ""
        seededDraft = ""
        draftSelection = 0..0
        clearSlashCommandState()
    }

    private fun isCurrentTemplateOperation(
        mine: Int,
        active: OnyxClient,
        vaultGeneration: Int,
        targetPath: String,
    ): Boolean =
        mine == templateGeneration &&
            generation == vaultGeneration &&
            client === active &&
            editing &&
            editedPath == targetPath

    private fun isCurrentZkPrefixerSettings(
        mine: Int,
        active: OnyxClient,
        targetVault: Path,
        vaultGeneration: Int,
    ): Boolean =
        mine == zkPrefixerGeneration &&
            generation == vaultGeneration &&
            client === active &&
            openedVault == targetVault

    private fun isCurrentWorkspaceOperation(mine: Int, vault: Path): Boolean =
        mine == workspaceGeneration && openedVault == vault

    private fun nextAudioAttachmentPath(vault: Path): String? {
        val audioDirectory = vault.resolve("Audio")
        if (Files.isSymbolicLink(audioDirectory) ||
            (Files.exists(audioDirectory) && !Files.isDirectory(audioDirectory))
        ) {
            return null
        }
        val stamp = TemplateProcessor().expand(
            template = "{{date:YYYYMMDDHHmmss}}",
            title = "",
            config = TemplatesConfig(),
        )
        var suffix = 0
        var relative = "Audio/Recording-$stamp.wav"
        while (Files.exists(vault.resolve(relative))) {
            suffix += 1
            relative = "Audio/Recording-$stamp-$suffix.wav"
        }
        return relative
    }

    private fun isCurrentAudioRecording(mine: Int, vault: Path, notePath: String): Boolean =
        mine == audioRecordingGeneration &&
            openedVault == vault &&
            editing &&
            editedPath == notePath

    private fun recordTemplateError(
        mine: Int,
        active: OnyxClient,
        vaultGeneration: Int,
        targetPath: String,
        failure: Exception,
    ) {
        if (isCurrentTemplateOperation(mine, active, vaultGeneration, targetPath)) {
            templateError = describe(failure)
        }
    }

    /**
     * Applies one editor [format] command to the draft — one text mutation and the caret or
     * selection it leaves behind.
     *
     * The command is one of the pure toggles (`com.dallay.onyx`'s editor format layer), so the
     * state itself decides nothing about Markdown: it only carries the draft and the selection in,
     * and out. A command while the editor is closed does nothing, because there is no draft to
     * stand in.
     */
    fun applyEditorFormat(format: EditorFormat) {
        if (!editing) return
        val edit = format(draft, draftSelection)
        updateDraft(edit.text, edit.selection)
    }

    private fun begin(): Int {
        generation += 1
        busy = true
        error = null
        return generation
    }

    private fun isCurrent(mine: Int): Boolean = mine == generation

    private fun isCurrentDailyNote(
        mine: Int,
        active: OnyxClient,
        targetVault: Path,
        vaultGeneration: Int,
    ): Boolean =
        mine == dailyNoteGeneration &&
            generation == vaultGeneration &&
            client === active &&
            openedVault == targetVault

    private fun end(mine: Int) {
        if (isCurrent(mine)) busy = false
    }
}

private fun describe(failure: Exception): String = when (failure) {
    is EngineRequestException -> "The engine rejected ${failure.command}: ${failure.engineMessage}"
    is EngineTransportException -> failure.message ?: "The engine connection failed."
    else -> failure.message ?: failure.toString()
}

/**
 * The one sentence about the links a rename stopped resolving, as the quiet notice shows it.
 *
 * It counts notes, not links: a note that links three times to the old title is still one note the
 * reader can no longer follow.
 */
internal fun brokenLinksNotice(count: Int): String = when (count) {
    1 -> "1 note now has a link that no longer resolves."
    else -> "$count notes now have a link that no longer resolves."
}

/**
 * The one sentence a rename leaves behind: the new title, and how many notes followed it.
 *
 * It reports what the engine did rather than warning about what it left broken, so a rename that
 * updated three notes says so and a rename that needed no other edit still confirms the new name.
 * A rename that could not make every reference resolve appends that, in the same quiet voice.
 */
internal fun renamedNotice(title: String, rewritten: Int, brokenLinks: Int): String {
    val updated = when (rewritten) {
        0 -> "Renamed $title."
        1 -> "Renamed $title; 1 note updated."
        else -> "Renamed $title; $rewritten notes updated."
    }
    return if (brokenLinks > 0) "$updated ${brokenLinksNotice(brokenLinks)}" else updated
}
