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

/// The state of the whole screen: the open vault, its notes, the selected note and its body draft.
///
/// Every mutation happens on the main actor. Every engine call is awaited from here and runs on
/// the engine's own serial queue, so no query blocks the window; a failure arrives as text in
/// `error` (or `saveError` while editing), never as a crash or an empty screen.
///
/// The rules the desktop window already follows are kept, because they are what keeps a draft from
/// being lost: only `startEdit`, `save` and `cancelEdit` ever touch the draft, the pane stays on the
/// note being edited, and a failed save leaves the editor and its text exactly as they were.
@MainActor
final class OnyxModel: ObservableObject {
    /// The open vault path, or the empty string before the first open.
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

    /// Whether the bundled vault has been installed and opened once already.
    private var opened = false

    private let engine = VaultEngine()

    /// Whether a vault path is on screen.
    var isOpen: Bool { !vaultPath.isEmpty }

    /// Whether the draft holds text that has not reached the file yet.
    var hasUnsavedDraft: Bool { editing && draft != seededDraft }

    /// The title of the note being edited, for the editor's own description.
    var editedTitle: String { editedNote?.title ?? "this note" }

    // MARK: - Opening the vault

    /// Opens the bundled vault on first launch; later calls do nothing.
    func openIfNeeded() async {
        guard !opened else { return }
        opened = true
        await openVault()
    }

    /// Installs the bundled vault into Documents if it is not there and opens one engine session
    /// over it. Reopening keeps whatever the previous session wrote to the files.
    func openVault() async {
        if editing {
            error = "Save or cancel the body of \(editedTitle) before reopening the vault."
            return
        }
        // A new session is a new vault: the pane starts on the document with nothing drawn around a
        // note that belonged to the vault that has gone.
        notePaneMode = .document
        clearGraph()
        let mine = begin()
        defer { end(mine) }
        do {
            let documents = try FileManager.default.url(
                for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            let vault = try BundledVault.install(into: documents)
            vaultPath = vault.path
            await engine.open(workspace: documents.path, notesRoot: "vault")
            let answer = await engine.notes()
            guard isCurrent(mine) else { return }
            switch answer {
            case let .failure(message):
                notes = []
                selected = nil
                note = nil
                backlinks = []
                backlinksError = nil
                error = message
            case let .value(listed):
                notes = listed
                selected = nil
                note = nil
                backlinks = []
                backlinksError = nil
                error = nil
            }
        } catch let failure as OnyxEngineError {
            error = "engine error: \(failure.message)"
        } catch let failure {
            error = "unexpected failure: \(failure.localizedDescription)"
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
