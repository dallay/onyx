import Combine
import Foundation
import SwiftUI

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

    /// The notes whose relationships point at `selected`.
    @Published private(set) var backlinks: [BacklinkSummary] = []

    /// Why the backlinks section is empty although a note is selected, if it failed at all.
    @Published private(set) var backlinksError: String?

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
        switch shown {
        case let .failure(message):
            error = message
            return
        case let .value(document):
            note = document
        }

        let incoming = await engine.backlinks(target.title)
        guard isCurrent(mine) else { return }
        switch incoming {
        case let .failure(message):
            backlinksError = message
        case let .value(listed):
            backlinks = listed
        }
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
        }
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
