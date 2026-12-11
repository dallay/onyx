import Combine
import Foundation
import KotlinModules
import SwiftUI

/// Which of the note screen's two views is on screen.
///
/// The screen reads one note either way; the mode only decides whether it draws the note's document or
/// the neighbourhood around it, so links and backlinks are untouched by it. It is the model's state
/// rather than a view's, because it is the pane's: opening a note from a node keeps the graph on
/// screen, centred on the note that was opened, exactly as the desktop pane keeps its mode.
enum NotePaneMode {
    /// The note itself: title, properties, body and links.
    case document

    /// The note in the middle of the notes it links to and the notes that link to it.
    case graph
}

/// The state of the whole screen: the launcher while no vault is open, and otherwise the open vault,
/// its notes, the selected note and its body draft.
///
/// Every mutation happens on the main actor. Every engine call is awaited from here and runs on
/// the engine's own serial queue, so no query blocks the window; a failure arrives as text in
/// `error` (or `saveError` while editing), never as a crash or an empty screen.
///
/// The rules the desktop window already follows are kept, because they are what keeps a draft from
/// being lost: only `startEdit`, `save` and `cancelEdit` ever touch the draft, the pane stays on the
/// note being edited, and a failed save leaves the editor and its text exactly as they were.
///
/// The launcher's recent vaults are the one part of the desktop's window state that is not
/// transcribed here: `sharedLogic` owns the ordering, deduplication, cap, labels, availability and
/// the file the list is stored in, so what this class keeps is the list and where it is written.
@MainActor
final class OnyxModel: ObservableObject {
    /// The open vault path, or the empty string while the launcher is on screen.
    @Published private(set) var vaultPath = ""

    /// The notes of the open vault, sorted by title and then by path.
    @Published private(set) var notes: [NoteSummary] = []

    /// The note the screen has selected, or `nil` while the vault is open and nothing is selected.
    @Published private(set) var selected: NoteSummary?

    /// The shown note, or `nil` while it loads or when it could not be read.
    @Published private(set) var note: NoteDocument?

    /// The blocks of the shown note's body, drawn by the note screen.
    ///
    /// They are parsed on the engine's queue rather than on the main actor and published here when
    /// the parse answers, which is why [blocksPath] exists: the screen draws these only for the note
    /// they were parsed from.
    @Published private(set) var blocks: [NoteBlock] = []

    /// The path [blocks] belong to, or `nil` while no body has been parsed yet.
    @Published private(set) var blocksPath: String?

    /// The notes whose relationships point at `selected`.
    @Published private(set) var backlinks: [BacklinkSummary] = []

    /// Why the backlinks section is empty although a note is selected, if it failed at all.
    @Published private(set) var backlinksError: String?

    /// Which of the pane's two views the note screen is showing.
    @Published private(set) var notePaneMode: NotePaneMode = .document

    /// The note in the middle of its neighbourhood, or `nil` while it loads or could not be read.
    ///
    /// It is `graphModel`'s own picture — the one the desktop pane draws — so what a note's
    /// neighbourhood is, where each note sits and which side its label takes are decided by the
    /// shared layout, not by this app.
    @Published private(set) var graph: LocalNoteGraph?

    /// Whether a `graph` query of the current generation is still running.
    @Published private(set) var graphBusy = false

    /// Why the graph is missing although the pane is showing it, if the query failed.
    @Published private(set) var graphError: String?

    /// The last failure, already worded for a human and rendered as an inline banner.
    @Published private(set) var error: String?

    /// Whether a query of the current generation is still running.
    @Published private(set) var busy = false

    /// Whether the editor is open on the body of `editedNote`.
    @Published private(set) var editing = false

    /// The body being edited, without the frontmatter of the note it belongs to.
    @Published var draft = ""

    /// The engine's own message for the last failed save; the editor keeps it on screen.
    @Published private(set) var saveError: String?

    /// Why the last Date property save failed; the property editor keeps its draft on screen.
    @Published private(set) var datePropertyError: String?

    /// What `startEdit` put in `draft`, so an untouched editor is not reported as unsaved.
    private var seededDraft = ""

    /// The note `draft` belongs to, or `nil` while nothing is being edited.
    private var editedNote: NoteSummary?

    /// Increases with every query, so an answer for an older selection is dropped.
    private var generation = 0

    /// Increases with every graph load, so an answer for a view that has moved on is dropped.
    private var graphGeneration = 0

    /// Increases with every body parse, so a slow parse of one note cannot replace a newer one.
    private var bodyGeneration = 0

    private let engine = VaultEngine()

    /// Where the app keeps its own files: the vault the bundle seeds, and the launcher's list.
    private var documentsDirectoryURL: URL?

    /// The `recent-vaults.properties` file the launcher reads and writes, or `nil` when the
    /// Documents directory could not be resolved.
    private var recentsFileURL: URL?

    init() {
        if let documents = try? FileManager.default.url(
            for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        {
            documentsDirectoryURL = documents
            recentsFileURL = documents.appendingPathComponent(Self.recentsFileName)
        }
    }

    /// The name of the file the recent vaults are stored in.
    ///
    /// It is the name the desktop window uses, in the app's Documents directory instead of the
    /// user's application-data directory: the format is the desktop's own
    /// `recent-vaults.properties`, so the file is readable by hand on either host.
    private static let recentsFileName = "recent-vaults.properties"

    /// Whether a vault path is on screen.
    var isOpen: Bool { !vaultPath.isEmpty }

    /// The name the notes screen is titled with: the vault folder's own name.
    var vaultName: String {
        URL(fileURLWithPath: vaultPath).lastPathComponent
    }

    /// Whether the draft holds text that has not reached the file yet.
    var hasUnsavedDraft: Bool { editing && draft != seededDraft }

    /// The title of the note being edited, for the editor's own description.
    var editedTitle: String { editedNote?.title ?? "this note" }

    // MARK: - The launcher

    /// The vaults the launcher offers, most recent first.
    ///
    /// The list is `sharedLogic`'s, not this file's: the ordering, deduplication by normalised path,
    /// the cap and the display-name fallback are the rules the desktop window applies, so an entry
    /// this app records and one the desktop records are the same row. `RecentVault.path` is the
    /// folder's own text, which is what a row shows and what a vault is opened from.
    @Published private(set) var recents: [RecentVault] = []

    /// What the launcher can say about each remembered vault, by its path.
    ///
    /// A vault that is not [RecentVaultAvailability.available] is drawn as such instead of as one
    /// that would open; the state itself is the shared rule, from what this host observed.
    @Published private(set) var recentsAvailability: [String: RecentVaultAvailability] = [:]

    /// Prepares the launcher: installs the vault the bundle ships and reads the remembered list.
    ///
    /// Nothing is opened here, and that is the difference from the notes screen this app used to
    /// start on. On iOS a vault is a folder in the app's Documents directory, so the app can find
    /// one without a picker, but *which* one to open is still the person's choice: the launcher
    /// lists what was opened before and offers the app's own vault beside it.
    func prepareLauncher() {
        do {
            let documents = try documentsDirectory()
            // The seed is what a first launch has to open: a vault holding the notes that explain
            // the app. Installing is a no-op once it is there, so a vault written into is never
            // overwritten.
            _ = try BundledVault.install(into: documents)
        } catch let failure as OnyxEngineError {
            error = failure.message
        } catch let failure {
            error = "unexpected failure: \(failure.localizedDescription)"
        }
        loadRecents()
        refreshRecentsAvailability()
    }

    /// Opens the vault the app ships, installing it first if this is a fresh install.
    func openBundledVault() async {
        do {
            let documents = try documentsDirectory()
            let vault = try BundledVault.install(into: documents)
            await openVault(at: vault.path)
        } catch let failure as OnyxEngineError {
            error = failure.message
        } catch let failure {
            error = "unexpected failure: \(failure.localizedDescription)"
        }
    }

    /// Re-opens the vault that is already open, which is what the vault bar's `Reopen` does.
    func reopenVault() async {
        guard isOpen else { return }
        await openVault(at: vaultPath)
    }

    /// Closes the open session and returns to the launcher; the vault stays in the recent list.
    func closeVault() async {
        if editing {
            error = "Save or cancel the body of \(editedTitle) before leaving this vault."
            return
        }
        generation += 1
        busy = false
        vaultPath = ""
        notes = []
        resetPane()
        error = nil
        renameNotice = nil
        cancelCreate()
        cancelRename()
        clearEdit()
        await engine.close()
        refreshRecentsAvailability()
    }

    /// Drops `vault` from the launcher. The folder stays on disk, and stays open if it is the open
    /// one: removing a row is a decision about the list, not about the vault.
    func removeRecent(_ vault: RecentVault) {
        recents = RecentVaultsKt.recentVaultsAfterRemoving(entries: recents, path: vault.path)
        persistRecents()
        refreshRecentsAvailability()
    }

    /// Re-checks every remembered vault, so a folder that moved stops looking openable.
    ///
    /// It runs on the main actor because it touches nothing but the filesystem's own answers for a
    /// handful of folders, and the launcher's rows must not carry a state that is older than the
    /// list they are in.
    func refreshRecentsAvailability() {
        var checked: [String: RecentVaultAvailability] = [:]
        for vault in recents {
            checked[vault.path] = availability(of: vault.path)
        }
        recentsAvailability = checked
    }

    // MARK: - Opening a vault

    /// Opens the vault at `path` and lists its notes.
    ///
    /// The folder is checked before the engine is touched, and each way it can be wrong — gone, a
    /// file, unreadable — has its own sentence in `error`, the same ones the desktop start screen
    /// uses. A vault that fails to open leaves the launcher as it was with the engine's own text on
    /// screen: the notes screen is never shown empty for a vault that did not open.
    func openVault(at path: String) async {
        if editing {
            error = "Save or cancel the body of \(editedTitle) before reopening the vault."
            return
        }
        // A new session is a new vault: the pane starts on the document with nothing drawn around a
        // note that belonged to the vault that has gone.
        notePaneMode = .document
        clearGraph()
        let checked = availability(of: path)
        if let problem = openProblem(path: path, availability: checked) {
            error = problem
            refreshRecentsAvailability()
            return
        }
        let mine = begin()
        defer { end(mine) }
        // The vault folder is the workspace and its notes are its own files, so a deleted note lands
        // in `<vault>/.trash` where the vault's owner can find it again.
        await engine.open(workspace: path, notesRoot: ".")
        let answer = await engine.notes()
        guard isCurrent(mine) else { return }
        switch answer {
        case let .failure(message):
            // The engine's own words, never a paraphrase: a missing notes root, an unreadable folder
            // or a vault it cannot index all arrive here as text. The screen returns to the
            // launcher, because the session this open replaced is gone either way.
            vaultPath = ""
            notes = []
            resetPane()
            error = message
            refreshRecentsAvailability()
        case let .value(listed):
            vaultPath = path
            notes = listed
            resetPane()
            error = nil
            // Only a vault that really opened is remembered, exactly as the desktop records it.
            recordRecent(path)
        }
    }

    // MARK: - Selecting a note

    /// Selects `target` and loads its note and backlinks.
    ///
    /// The note is drawn as soon as `show` answers; the backlinks follow and report a failure of
    /// their own, because the note itself is already readable.
    func select(_ target: NoteSummary) async {
        // The editor keeps the pane until Save or Cancel, so a selection cannot drop a draft.
        guard !editing else { return }
        // The screen already shows this note — it was just created, or renamed into this path — so
        // re-reading it would only replace what is on screen with the same note.
        if selected?.path == target.path, note?.path == target.path, !busy { return }
        if selected?.path == target.path && busy { return }
        let sameNote = selected?.path == target.path
        selected = target
        if !sameNote {
            note = nil
            backlinks = []
        }
        backlinksError = nil
        let mine = begin()
        defer { end(mine) }

        let shown = await engine.show(target.title)
        guard isCurrent(mine) else { return }
        let shownDocument: NoteDocument
        switch shown {
        case let .failure(message):
            error = message
            return
        case let .value(document):
            note = document
            shownDocument = document
        }

        let incoming = await engine.backlinks(target.title)
        guard isCurrent(mine) else { return }
        switch incoming {
        case let .failure(message):
            backlinksError = message
        case let .value(listed):
            backlinks = listed
        }

        // The note's text is on screen; its blocks are built away from the main actor and published
        // when they answer, guarded by their own generation.
        await parseBody(shownDocument)

        // The graph is the pane's other view of the same note, so it follows the same selection: a
        // click in the notes list — or on a node of the canvas — re-centres it on the note that is
        // now open.
        if notePaneMode == .graph {
            await loadGraph()
        }
    }

    /// Leaves the note the screen shows without touching the vault or its listing.
    ///
    /// It is what a tap on the navigation bar's Back does: the pane follows the selection, so going
    /// back is the same thing as no note being selected, and the editor keeps the pane until it is
    /// saved or cancelled exactly as everywhere else.
    func clearSelection() {
        guard !editing else { return }
        resetPane()
    }

    // MARK: - The graph

    /// Switches the note pane to the graph of `selected` and reads its neighbourhood.
    ///
    /// Nothing is asked of the engine until a note is open, and the query is always focused on one
    /// note and in both directions: an unfiltered `graph` is the whole vault, which is a different
    /// feature with different data.
    func showGraph() async {
        if notePaneMode == .graph {
            // Asking again is a reload of the same view, which is what a failed attempt needs.
            if graph == nil, graphError != nil { await loadGraph() }
            return
        }
        notePaneMode = .graph
        await loadGraph()
    }

    /// Switches the note pane back to the document.
    ///
    /// The graph is dropped rather than kept: an answer still in flight belongs to a view that is no
    /// longer on screen, so the generation moves on and the pane stops waiting for it.
    func showDocument() {
        guard notePaneMode == .graph else { return }
        notePaneMode = .document
        clearGraph()
    }

    /// Reads the neighbourhood of `selected` again, for the pane's `Try again`.
    func reloadGraph() async {
        await loadGraph()
    }

    /// Reads the neighbourhood of `selected` and lays it out, replacing the current graph.
    ///
    /// A failed `graph` fills `graphError` and leaves the note, its links and the rest of the screen
    /// exactly as they were: only the pane's graph is missing its data.
    private func loadGraph() async {
        guard let target = selected else {
            clearGraph()
            return
        }
        graphGeneration += 1
        let mine = graphGeneration
        graphBusy = true
        graphError = nil
        let answer = await engine.graph(target.title)
        guard mine == graphGeneration else { return }
        switch answer {
        case let .failure(message):
            graphError = message
        case let .value(edges):
            // The vault's own listing is what makes a neighbour outside it visibly unknown.
            graph = LocalNoteGraphKt.localNoteGraph(
                focus: target.reference,
                edges: edges,
                knownNotes: notes.map(\.reference),
                cap: LocalNoteGraphKt.LOCAL_GRAPH_NEIGHBOUR_CAP)
        }
        graphBusy = false
    }

    /// Forgets the graph and stops waiting for one.
    ///
    /// The generation moves on first, so an answer that arrives afterwards cannot repopulate a pane
    /// that has already moved on.
    private func clearGraph() {
        graphGeneration += 1
        graphBusy = false
        graph = nil
        graphError = nil
    }

    /// The note `link` points at, when the `[[...]]` destination names a note of this vault.
    func resolve(_ link: String) -> NoteSummary? {
        notes.first { $0.title.caseInsensitiveCompare(link) == .orderedSame }
    }

    // MARK: - Editing the body

    /// Starts editing the body of the shown note.
    ///
    /// The draft is seeded from `noteBody`, so the frontmatter is neither shown nor sent: the
    /// engine replaces only what follows the fence.
    func startEdit() {
        guard let shown = note else { return }
        draft = shown.body
        seededDraft = draft
        editedNote = selected ?? NoteSummary(shown)
        saveError = nil
        editing = true
    }

    /// Leaves the editor and throws the draft away. No request is sent, so the file keeps its body.
    func cancelEdit() {
        guard editing else { return }
        clearEdit()
    }

    /// Sends the draft as the body of the edited note and shows the note the engine answers.
    ///
    /// A rejected save keeps the editor open, the draft untouched and the engine's own message on
    /// screen: nothing the user typed is lost, and nothing is guessed.
    func save() async {
        guard editing, let target = editedNote else { return }
        let mine = begin()
        defer { end(mine) }
        saveError = nil

        let answer = await engine.saveBody(target.title, body: draft)
        guard isCurrent(mine) else { return }
        switch answer {
        case let .failure(message):
            error = message
            saveError = message
        case let .value(document):
            note = document
            selected = notes.first { $0.path == document.path } ?? NoteSummary(document)
            clearEdit()
            // A saved body is a new body: its blocks are re-parsed the same way they were first.
            await parseBody(document)
        }
    }

    // MARK: - Editing Date properties

    /// Clears the message when the Date property form opens or is cancelled.
    func clearDatePropertyError() {
        datePropertyError = nil
    }

    /// Writes a Date as canonical text and leaves a rejected draft available for correction.
    func saveDateProperty(key: String, date: String, originalKey: String?) async -> Bool {
        guard !editing, !busy, let target = selected, let shown = note, shown.path == target.path else {
            return false
        }
        let propertyKey = key.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !propertyKey.isEmpty else {
            datePropertyError = "A property name is required"
            return false
        }
        guard NotePropertiesKt.isCanonicalIsoDate(value: date) else {
            datePropertyError = "A date property needs a valid date in YYYY-MM-DD format"
            return false
        }
        if shown.properties.contains(where: { $0.key == propertyKey && $0.key != originalKey }) {
            datePropertyError = "A property named \(propertyKey) already exists on this note."
            return false
        }

        let mine = begin()
        defer { end(mine) }
        datePropertyError = nil

        let answer = await engine.setTextProperty(target.title, key: propertyKey, value: date)
        guard isCurrent(mine) else { return false }
        switch answer {
        case let .failure(message):
            datePropertyError = message
            return false
        case let .value(document):
            note = document
            selected = notes.first { $0.path == document.path } ?? NoteSummary(document)
            return true
        }
    }

    // MARK: - The body's blocks

    /// Parses [document]'s body away from the main actor and publishes the blocks it answers with.
    ///
    /// The rule the desktop pane keeps is kept here too: parse off the frame, and let no earlier
    /// answer replace a later one. [bodyGeneration] is the guard — a parse that was asked for before
    /// another selection has a stale generation and drops its answer — so opening note A and then
    /// note B can never end with A's blocks under B's title.
    ///
    /// The blocks of the note already on screen stay published until the new ones arrive, which is
    /// what keeps a note switch from flashing an empty body. Nothing animates while they are on
    /// their way: a spinner in the pane would be a frame source that never stops, and the one thing
    /// the view has to know is whether it has blocks to draw.
    private func parseBody(_ document: NoteDocument) async {
        bodyGeneration += 1
        let mine = bodyGeneration
        let parsed = await engine.parseBlocks(document.body)
        guard mine == bodyGeneration else { return }
        blocks = parsed
        blocksPath = document.path
    }

    // MARK: - Creating a note

    /// Whether the create form is open.
    @Published private(set) var creating = false

    /// Whether the create form's request is still running.
    @Published private(set) var createBusy = false

    /// Why the create form's last request failed, in the engine's own words where it has them.
    @Published private(set) var createError: String?

    /// The type the create form starts on: the kind this vault uses most, or `Note` when it is not
    /// clear.
    ///
    /// Counting the listing is enough: a vault where most notes are `Project` is one where the next
    /// note probably is too, and a vault that is empty, or whose kinds are all blank, has no
    /// preference to honour. Ties fall back to the alphabetically first kind so the field never
    /// changes between two openings of the same vault.
    var suggestedType: String {
        var counts: [String: Int] = [:]
        for note in notes {
            let kind = note.kind.trimmingCharacters(in: .whitespacesAndNewlines)
            if !kind.isEmpty { counts[kind, default: 0] += 1 }
        }
        let commonest = counts.sorted { left, right in
            left.value == right.value ? left.key < right.key : left.value > right.value
        }
        return commonest.first?.key ?? "Note"
    }

    /// Opens the create form, unless there is no vault or a draft is pinned to the pane.
    func beginCreate() {
        guard isOpen else { return }
        if editing {
            error = "Save or cancel the body of \(editedTitle) before creating a note."
            return
        }
        // The form and the rename sheet both take the screen, so opening one puts the other away.
        cancelRename()
        createError = nil
        createBusy = false
        creating = true
    }

    /// Closes the create form without sending anything.
    func cancelCreate() {
        guard creating else { return }
        creating = false
        createBusy = false
        createError = nil
    }

    /// Creates a note with `title`, `type` and `tags` and opens it.
    ///
    /// The title is validated here, before any request: a blank one is refused in `createError` and
    /// nothing is sent, so the form can say what is missing instead of the engine echoing it back.
    /// A duplicate title is deliberately not refused — the engine numbers the second file and never
    /// replaces the first, so two notes may share a title — and a successful create closes the form.
    ///
    /// The answer is the note as `show` publishes it, so the new note is drawn from the engine's own
    /// text and the listing is re-read behind it: the list gains the note, and the pushed screen
    /// shows it because the screen follows `selected`.
    func createNote(title: String, type: String, tags: [String]) async {
        guard isOpen else { return }
        if editing {
            createError = "Save or cancel the body of \(editedTitle) before creating a note."
            return
        }
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            createError = "A note needs a title."
            return
        }
        let kind = type.trimmingCharacters(in: .whitespacesAndNewlines)
        createError = nil
        createBusy = true
        let mine = begin()
        defer { end(mine) }
        let answer = await engine.create(
            title: trimmed, type: kind.isEmpty ? nil : kind, tags: tags)
        guard isCurrent(mine) else { return }
        switch answer {
        case let .failure(message):
            // The form stays open with the engine's own words, so the title is not retyped.
            createError = message
            createBusy = false
        case let .value(document):
            let fresh = await listed(document, current: mine)
            guard let fresh, isCurrent(mine) else { return }
            selected = fresh
            note = document
            // A note that did not exist a moment ago cannot have backlinks yet.
            backlinks = []
            backlinksError = nil
            creating = false
            createBusy = false
            createError = nil
            await parseBody(document)
            // The pane keeps its view: a create from the graph re-centres what it is showing.
            if notePaneMode == .graph { await loadGraph() }
        }
    }

    // MARK: - Renaming a note

    /// The note the rename form is open on, or `nil` while it is closed.
    @Published private(set) var renameTarget: NoteSummary?

    /// Whether the rename form's request is still running.
    @Published private(set) var renameBusy = false

    /// Why the rename form's last request failed, in the engine's own words where it has them.
    @Published private(set) var renameError: String?

    /// What the last rename did, as one quiet sentence, or `nil` while there is nothing to say.
    @Published private(set) var renameNotice: String?

    /// Opens the rename form on `target`, seeded with the title the note has now.
    func beginRename(_ target: NoteSummary) {
        guard isOpen else { return }
        if editing {
            error = "Save or cancel the body of \(editedTitle) before renaming it."
            return
        }
        cancelCreate()
        renameError = nil
        renameBusy = false
        renameTarget = target
    }

    /// Closes the rename form without sending anything.
    func cancelRename() {
        guard renameTarget != nil else { return }
        renameTarget = nil
        renameBusy = false
        renameError = nil
    }

    /// Drops the notice the last rename left behind, which is what its own dismiss control does.
    func dismissRenameNotice() {
        renameNotice = nil
    }

    /// Renames the open rename target to `title`.
    ///
    /// The file takes the new name, the `title` key follows it and the engine rewrites every note
    /// that linked here. The listing is re-read afterwards because the row moves as well as being
    /// relabelled, and the note on screen is found by the path it **had** — the engine publishes it
    /// as `previous_path`, because a screen cannot be looked up by a path that did not exist a moment
    /// ago — so an open note follows its file instead of closing.
    ///
    /// The engine answers with how many notes it rewrote to follow the new name, and that count is
    /// `renameNotice`: a quiet line, never a dialog.
    func renameNote(title: String) async {
        guard let target = renameTarget else { return }
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            renameError = "A note needs a title."
            return
        }
        renameError = nil
        renameBusy = true
        let mine = begin()
        defer { end(mine) }
        let answer = await engine.rename(target.title, title: trimmed)
        guard isCurrent(mine) else { return }
        switch answer {
        case let .failure(message):
            // The form stays open with the engine's own words, so the title is not retyped.
            renameError = message
            renameBusy = false
        case let .value(renamed):
            let wasOpen = selected?.path == renamed.previousPath
            let fresh = await listed(renamed.document, removing: renamed.previousPath, current: mine)
            guard let fresh, isCurrent(mine) else { return }
            if wasOpen {
                selected = fresh
                note = renamed.document
                await parseBody(renamed.document)
                await refreshBacklinks(fresh)
                if notePaneMode == .graph { await loadGraph() }
            }
            renameTarget = nil
            renameBusy = false
            renameError = nil
            renameNotice = Self.renameNotice(
                title: renamed.document.title,
                rewritten: renamed.rewritten,
                brokenLinks: renamed.brokenLinks)
        }
    }

    /// The one sentence a rename leaves behind: the new title, and how many notes followed it.
    ///
    /// It reports what the engine did rather than warning about what it left broken, exactly as the
    /// desktop window words it: a rename that updated three notes says so, and one that needed no
    /// other edit still confirms the new name.
    static func renameNotice(title: String, rewritten: Int, brokenLinks: Int) -> String {
        let updated: String
        switch rewritten {
        case 0: updated = "Renamed \(title)."
        case 1: updated = "Renamed \(title); 1 note updated."
        default: updated = "Renamed \(title); \(rewritten) notes updated."
        }
        guard brokenLinks > 0 else { return updated }
        let broken = brokenLinks == 1
            ? "1 note now has a link that no longer resolves."
            : "\(brokenLinks) notes now have a link that no longer resolves."
        return "\(updated) \(broken)"
    }

    // MARK: - Deleting a note

    /// Moves `target` to the vault's trash and closes it if it is the note on screen.
    ///
    /// Nothing asks before doing it: the engine never deletes the file, it renames it into the
    /// vault's `<vault>/.trash`, so a mistake is recoverable by hand. The note on screen closes
    /// because the pane cannot show a note the vault no longer holds, and the screen follows
    /// `selected` back to the list.
    ///
    /// A failed delete changes nothing: the listing, the selection and the pane are only written
    /// once the engine has answered, so a refusal leaves everything as it was and only the banner
    /// says why.
    func delete(_ target: NoteSummary) async {
        guard isOpen else { return }
        if editing && selected?.path == target.path {
            error = "Save or cancel the body of \(editedTitle) before deleting it."
            return
        }
        let mine = begin()
        defer { end(mine) }
        let answer = await engine.delete(target.title)
        guard isCurrent(mine) else { return }
        switch answer {
        case let .failure(message):
            error = message
        case .value:
            if case let .value(listed) = await engine.notes() {
                notes = listed
            } else {
                // A failed re-listing still loses the note: the engine already moved it.
                notes = notes.filter { $0.path != target.path }
            }
            guard isCurrent(mine) else { return }
            // A notice about links the deleted note took part in would outlive the note.
            renameNotice = nil
            if selected?.path == target.path {
                selected = nil
                note = nil
                blocks = []
                blocksPath = nil
                backlinks = []
                backlinksError = nil
                notePaneMode = .document
                clearGraph()
                return
            }
            // The deleted note may have been one of the notes pointing at the one on screen, so that
            // panel is re-read instead of keeping a row that cannot open.
            if let open = selected { await refreshBacklinks(open) }
        }
    }

    // MARK: - Searching

    /// The engine's matches for the current search, or `nil` while the list shows the whole vault.
    @Published private(set) var searchResults: [NoteSummary]?

    /// Why the search found nothing although it ran, if it failed at all.
    @Published private(set) var searchError: String?

    /// Increases with every search, so an answer for an older query is dropped.
    private var searchGeneration = 0

    /// Replaces the list with the engine's matches for `text`, or with the vault when it is empty.
    ///
    /// It is the engine's own `search`: a literal, case-insensitive match over titles, paths and
    /// text, in the one pane order. A slower answer to an older query is dropped, so the list can
    /// never fill with notes that do not match what is in the field.
    func search(_ text: String) async {
        let query = text.trimmingCharacters(in: .whitespacesAndNewlines)
        searchGeneration += 1
        let mine = searchGeneration
        guard !query.isEmpty else {
            searchResults = nil
            searchError = nil
            return
        }
        let answer = await engine.search(query)
        guard mine == searchGeneration else { return }
        switch answer {
        case let .failure(message):
            searchResults = []
            searchError = message
        case let .value(found):
            searchResults = found
            searchError = nil
        }
    }

    // MARK: - The recent list

    /// The list of files this app keeps: the seeded vault plus `recent-vaults.properties`.
    private func documentsDirectory() throws -> URL {
        if let documentsDirectoryURL { return documentsDirectoryURL }
        let documents = try FileManager.default.url(
            for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        documentsDirectoryURL = documents
        recentsFileURL = documents.appendingPathComponent(Self.recentsFileName)
        return documents
    }

    /// Remembers `path` as the newest recent vault, keeping the label it already had.
    ///
    /// The ordering, the deduplication by normalised path and the cap are the shared rules, so this
    /// file only decides *when* a vault is remembered: after it really opened.
    private func recordRecent(_ path: String) {
        recents = RecentVaultsKt.recentVaultsAfterOpening(
            entries: recents,
            opened: RecentVault(path: path, displayName: nil),
            cap: RecentVaultsKt.MAX_RECENT_VAULTS)
        persistRecents()
        refreshRecentsAvailability()
    }

    /// Reads the launcher's list from the file the desktop also reads, in its own format.
    private func loadRecents() {
        guard let file = recentsFileURL, let data = try? Data(contentsOf: file) else {
            recents = []
            return
        }
        // The file is a `java.util.Properties` file: Latin-1, with escapes for anything outside it.
        // This app writes nothing outside ASCII (the shared encoder escapes it), so either reading
        // decodes the file, and an unreadable one is simply an empty list.
        let text = String(data: data, encoding: .utf8)
            ?? String(data: data, encoding: .isoLatin1)
            ?? ""
        recents = RecentVaultsKt.decodeRecentVaults(text: text)
    }

    /// Writes the launcher's list in the format the desktop window reads.
    ///
    /// A failure is swallowed on purpose: the recents are a convenience, and a read-only Documents
    /// directory must not stop a vault from opening. The list still works for this launch.
    private func persistRecents() {
        guard let file = recentsFileURL else { return }
        let text = RecentVaultsKt.encodeRecentVaults(entries: recents)
        try? text.write(to: file, atomically: true, encoding: .utf8)
    }

    /// What the launcher can say about `path`: this host's observation and the shared rule.
    private func availability(of path: String) -> RecentVaultAvailability {
        var isDirectory: ObjCBool = false
        let exists = FileManager.default.fileExists(atPath: path, isDirectory: &isDirectory)
        // Opening the folder is the honest test: it is what the engine is about to do.
        let listable = exists && isDirectory.boolValue
            && (try? FileManager.default.contentsOfDirectory(atPath: path)) != nil
        return RecentVaultsKt.recentVaultAvailability(
            exists: exists, isDirectory: isDirectory.boolValue, isListable: listable)
    }

    /// Why `path` cannot be opened, in the words the launcher shows, or `nil` when it can.
    private func openProblem(path: String, availability: RecentVaultAvailability) -> String? {
        if availability == .available { return nil }
        if availability == .unreadable {
            return "Onyx cannot read \(path). Check the folder's permissions and try again."
        }
        return "There is no vault directory at \(path)."
    }

    /// The list's row for `document`, re-read from the vault, with `stale` dropped.
    ///
    /// The engine's answer is the note as it now reads, but the list is what the screen shows, so the
    /// listing is where the row comes from. `stale` is the path a renamed note had, which a failed
    /// re-listing would otherwise leave as a row that can no longer open; and a row the listing did
    /// not bring back is added from the note itself, so a created or renamed note is never invisible.
    ///
    /// Answers `nil` when a newer query has superseded this one, which is when nothing may be written.
    private func listed(
        _ document: NoteDocument,
        removing stale: String? = nil,
        current mine: Int
    ) async -> NoteSummary? {
        var rows = stale.map { path in notes.filter { $0.path != path } } ?? notes
        if case let .value(answered) = await engine.notes() { rows = answered }
        guard isCurrent(mine) else { return nil }
        if !rows.contains(where: { $0.path == document.path }) {
            let row = NoteSummary(document)
            rows = NoteOrderKt.notesInPaneOrder(notes: (rows + [row]).map(\.reference))
                .map { NoteSummary($0) }
        }
        notes = rows
        return rows.first { $0.path == document.path } ?? NoteSummary(document)
    }

    /// Re-reads the notes that point at `target`, for a panel whose rows may have moved.
    private func refreshBacklinks(_ target: NoteSummary) async {
        let answer = await engine.backlinks(target.title)
        guard selected?.path == target.path else { return }
        switch answer {
        case let .failure(message):
            backlinksError = message
        case let .value(listed):
            backlinks = listed
            backlinksError = nil
        }
    }

    /// Forgets the pane's selection and everything that belonged to the note it showed.
    private func resetPane() {
        selected = nil
        note = nil
        blocks = []
        blocksPath = nil
        backlinks = []
        backlinksError = nil
        notePaneMode = .document
        clearGraph()
    }

    // MARK: - Generations

    /// Leaves edit mode and forgets the draft; only a save or a cancel reaches here.
    private func clearEdit() {
        editing = false
        editedNote = nil
        draft = ""
        seededDraft = ""
        saveError = nil
    }

    /// Starts one query and returns its generation, so its answer can be recognised as current.
    private func begin() -> Int {
        generation += 1
        busy = true
        error = nil
        return generation
    }

    private func isCurrent(_ mine: Int) -> Bool { mine == generation }

    private func end(_ mine: Int) {
        if isCurrent(mine) { busy = false }
    }
}
