import Combine
import AVFoundation
import Foundation
import KotlinModules
import SwiftUI

/// How the selected note's Markdown body is presented.
enum NoteBodyMode: Hashable {
    case read
    case livePreview
    case source
}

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

private struct IOSWorkspaceSnapshot: Codable {
    let version: Int
    let tabs: [String]
    let selectedPath: String?
    let paneMode: String
    let selectedTag: String?
    let starredOnly: Bool

    enum CodingKeys: String, CodingKey {
        case version
        case tabs
        case selectedPath = "selected_path"
        case paneMode = "pane_mode"
        case selectedTag = "selected_tag"
        case starredOnly = "starred_only"
    }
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

    /// The vault's notes, folders and attachments, used to resolve embed targets.
    @Published private(set) var treeEntries: [TreeEntry] = []

    /// Whether the notes list is filtered to paths in the vault's starred manifest.
    @Published private(set) var starredOnly = false

    /// The vault's notes whose paths appear in the starred manifest.
    var starredNotes: [NoteSummary] { notes.filter(\.starred) }

    /// The current search results or vault listing, after the optional Starred filter.
    var visibleNotes: [NoteSummary] {
        let rows = searchResults ?? notes
        return starredOnly ? rows.filter(\.starred) : rows
    }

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

    /// The body the current blocks came from, used to reject an outline for an older body revision.
    @Published private(set) var blocksBody: String?

    /// The pages and body the latest presentation split came from.
    @Published private(set) var parsedSlides: [String] = []
    @Published private(set) var slidesPath: String?
    @Published private(set) var slidesBody: String?

    /// The current note's headings, only after its current body has been parsed.
    var outlineHeadings: [NoteOutlineHeading] {
        guard let note, note.path == selected?.path,
              blocksPath == note.path, blocksBody == note.body
        else { return [] }
        return blocks.compactMap(\.outlineHeading)
    }

    /// Slides for the current note, only after its current body has been split on the engine queue.
    var slideDeck: [String] {
        guard let note, note.path == selected?.path,
              slidesPath == note.path, slidesBody == note.body
        else { return [] }
        return parsedSlides
    }

    /// The latest request for the document view to scroll to one of its headings.
    @Published private(set) var outlineJumpRequest: NoteHeadingJump?

    /// The notes whose relationships point at `selected`.
    @Published private(set) var backlinks: [BacklinkSummary] = []

    /// Why the backlinks section is empty although a note is selected, if it failed at all.
    @Published private(set) var backlinksError: String?

    /// Notes whose prose mentions `selected` without linking to it.
    @Published private(set) var unlinkedMentions: [UnlinkedMentionSummary] = []

    /// Whether the unlinked-mentions query is still running.
    @Published private(set) var unlinkedMentionsLoading = false

    /// Why the unlinked-mentions section is empty although a note is selected, if it failed.
    @Published private(set) var unlinkedMentionsError: String?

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

    /// Local graph options and filters restored independently for the open vault.
    @Published private(set) var localGraphPreferences = IOSGraphPreferences.defaults

    /// Advanced query results projected into the currently loaded local graph.
    @Published private(set) var localGraphQueryMatches: [WholeVaultQueryMatches] = []

    /// Errors keyed by the query that failed; the graph keeps its last valid projection.
    @Published private(set) var localGraphQueryErrors: [String: String] = [:]

    /// Whether the current batch of local graph queries is waiting for its engine answer.
    @Published private(set) var localGraphQueryBusy = false

    /// Why graph preferences could not be read or written.
    @Published private(set) var localGraphPreferencesError: String?

    /// The last failure, already worded for a human and rendered as an inline banner.
    @Published private(set) var error: String?

    /// Confirmation after saving or restoring the iOS navigation workspace.
    @Published private(set) var workspaceNotice: String?

    /// Whether a query of the current generation is still running.
    @Published private(set) var busy = false

    /// Whether the editor is open on the body of `editedNote`.
    @Published private(set) var editing = false

    /// The selected read or edit presentation for the body of the open note.
    @Published private(set) var noteBodyMode = NoteBodyMode.read

    /// The body being edited, without the frontmatter of the note it belongs to.
    @Published var draft = ""

    /// The selection in `draft`, measured in UTF-16 code units for the native text view.
    @Published var draftSelection = NSRange(location: 0, length: 0)

    /// The slash token under the draft caret, or `nil` when the suggestions are closed.
    @Published private(set) var slashCommandContext: SlashCommandContext?

    /// The selected suggestion in the slash menu.
    @Published private(set) var slashCommandSelection = 0

    /// The engine's own message for the last failed save; the editor keeps it on screen.
    @Published private(set) var saveError: String?

    /// Whether this editor is actively recording a WAV attachment.
    @Published private(set) var audioRecording = false
    @Published private(set) var audioRecordingBusy = false
    @Published private(set) var audioRecordingError: String?
    private var audioRecorder: AVAudioRecorder?
    private var audioRecordingPath: String?
    private var audioRecordingTemporaryURL: URL?
    private var audioRecordingPrefix: String?
    private var pendingAudioPaths: [String] = []
    private var audioGeneration = 0

    /// The current vault's template settings and paths, loaded when the editor opens its selector.
    @Published private(set) var templateConfiguration = TemplateConfiguration.defaults
    @Published private(set) var templatePaths: [String] = []

    /// Why the template selector or settings could not be loaded or saved.
    @Published private(set) var templateError: String?

    /// Whether template settings and paths are being read.
    @Published private(set) var templateLoading = false

    /// Whether updated template settings are being written.
    @Published private(set) var templateSaving = false

    /// Whether a template is being read for insertion into the draft.
    @Published private(set) var templateReading = false

    /// The open vault's Daily Notes destination, date format, and optional template path.
    @Published private(set) var dailyNotesConfiguration = DailyNotesConfiguration.defaults

    /// The templates available to the Daily Notes settings picker.
    @Published private(set) var dailyNotesTemplatePaths: [String] = []

    /// Whether Daily Notes settings are being read or written.
    @Published private(set) var dailyNotesLoading = false
    @Published private(set) var dailyNotesSaving = false

    /// Whether today's note is being opened or created.
    @Published private(set) var dailyNoteBusy = false

    /// Why Daily Notes settings could not be loaded or saved.
    @Published private(set) var dailyNotesError: String?

    /// The open vault's ZK Prefixer format and optional template path.
    @Published private(set) var zkPrefixerConfiguration = ZkPrefixerConfiguration.defaults

    /// The template paths available to ZK Prefixer settings.
    @Published private(set) var zkPrefixerTemplatePaths: [String] = []

    /// Whether ZK Prefixer settings are being read or written.
    @Published private(set) var zkPrefixerLoading = false
    @Published private(set) var zkPrefixerSaving = false

    /// Why ZK Prefixer settings could not be loaded or saved.
    @Published private(set) var zkPrefixerError: String?

    /// Why the last Date property save failed; the property editor keeps its draft on screen.
    @Published private(set) var datePropertyError: String?

    /// What `startEdit` put in `draft`, so an untouched editor is not reported as unsaved.
    private var seededDraft = ""

    private var currentSlashCommandKey: String?
    private var dismissedSlashCommandKey: String?

    /// The note `draft` belongs to, or `nil` while nothing is being edited.
    private var editedNote: NoteSummary?

    /// Increases with every query, so an answer for an older selection is dropped.
    private var generation = 0

    /// Increases with every template query or save, so an older vault answer is dropped.
    private var templatesGeneration = 0

    /// Increases with every Daily Notes settings or note request, so stale answers are dropped.
    private var dailyNotesGeneration = 0
    private var dailyNoteGeneration = 0
    private var zkPrefixerGeneration = 0

    /// Increases with every graph load, so an answer for a view that has moved on is dropped.
    private var graphGeneration = 0
    private var localGraphQueryGeneration = 0
    private var localGraphQueryTask: Task<Void, Never>?
    private var localGraphResult: LocalGraphResult?
    private var localGraphAppliedSearchQuery = ""
    private var outlineJumpSequence = 0

    /// Increases with every unlinked-mentions query, independently of other pane requests.
    private var unlinkedMentionsGeneration = 0

    /// Increases with every body parse, so a slow parse of one note cannot replace a newer one.
    private var bodyGeneration = 0

    private let engine = VaultEngine()
    private let graphPreferencesStore: IOSGraphPreferencesStore

    /// Where the app keeps its own files: the vault the bundle seeds, and the launcher's list.
    private var documentsDirectoryURL: URL?

    /// The `recent-vaults.properties` file the launcher reads and writes, or `nil` when the
    /// Documents directory could not be resolved.
    private var recentsFileURL: URL?

    init(documentsDirectory: URL? = nil, applicationSupportDirectory: URL? = nil) {
        if let documents = documentsDirectory {
            documentsDirectoryURL = documents
            recentsFileURL = documents.appendingPathComponent(Self.recentsFileName)
        } else if let documents = try? FileManager.default.url(
            for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true) {
            documentsDirectoryURL = documents
            recentsFileURL = documents.appendingPathComponent(Self.recentsFileName)
        }
        let support = applicationSupportDirectory ?? (try? FileManager.default.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
        graphPreferencesStore = IOSGraphPreferencesStore(
            directory: support?.appendingPathComponent("Onyx", isDirectory: true))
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
    var hasUnsavedDraft: Bool {
        editing && (draft != seededDraft || audioRecording || audioRecordingBusy || !pendingAudioPaths.isEmpty)
    }

    /// The local graph's filters, distinct from whole-vault graph settings.
    var localGraphFilters: IOSGraphFilters { localGraphPreferences.filters }

    /// The editor commands matching the slash token under the current caret.
    var slashCommandResults: [String] {
        guard let context = slashCommandContext else { return [] }
        return MarkdownKt.markdownSlashCommandIds(query: context.query)
    }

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

    /// Saves the current iOS navigation path and note-list filters beside the vault.
    func saveWorkspace(navigationPath: [NoteSummary]) {
        guard isOpen, !editing else {
            error = "Save or cancel the body of \(editedTitle) before saving a workspace."
            return
        }
        var tabs = navigationPath.map(\.path)
        if let selected, tabs.last != selected.path { tabs.append(selected.path) }
        let snapshot = IOSWorkspaceSnapshot(
            version: 1,
            tabs: tabs,
            selectedPath: selected?.path,
            paneMode: notePaneMode == .graph ? "Graph" : "Document",
            selectedTag: nil,
            starredOnly: starredOnly)
        do {
            let file = try workspaceFile(createParent: true)
            try JSONEncoder().encode(snapshot).write(to: file, options: .atomic)
            workspaceNotice = "Workspace saved."
            error = nil
        } catch {
            self.error = "Workspace could not be saved: \(error.localizedDescription)"
        }
    }

    /// Restores a validated snapshot and returns its navigation stack for `RootView`.
    func restoreWorkspace() async -> [NoteSummary]? {
        guard isOpen, !editing else {
            error = "Save or cancel the body of \(editedTitle) before restoring a workspace."
            return nil
        }
        do {
            let file = try workspaceFile(createParent: false)
            guard FileManager.default.fileExists(atPath: file.path) else {
                workspaceNotice = "No saved workspace for this vault."
                return nil
            }
            let snapshot = try JSONDecoder().decode(IOSWorkspaceSnapshot.self, from: Data(contentsOf: file))
            guard snapshot.version == 1 else {
                throw OnyxEngineError("Unsupported workspace version \(snapshot.version).")
            }
            let available = Dictionary(uniqueKeysWithValues: notes.map { ($0.path, $0) })
            var tabs = snapshot.tabs.filter { available[$0] != nil }
            var seen = Set<String>()
            tabs = tabs.filter { seen.insert($0).inserted }
            let selectedPath = snapshot.selectedPath.flatMap { available[$0] == nil ? nil : $0 }
                ?? tabs.last
            if let selectedPath, !tabs.contains(selectedPath) { tabs.append(selectedPath) }
            let mode: NotePaneMode = snapshot.paneMode == "Graph" ? .graph : .document

            starredOnly = snapshot.starredOnly
            notePaneMode = .document
            if let selectedPath, let active = available[selectedPath] {
                await select(active)
                if mode == .graph { await showGraph() }
            } else {
                selected = nil
                note = nil
                clearGraph()
            }
            workspaceNotice = "Workspace restored."
            error = nil
            return tabs.compactMap { available[$0] }
        } catch {
            workspaceNotice = nil
            self.error = "Workspace could not be restored: \(error.localizedDescription)"
            return nil
        }
    }

    func dismissWorkspaceNotice() {
        workspaceNotice = nil
    }

    /// Closes the open session and returns to the launcher; the vault stays in the recent list.
    func closeVault() async {
        if editing {
            error = "Save or cancel the body of \(editedTitle) before leaving this vault."
            return
        }
        generation += 1
        clearGlobalSearch()
        busy = false
        vaultPath = ""
        notes = []
        treeEntries = []
        starredOnly = false
        resetPane()
        error = nil
        renameNotice = nil
        cancelCreate()
        cancelRename()
        clearEdit()
        clearTemplateState()
        clearDailyNotesState()
        localGraphPreferences = .defaults
        localGraphPreferencesError = nil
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
        clearTemplateState()
        clearDailyNotesState()
        clearGlobalSearch()
        localGraphPreferences = .defaults
        localGraphPreferencesError = nil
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
            localGraphPreferences = .defaults
            localGraphPreferencesError = nil
            error = message
            refreshRecentsAvailability()
        case let .value(listed):
            vaultPath = path
            notes = listed
            resetPane()
            if case let .value(tree) = await engine.tree() { treeEntries = tree }
            restoreLocalGraphPreferences(for: path)
            error = nil
            // Only a vault that really opened is remembered, exactly as the desktop records it.
            recordRecent(path)
        }
    }

    /// Copies a folder selected through Files into Documents before opening it as a vault.
    func importVault(from source: URL) async {
        guard !editing else {
            error = "Save or cancel the body of \(editedTitle) before opening another vault."
            return
        }
        let accessed = source.startAccessingSecurityScopedResource()
        defer { if accessed { source.stopAccessingSecurityScopedResource() } }
        do {
            let values = try source.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
            guard values.isDirectory == true, values.isSymbolicLink != true else {
                throw OnyxEngineError("Choose a vault folder, not a file or symbolic link.")
            }
            let documents = try documentsDirectory()
            let destinationRoot = documents.appendingPathComponent("Imported Vaults", isDirectory: true)
            let sourcePath = source.resolvingSymlinksInPath().standardizedFileURL.path
            let destinationRootPath = destinationRoot.standardizedFileURL.path
            if sourcePath == destinationRootPath || sourcePath.hasPrefix(destinationRootPath + "/")
                || destinationRootPath.hasPrefix(sourcePath + "/")
            {
                throw OnyxEngineError("The selected folder overlaps Onyx's private vault copies.")
            }
            try FileManager.default.createDirectory(at: destinationRoot, withIntermediateDirectories: true)
            let originalName = source.lastPathComponent
            var destinationName = originalName
            var suffix = 1
            while FileManager.default.fileExists(atPath: destinationRoot.appendingPathComponent(destinationName).path) {
                destinationName = "\(originalName)-\(suffix)"
                suffix += 1
            }
            let staging = destinationRoot.appendingPathComponent(".copy-\(UUID().uuidString)", isDirectory: true)
            do {
                try FileManager.default.copyItem(at: source, to: staging)
                let destination = destinationRoot.appendingPathComponent(destinationName, isDirectory: true)
                try FileManager.default.moveItem(at: staging, to: destination)
                await openVault(at: destination.path)
            } catch {
                try? FileManager.default.removeItem(at: staging)
                throw error
            }
        } catch {
            self.error = "The vault could not be copied: \(error.localizedDescription)"
        }
    }

    // MARK: - Selecting a note

    /// Selects a uniformly chosen note from the open vault, if it has any.
    func openRandomNote(nextIndex: (Int) -> Int = { Int.random(in: 0..<$0) }) async {
        guard isOpen, !editing,
              let target = chooseRandomNote(from: notes, nextIndex: nextIndex)
        else { return }
        await select(target)
    }

    /// Opens today's note at the vault's configured path, creating it only when it is absent.
    func openDailyNote() async {
        guard isOpen, !dailyNoteBusy else { return }
        if editing {
            error = "Save or cancel the body of \(editedTitle) before opening today's note."
            return
        }

        dailyNoteGeneration += 1
        let dailyMine = dailyNoteGeneration
        let openedVault = vaultPath
        let mine = begin()
        dailyNoteBusy = true
        defer {
            end(mine)
            if dailyMine == dailyNoteGeneration { dailyNoteBusy = false }
        }

        let dailyConfiguration: DailyNotesConfiguration
        switch await engine.dailyNotesConfig() {
        case let .failure(message):
            guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
            error = message
            return
        case let .value(configuration):
            guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
            dailyConfiguration = configuration
        }

        let dateConfiguration = TemplateConfiguration(
            folder: TemplateConfiguration.defaults.folder,
            dateFormat: dailyConfiguration.dateFormat,
            timeFormat: TemplateConfiguration.defaults.timeFormat)
        let processor = TemplateProcessor(
            clock: TemplateSystemClock(),
            timeZone: Kotlinx_datetimeTimeZone.companion.currentSystemDefault())
        let datePath = processor.expand(
            template: "{{date:\(dailyConfiguration.dateFormat)}}",
            title: "",
            config: dateConfiguration.sharedLogicValue)
        let title = datePath.split(separator: "/").last.map(String.init) ?? datePath

        var body = ""
        if let templatePath = dailyConfiguration.template {
            let templateConfiguration: TemplateConfiguration
            switch await engine.templatesConfig() {
            case let .failure(message):
                guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
                error = message
                return
            case let .value(configuration):
                guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
                templateConfiguration = configuration
            }

            let source: String
            switch await engine.readTemplate(templatePath) {
            case let .failure(message):
                guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
                error = message
                return
            case let .value(template):
                guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
                source = template
            }
            body = processor.expand(
                template: source,
                title: title,
                config: templateConfiguration.sharedLogicValue)
        }

        let answer = await engine.dailyNote(title: title, datePath: datePath, body: body)
        guard isCurrentDailyNote(dailyMine, query: mine, vault: openedVault) else { return }
        switch answer {
        case let .failure(message):
            error = message
        case let .value(document):
            guard let fresh = await listed(document, current: mine),
                  isCurrentDailyNote(dailyMine, query: mine, vault: openedVault)
            else { return }
            await select(fresh)
        }
    }

    /// Selects `target` and loads its note and backlinks.
    ///
    /// The note is drawn as soon as `show` answers; the backlinks follow and report a failure of
    /// their own, because the note itself is already readable.
    func select(_ target: NoteSummary) async {
        // The editor keeps the pane until Save or Cancel, so a selection cannot drop a draft.
        guard !editing else { return }
        if selected?.path != target.path { outlineJumpRequest = nil }
        // The screen already shows this note — it was just created, or renamed into this path — so
        // re-reading it would only replace what is on screen with the same note.
        if selected?.path == target.path, note?.path == target.path, !busy { return }
        if selected?.path == target.path && busy { return }
        let sameNote = selected?.path == target.path
        selected = target
        if !sameNote {
            unlinkedMentionsGeneration += 1
            note = nil
            backlinks = []
            unlinkedMentions = []
        }
        backlinksError = nil
        unlinkedMentionsError = nil
        unlinkedMentionsLoading = false
        let mine = begin()
        defer { end(mine) }

        let shown = await engine.show(target.title)
        guard isCurrent(mine) else { return }
        let shownDocument: NoteDocument
        switch shown {
        case let .failure(message):
            error = message
            unlinkedMentionsLoading = false
            return
        case let .value(document):
            note = document
            shownDocument = document
        }

        if case let .value(tree) = await engine.tree() {
            guard isCurrent(mine) else { return }
            treeEntries = tree
        }

        await refreshUnlinkedMentions(target)
        guard isCurrent(mine) else { return }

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

    /// Toggles the selected note's vault-level starred state without changing its Markdown.
    func toggleStarred() async {
        guard isOpen, !editing, !busy,
              let target = selected,
              let shown = note,
              shown.path == target.path
        else { return }

        let mine = begin()
        defer { end(mine) }
        switch await engine.setStarred(target.path, starred: !shown.starred) {
        case let .failure(message):
            guard isCurrent(mine) else { return }
            error = message
        case let .value(saved):
            guard isCurrent(mine) else { return }
            notes = notes.map { $0.path == saved.path ? NoteSummary(saved) : $0 }
            guard let fresh = await listed(saved, current: mine) else { return }
            selected = fresh
            note = saved
            if let searchResults {
                self.searchResults = searchResults.map { $0.path == fresh.path ? fresh : $0 }
            }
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

    /// Opens the document pane and asks it to scroll to [line].
    func jumpToHeading(line: Int) {
        guard !editing, let selected,
              outlineHeadings.contains(where: { $0.line == line })
        else { return }
        if notePaneMode != .document { showDocument() }
        outlineJumpSequence += 1
        outlineJumpRequest = NoteHeadingJump(
            path: selected.path,
            line: line,
            sequence: outlineJumpSequence)
    }

    /// Resolves an embed with the same note-first and ambiguity rules as Compose.
    func resolveEmbedTarget(_ target: String) -> MarkdownEmbedTarget? {
        MarkdownKt.markdownResolveEmbedTarget(
            entries: treeEntries,
            notes: notes.map(\.reference),
            target: target)
    }

    /// Reads an embedded note without changing the note selected in the main pane.
    func embeddedNote(path: String) async -> NoteDocument? {
        switch await engine.show(path) {
        case .failure:
            return nil
        case let .value(document):
            return document
        }
    }

    /// Parses one embedded note on the engine queue, optionally slicing it to a heading.
    func embeddedBlocks(_ body: String, heading: String?, blockId: String?) async -> [NoteBlock]? {
        await engine.parseEmbeddedBlocks(body, heading: heading, blockId: blockId)
    }

    /// Reads the neighbourhood of `selected` again, for the pane's `Try again`.
    func reloadGraph() async {
        await loadGraph()
    }

    /// Persists local graph options and filters separately for each open vault.
    func updateLocalGraphPreferences(_ preferences: IOSGraphPreferences) {
        guard isOpen else { return }
        localGraphPreferences = preferences
        persistLocalGraphPreferences()
    }

    private func restoreLocalGraphPreferences(for vaultPath: String) {
        do {
            localGraphPreferences = try graphPreferencesStore.load(vaultPath: vaultPath)
            localGraphPreferencesError = nil
            let query = localGraphPreferences.filters.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            localGraphAppliedSearchQuery = requiresAdvancedGraphQuery(query) ? "" : query
        } catch {
            localGraphPreferences = .defaults
            localGraphPreferencesError = "Local graph preferences could not be loaded: \(error.localizedDescription)"
            localGraphAppliedSearchQuery = ""
        }
        localGraphQueryMatches = []
        localGraphQueryErrors = [:]
    }

    private func persistLocalGraphPreferences() {
        guard !vaultPath.isEmpty else { return }
        do {
            try graphPreferencesStore.save(localGraphPreferences, vaultPath: vaultPath)
            localGraphPreferencesError = nil
        } catch {
            localGraphPreferencesError = "Local graph preferences could not be saved: \(error.localizedDescription)"
        }
    }

    /// Updates note-neighbourhood settings and reloads the BFS when the graph pane is visible.
    func updateLocalGraphOptions(
        depth: Int,
        outgoing: Bool,
        backlinks: Bool,
        internalLinks: Bool
    ) async {
        var updated = localGraphPreferences
        updated.depth = min(max(depth, 1), 5)
        updated.outgoing = outgoing
        updated.backlinks = backlinks
        updated.internalLinks = internalLinks
        guard updated != localGraphPreferences else { return }
        updateLocalGraphPreferences(updated)
        if notePaneMode == .graph { await loadGraph() }
    }

    /// Updates filters independently of the whole-vault graph and reprojects its cached BFS result.
    func updateLocalGraphFilters(_ filters: IOSGraphFilters) async {
        guard localGraphPreferences.filters != filters else { return }
        var updated = localGraphPreferences
        updated.filters = filters
        updateLocalGraphPreferences(updated)
        let query = filters.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        if !requiresAdvancedGraphQuery(query) || localGraphQueryMatches.contains(where: { $0.query == query }) {
            localGraphAppliedSearchQuery = query
        }
        rebuildLocalGraphPicture()
        guard notePaneMode == .graph else { return }
        await refreshLocalGraphQueries(for: filters, graphGenerationAtRequest: graphGeneration)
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
        localGraphQueryGeneration += 1
        localGraphQueryTask?.cancel()
        localGraphQueryTask = nil
        localGraphQueryBusy = false
        graphBusy = true
        graphError = nil
        let preferences = localGraphPreferences
        let answer = await engine.localGraph(
            target.title,
            depth: preferences.depth,
            outgoing: preferences.outgoing,
            backlinks: preferences.backlinks,
            internalLinks: preferences.internalLinks)
        guard mine == graphGeneration else { return }
        switch answer {
        case let .failure(message):
            graphError = message
            localGraphResult = nil
            graph = nil
        case let .value(result):
            localGraphResult = result
            let query = preferences.filters.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if !requiresAdvancedGraphQuery(query) || localGraphQueryMatches.contains(where: { $0.query == query }) {
                localGraphAppliedSearchQuery = query
            } else {
                localGraphAppliedSearchQuery = ""
            }
            rebuildLocalGraphPicture()
        }
        graphBusy = false
        if localGraphResult != nil {
            await refreshLocalGraphQueries(for: preferences.filters, graphGenerationAtRequest: mine)
        }
    }

    /// Forgets the graph and stops waiting for one.
    ///
    /// The generation moves on first, so an answer that arrives afterwards cannot repopulate a pane
    /// that has already moved on.
    private func clearGraph() {
        graphGeneration += 1
        localGraphQueryGeneration += 1
        localGraphQueryTask?.cancel()
        localGraphQueryTask = nil
        localGraphQueryBusy = false
        localGraphQueryMatches = []
        localGraphQueryErrors = [:]
        localGraphResult = nil
        graphBusy = false
        graph = nil
        graphError = nil
    }

    private func rebuildLocalGraphPicture() {
        guard notePaneMode == .graph,
              let selected,
              let result = localGraphResult else {
            graph = nil
            return
        }
        let filters = localGraphFilters
        let groups = filters.colorGroups.map { group in
            WholeVaultColorGroup(
                id: group.id,
                query: group.query,
                color: group.color,
                visible: group.visible)
        }
        let projectionFilters = WholeVaultFilters(
            showAttachments: filters.showAttachments,
            showTags: filters.showTags,
            showOrphans: filters.showOrphans,
            showUnresolved: filters.showUnresolved,
            searchQuery: localGraphAppliedSearchQuery,
            colorGroups: groups)
        graph = LocalNoteGraphKt.localNoteGraphPicture(
            focus: selected.reference,
            result: result,
            knownNotes: notes.map(\.reference),
            filters: projectionFilters,
            queryMatches: localGraphQueryMatches,
            cap: LocalNoteGraphKt.LOCAL_GRAPH_NEIGHBOUR_CAP)
    }

    private func localGraphQueries(for filters: IOSGraphFilters) -> [String] {
        let mainQuery = filters.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        var candidates = [String]()
        if requiresAdvancedGraphQuery(mainQuery) { candidates.append(mainQuery) }
        candidates.append(contentsOf: filters.colorGroups.map {
            $0.query.trimmingCharacters(in: .whitespacesAndNewlines)
        })
        var seen = Set<String>()
        return candidates.filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    private func requiresAdvancedGraphQuery(_ query: String) -> Bool {
        query.contains(":") || (query.count >= 2 && query.hasPrefix("/") && query.hasSuffix("/"))
    }

    private func refreshLocalGraphQueries(
        for filters: IOSGraphFilters,
        graphGenerationAtRequest: Int
    ) async {
        localGraphQueryGeneration += 1
        let requestGeneration = localGraphQueryGeneration
        localGraphQueryTask?.cancel()
        localGraphQueryTask = nil
        let queries = localGraphQueries(for: filters)
        let mainQuery = filters.searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        if !requiresAdvancedGraphQuery(mainQuery) {
            localGraphAppliedSearchQuery = mainQuery
        } else if localGraphQueryMatches.contains(where: { $0.query == mainQuery }) {
            localGraphAppliedSearchQuery = mainQuery
        }
        localGraphQueryErrors = [:]
        rebuildLocalGraphPicture()

        guard !queries.isEmpty, localGraphResult != nil else {
            localGraphQueryBusy = false
            localGraphQueryMatches = []
            rebuildLocalGraphPicture()
            return
        }

        localGraphQueryBusy = true
        let previousMatches = localGraphQueryMatches
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                if requestGeneration == self.localGraphQueryGeneration {
                    self.localGraphQueryBusy = false
                    self.localGraphQueryTask = nil
                }
            }
            do {
                try await Task.sleep(nanoseconds: 180_000_000)
                guard !Task.isCancelled,
                      requestGeneration == self.localGraphQueryGeneration,
                      graphGenerationAtRequest == self.graphGeneration else { return }
                switch await self.engine.graphQuery(queries) {
                case let .failure(message):
                    guard requestGeneration == self.localGraphQueryGeneration,
                          graphGenerationAtRequest == self.graphGeneration else { return }
                    self.localGraphQueryErrors = Dictionary(uniqueKeysWithValues: queries.map { ($0, message) })
                case let .value(answer):
                    guard requestGeneration == self.localGraphQueryGeneration,
                          graphGenerationAtRequest == self.graphGeneration else { return }
                    let results = queries.enumerated().map { index, query in
                        (query, answer.results.indices.contains(index) ? answer.results[index] : nil)
                    }
                    var errors = [String: String]()
                    for (query, result) in results {
                        if let result {
                            if let error = result.error { errors[query] = error }
                        } else {
                            errors[query] = "No result was returned for this query."
                        }
                    }
                    let mainResult = results.first(where: { $0.0 == mainQuery })?.1
                    let mainQueryValid = !self.requiresAdvancedGraphQuery(mainQuery) ||
                        (mainResult != nil && mainResult?.error == nil)
                    if mainQueryValid {
                        self.localGraphAppliedSearchQuery = mainQuery
                        self.localGraphQueryMatches = results.compactMap { query, result in
                            if let result, result.error == nil {
                                return WholeVaultQueryMatches(query: query, paths: Set(result.matches))
                            }
                            return previousMatches.first { $0.query == query }
                        }
                    } else {
                        self.localGraphQueryMatches = previousMatches
                    }
                    self.localGraphQueryErrors = errors
                }
                self.rebuildLocalGraphPicture()
            } catch is CancellationError {
                return
            } catch {
                guard requestGeneration == self.localGraphQueryGeneration,
                      graphGenerationAtRequest == self.graphGeneration else { return }
                self.localGraphQueryErrors = Dictionary(uniqueKeysWithValues: queries.map {
                    ($0, error.localizedDescription)
                })
                self.rebuildLocalGraphPicture()
            }
        }
        localGraphQueryTask = task
        await task.value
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
        draftSelection = NSRange(location: (draft as NSString).length, length: 0)
        seededDraft = draft
        editedNote = selected ?? NoteSummary(shown)
        saveError = nil
        clearSlashCommandState()
        audioRecordingError = nil
        editing = true
        noteBodyMode = .livePreview
    }

    /// Selects a body presentation without replacing the draft or its caret.
    @discardableResult
    func selectNoteBodyMode(_ mode: NoteBodyMode) -> Bool {
        if mode == .read {
            guard !hasUnsavedDraft else { return false }
            if editing {
                cancelEdit()
            } else {
                noteBodyMode = .read
            }
            return true
        }
        if !editing {
            startEdit()
            guard editing else { return false }
        }
        noteBodyMode = mode
        return true
    }

    /// Recomputes the slash token after the body or selection changes in the native editor.
    func updateSlashCommandContext() {
        guard editing else {
            clearSlashCommandState()
            return
        }
        let length = (draft as NSString).length
        let start = min(max(draftSelection.location, 0), length)
        let endValue = draftSelection.location.addingReportingOverflow(draftSelection.length)
        let end = endValue.overflow ? length : min(max(endValue.partialValue, start), length)
        guard let detected = MarkdownKt.markdownSlashCommandContext(
            text: draft,
            selectionStart: Int32(start),
            selectionEnd: Int32(end))
        else {
            slashCommandContext = nil
            slashCommandSelection = 0
            currentSlashCommandKey = nil
            dismissedSlashCommandKey = nil
            return
        }

        let key = "\(detected.slashStart):\(detected.cursor):\(detected.query)"
        if currentSlashCommandKey != key { slashCommandSelection = 0 }
        currentSlashCommandKey = key
        if dismissedSlashCommandKey == key {
            slashCommandContext = nil
        } else {
            dismissedSlashCommandKey = nil
            slashCommandContext = detected
        }
    }

    /// Closes suggestions until the draft or caret changes.
    func dismissSlashCommand() {
        dismissedSlashCommandKey = currentSlashCommandKey
        slashCommandContext = nil
        slashCommandSelection = 0
    }

    /// Moves the highlighted suggestion, wrapping at either end of the list.
    func moveSlashCommandSelection(_ delta: Int) {
        let count = slashCommandResults.count
        guard count > 0 else { return }
        slashCommandSelection = (slashCommandSelection + delta + count) % count
    }

    /// Removes the active slash token and runs its editor action. Returns true when the view must
    /// open the template picker for `editor.insert-template`.
    @discardableResult
    func runSlashCommand(_ commandId: String) -> Bool {
        guard let context = slashCommandContext,
              let removed = MarkdownKt.markdownRemoveSlashCommandInput(text: draft, context: context)
        else { return false }
        draft = removed.text
        draftSelection = NSRange(location: Int(removed.selection), length: 0)
        clearSlashCommandState()

        switch commandId {
        case "draft.save":
            Task { await save() }
        case "draft.cancel":
            cancelEdit()
        case "editor.insert-template":
            return true
        default:
            guard let edit = MarkdownKt.markdownEditorFormatCommand(
                text: draft,
                selectionStart: Int32(draftSelection.location),
                selectionLength: Int32(draftSelection.length),
                commandId: commandId)
            else { return false }
            draft = edit.text
            draftSelection = NSRange(
                location: Int(edit.selectionStart),
                length: Int(edit.selectionLength))
        }
        return false
    }

    /// Loads the current vault's settings and configured Markdown template paths for the selector.
    func loadTemplates() async {
        guard isOpen else { return }
        templatesGeneration += 1
        let mine = templatesGeneration
        let openedVault = vaultPath
        templateLoading = true
        templateError = nil
        templatePaths = []
        defer {
            if mine == templatesGeneration { templateLoading = false }
        }

        switch await engine.templatesConfig() {
        case let .failure(message):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templateError = message
            return
        case let .value(configuration):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templateConfiguration = configuration
        }

        switch await engine.templates() {
        case let .failure(message):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templateError = message
        case let .value(paths):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templatePaths = paths
        }
    }

    /// Saves settings for the open vault and refreshes the paths shown in its selector.
    func saveTemplateConfiguration(_ configuration: TemplateConfiguration) async {
        guard isOpen else { return }
        templatesGeneration += 1
        let mine = templatesGeneration
        let openedVault = vaultPath
        templateSaving = true
        templateError = nil
        defer {
            if mine == templatesGeneration { templateSaving = false }
        }

        switch await engine.setTemplatesConfig(configuration) {
        case let .failure(message):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templateError = message
        case let .value(saved):
            guard mine == templatesGeneration, vaultPath == openedVault else { return }
            templateConfiguration = saved
            switch await engine.templates() {
            case let .failure(message):
                guard mine == templatesGeneration, vaultPath == openedVault else { return }
                templatePaths = []
                templateError = message
            case let .value(paths):
                guard mine == templatesGeneration, vaultPath == openedVault else { return }
                templatePaths = paths
            }
        }
    }

    /// Loads the current vault's Daily Notes settings and available template paths.
    func loadDailyNotes() async {
        guard isOpen else { return }
        dailyNotesGeneration += 1
        let mine = dailyNotesGeneration
        let openedVault = vaultPath
        dailyNotesLoading = true
        dailyNotesError = nil
        defer {
            if mine == dailyNotesGeneration { dailyNotesLoading = false }
        }

        switch await engine.dailyNotesConfig() {
        case let .failure(message):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesError = message
            return
        case let .value(configuration):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesConfiguration = configuration
        }

        switch await engine.templates() {
        case let .failure(message):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesTemplatePaths = []
            dailyNotesError = message
        case let .value(paths):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesTemplatePaths = paths
        }
    }

    /// Saves the Daily Notes settings for the open vault.
    func saveDailyNotesConfiguration(_ configuration: DailyNotesConfiguration) async {
        guard isOpen else { return }
        dailyNotesGeneration += 1
        let mine = dailyNotesGeneration
        let openedVault = vaultPath
        dailyNotesSaving = true
        dailyNotesError = nil
        defer {
            if mine == dailyNotesGeneration { dailyNotesSaving = false }
        }

        switch await engine.setDailyNotesConfig(configuration) {
        case let .failure(message):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesError = message
        case let .value(saved):
            guard mine == dailyNotesGeneration, vaultPath == openedVault else { return }
            dailyNotesConfiguration = saved
            dailyNotesError = nil
        }
    }

    /// Loads the current vault's ZK Prefixer settings and available templates.
    func loadZkPrefixerSettings() async {
        guard isOpen, !zkPrefixerLoading, !zkPrefixerSaving else { return }
        zkPrefixerGeneration += 1
        let mine = zkPrefixerGeneration
        let openedVault = vaultPath
        zkPrefixerLoading = true
        zkPrefixerError = nil
        defer {
            if mine == zkPrefixerGeneration { zkPrefixerLoading = false }
        }

        switch await engine.zkPrefixerConfig() {
        case let .failure(message):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerError = message
            return
        case let .value(configuration):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerConfiguration = configuration
        }

        switch await engine.templates() {
        case let .failure(message):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerTemplatePaths = []
            zkPrefixerError = message
        case let .value(paths):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerTemplatePaths = paths
        }
    }

    /// Saves the ZK Prefixer settings for the open vault.
    func saveZkPrefixerConfiguration(_ configuration: ZkPrefixerConfiguration) async {
        guard isOpen else { return }
        zkPrefixerGeneration += 1
        let mine = zkPrefixerGeneration
        let openedVault = vaultPath
        zkPrefixerSaving = true
        zkPrefixerError = nil
        defer {
            if mine == zkPrefixerGeneration { zkPrefixerSaving = false }
        }

        switch await engine.setZkPrefixerConfig(configuration) {
        case let .failure(message):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerError = message
        case let .value(saved):
            guard mine == zkPrefixerGeneration, vaultPath == openedVault else { return }
            zkPrefixerConfiguration = saved
            zkPrefixerError = nil
        }
    }

    /// Creates a uniquely prefixed Zettelkasten note, optionally expanded from its saved template.
    func openZettel() async {
        guard isOpen else { return }
        if editing {
            error = "Save or cancel the body of \(editedTitle) before creating a Zettelkasten note."
            return
        }

        let mine = begin()
        defer { end(mine) }
        let openedVault = vaultPath
        let configuration: ZkPrefixerConfiguration
        switch await engine.zkPrefixerConfig() {
        case let .failure(message):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            error = message
            return
        case let .value(value):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            configuration = value
        }

        let templateConfiguration: TemplateConfiguration
        switch await engine.templatesConfig() {
        case let .failure(message):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            error = message
            return
        case let .value(value):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            templateConfiguration = value
        }

        let processor = ZkPrefixerProcessor(
            clock: TemplateSystemClock(),
            timeZone: Kotlinx_datetimeTimeZone.companion.currentSystemDefault())
        let prefix = processor.prefix(
            config: configuration.sharedLogicValue,
            templatesConfig: templateConfiguration.sharedLogicValue)
        let title = MarkdownKt.markdownUniqueZkPrefix(
            prefix: prefix,
            existingPaths: notes.map(\.path))
        var body = ""
        var templateSource: String?
        if let template = configuration.template {
            switch await engine.readTemplate(template) {
            case let .failure(message):
                guard isCurrent(mine), vaultPath == openedVault else { return }
                error = message
                return
            case let .value(source):
                guard isCurrent(mine), vaultPath == openedVault else { return }
                templateSource = source
                body = processor.expandTemplate(
                    template: source,
                    title: title,
                    config: templateConfiguration.sharedLogicValue)
            }
        }

        switch await engine.createZettel(prefix: prefix, body: body) {
        case let .failure(message):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            error = message
        case let .value(created):
            guard isCurrent(mine), vaultPath == openedVault else { return }
            var document = created
            if document.title != title, let templateSource {
                let updatedBody = processor.expandTemplate(
                    template: templateSource,
                    title: document.title,
                    config: templateConfiguration.sharedLogicValue)
                switch await engine.saveBody(document.path, body: updatedBody) {
                case let .failure(message):
                    guard isCurrent(mine), vaultPath == openedVault else { return }
                    error = message
                    return
                case let .value(saved):
                    guard isCurrent(mine), vaultPath == openedVault else { return }
                    document = saved
                }
            }
            let fresh = NoteSummary(document)
            notes = NoteOrderKt.notesInPaneOrder(notes: (notes + [fresh]).map(\.reference))
                .map { NoteSummary($0) }
            if let searchResults {
                self.searchResults = NoteOrderKt.notesInPaneOrder(notes: (searchResults + [fresh]).map(\.reference))
                    .map { NoteSummary($0) }
            }
            await select(fresh)
        }
    }

    /// Reads, expands and inserts one template into the draft without saving the note.
    func insertTemplate(_ path: String) async throws -> Bool {
        guard isOpen, editing, !templateReading, let target = editedNote else { return false }
        templateReading = true
        defer { templateReading = false }

        try Task.checkCancellation()
        let openedVault = vaultPath
        let configuration = templateConfiguration
        templateError = nil

        let answer = await engine.readTemplate(path)
        try Task.checkCancellation()

        switch answer {
        case let .failure(message):
            guard isOpen, vaultPath == openedVault, editing, editedNote?.path == target.path else {
                return false
            }
            templateError = message
            return false
        case let .value(source):
            guard isOpen, vaultPath == openedVault, editing, editedNote?.path == target.path else {
                return false
            }
            let processor = TemplateProcessor(
                clock: TemplateSystemClock(),
                timeZone: Kotlinx_datetimeTimeZone.companion.currentSystemDefault())
            let expanded = processor.expand(
                template: source,
                title: target.title,
                config: configuration.sharedLogicValue)
            guard let insertion = TemplateTextAdapter.replacingSelection(
                draftSelection, in: draft, with: expanded)
            else {
                templateError = "The selected text range is no longer available."
                return false
            }
            draft = insertion.text
            draftSelection = insertion.selectedRange
            return true
        }
    }

    /// Leaves the editor and throws the draft away. No request is sent, so the file keeps its body.
    func cancelEdit() {
        guard editing else { return }
        clearEdit()
    }


    private func removePendingAudioFiles() {
        let vault = URL(fileURLWithPath: vaultPath, isDirectory: true)
        for path in pendingAudioPaths {
            try? FileManager.default.removeItem(at: vault.appendingPathComponent(path))
        }
        pendingAudioPaths = []
    }

    /// Requests microphone access and starts a mono 16-bit PCM WAV capture in `Audio/`.
    func startAudioRecording() async {
        guard editing, let target = editedNote, !audioRecordingBusy, !audioRecording else { return }
        audioGeneration += 1
        let mine = audioGeneration
        let openedVault = vaultPath
        audioRecordingBusy = true
        audioRecordingError = nil
        defer { if mine == audioGeneration { audioRecordingBusy = false } }

        let allowed = await withCheckedContinuation { continuation in
            AVAudioApplication.requestRecordPermission { continuation.resume(returning: $0) }
        }
        guard mine == audioGeneration, editing, editedNote?.path == target.path, vaultPath == openedVault else { return }
        guard allowed else {
            audioRecordingError = "Microphone permission is required to record audio."
            return
        }

        let directory = URL(fileURLWithPath: openedVault, isDirectory: true)
            .appendingPathComponent("Audio", isDirectory: true)
        do {
            let fileManager = FileManager.default
            if fileManager.fileExists(atPath: directory.path) {
                let values = try directory.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
                guard values.isDirectory == true, values.isSymbolicLink != true else {
                    throw OnyxEngineError("The vault's Audio folder is not a regular directory.")
                }
            } else {
                try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
            }
            try await activateAudioCaptureSession()
            guard mine == audioGeneration, editing, editedNote?.path == target.path, vaultPath == openedVault else {
                await deactivateAudioCaptureSession()
                return
            }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.timeZone = .current
            formatter.dateFormat = "yyyyMMddHHmmss"
            let prefix = "Recording-\(formatter.string(from: Date()))"
            var title = MarkdownKt.markdownUniqueZkPrefix(
                prefix: prefix,
                existingPaths: treeEntries.map(\.path) + pendingAudioPaths)
            var relativePath = "Audio/\(title).wav"
            var suffix = 1
            while fileExistsOrSymbolicLink(
                URL(fileURLWithPath: openedVault, isDirectory: true).appendingPathComponent(relativePath)) {
                title = "\(prefix)-\(suffix)"
                relativePath = "Audio/\(title).wav"
                suffix += 1
            }
            let temporaryURL = directory.appendingPathComponent(".onyx-recording-\(UUID().uuidString).wav")
            let settings: [String: Any] = [
                AVFormatIDKey: kAudioFormatLinearPCM,
                AVSampleRateKey: 44_100,
                AVNumberOfChannelsKey: 1,
                AVLinearPCMBitDepthKey: 16,
                AVLinearPCMIsFloatKey: false,
                AVLinearPCMIsBigEndianKey: false,
            ]
            let recorder = try AVAudioRecorder(url: temporaryURL, settings: settings)
            guard recorder.record() else {
                try? FileManager.default.removeItem(at: temporaryURL)
                await deactivateAudioCaptureSession()
                audioRecordingError = "The microphone could not start recording."
                return
            }
            audioRecorder = recorder
            audioRecordingPath = relativePath
            audioRecordingTemporaryURL = temporaryURL
            audioRecordingPrefix = prefix
            audioRecording = true
        } catch {
            await deactivateAudioCaptureSession()
            audioRecordingError = error.localizedDescription
        }
    }

    /// Stops WAV capture, inserts its embed at the draft selection and refreshes the attachment tree.
    func stopAudioRecording() async {
        guard audioRecording, let recorder = audioRecorder,
              let plannedPath = audioRecordingPath,
              let temporaryURL = audioRecordingTemporaryURL,
              let prefix = audioRecordingPrefix
        else { return }
        let mine = audioGeneration
        let openedVault = vaultPath
        let notePath = editedNote?.path
        audioRecordingBusy = true
        defer { audioRecordingBusy = false }
        let url = recorder.url
        recorder.stop()
        audioRecorder = nil
        audioRecording = false
        await deactivateAudioCaptureSession()
        guard mine == audioGeneration, editing, editedNote?.path == notePath, vaultPath == openedVault else {
            try? FileManager.default.removeItem(at: temporaryURL)
            return
        }
        let byteCount = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.intValue ?? 0
        guard byteCount > 44 else {
            try? FileManager.default.removeItem(at: temporaryURL)
            audioRecordingPath = nil
            audioRecordingTemporaryURL = nil
            audioRecordingPrefix = nil
            audioRecordingError = "The recording contains no audio data."
            return
        }
        let vault = URL(fileURLWithPath: openedVault, isDirectory: true)
        var relativePath = plannedPath
        var suffix = 1
        while fileExistsOrSymbolicLink(vault.appendingPathComponent(relativePath)) {
            relativePath = "Audio/\(prefix)-\(suffix).wav"
            suffix += 1
        }
        let destination = vault.appendingPathComponent(relativePath)
        do {
            try FileManager.default.moveItem(at: temporaryURL, to: destination)
        } catch {
            try? FileManager.default.removeItem(at: temporaryURL)
            audioRecordingPath = nil
            audioRecordingTemporaryURL = nil
            audioRecordingPrefix = nil
            audioRecordingError = error.localizedDescription
            return
        }
        audioRecordingPath = nil
        audioRecordingTemporaryURL = nil
        audioRecordingPrefix = nil
        guard insertAudioAttachmentLink(relativePath) else {
            try? FileManager.default.removeItem(at: destination)
            return
        }
        Task {
            if case let .value(entries) = await engine.tree() { treeEntries = entries }
        }
    }

    /// Inserts a valid WAV attachment link at the current native text selection.
    @discardableResult
    func insertAudioAttachmentLink(_ path: String) -> Bool {
        guard let edit = MarkdownKt.markdownAudioAttachmentEdit(
            text: draft,
            selectionStart: Int32(draftSelection.location),
            selectionLength: Int32(draftSelection.length),
            path: path)
        else {
            audioRecordingError = "The audio attachment path is invalid."
            return false
        }
        draft = edit.text
        draftSelection = NSRange(location: Int(edit.selectionStart), length: 0)
        pendingAudioPaths.append(path)
        audioRecordingError = nil
        return true
    }

    /// Cancels an active recorder and removes audio files that have not been saved with the draft.
    func cancelAudioRecording() {
        audioGeneration += 1
        audioRecorder?.stop()
        audioRecorder = nil
        audioRecording = false
        audioRecordingBusy = false
        if let temporaryURL = audioRecordingTemporaryURL { try? FileManager.default.removeItem(at: temporaryURL) }
        audioRecordingPath = nil
        audioRecordingTemporaryURL = nil
        audioRecordingPrefix = nil
        for path in pendingAudioPaths {
            try? FileManager.default.removeItem(at: URL(fileURLWithPath: vaultPath).appendingPathComponent(path))
        }
        pendingAudioPaths = []
        Task { await deactivateAudioCaptureSession() }
    }

    private func activateAudioCaptureSession() async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            DispatchQueue.global(qos: .userInitiated).async {
                do {
                    let session = AVAudioSession.sharedInstance()
                    try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker])
                    try session.setActive(true)
                    continuation.resume()
                } catch {
                    continuation.resume(throwing: error)
                }
            }
        }
    }

    private func deactivateAudioCaptureSession() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            DispatchQueue.global(qos: .utility).async {
                try? AVAudioSession.sharedInstance().setActive(
                    false,
                    options: .notifyOthersOnDeactivation)
                continuation.resume()
            }
        }
    }

    /// Sends the draft as the body of the edited note and shows the note the engine answers.
    ///
    /// A rejected save keeps the editor open, the draft untouched and the engine's own message on
    /// screen: nothing the user typed is lost, and nothing is guessed.
    func save() async {
        guard editing, let target = editedNote else { return }
        guard !audioRecording && !audioRecordingBusy else {
            audioRecordingError = "Stop the audio recording before saving the note."
            return
        }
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
            clearEdit(deletePendingAudio: false)
            // A saved body is a new body: its blocks are re-parsed the same way they were first.
            await parseBody(document)
        }
    }

    /// Moves a heading section and saves the resulting note body through the engine.
    func moveOutlineHeading(fromLine: Int, toLine: Int) async {
        guard isOpen, !editing, !busy, notePaneMode == .document,
              let target = selected,
              let shown = note,
              shown.path == target.path
        else { return }

        let mine = begin()
        defer { end(mine) }
        let updated = await engine.reorderedBody(shown.body, fromLine: fromLine, toLine: toLine)
        guard isCurrent(mine), updated != shown.body else { return }
        switch await engine.saveBody(target.path, body: updated) {
        case let .failure(message):
            guard isCurrent(mine) else { return }
            error = message
        case let .value(saved):
            guard isCurrent(mine) else { return }
            note = saved
            let fresh = NoteSummary(saved)
            selected = fresh
            notes = notes.map { $0.path == fresh.path ? fresh : $0 }
            if let searchResults {
                self.searchResults = searchResults.map { $0.path == fresh.path ? fresh : $0 }
            }
            await parseBody(saved)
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
        let slides = await engine.parseSlides(document.body)
        guard mine == bodyGeneration else { return }
        blocks = parsed
        blocksPath = document.path
        blocksBody = document.body
        parsedSlides = slides
        slidesPath = document.path
        slidesBody = document.body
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
            unlinkedMentionsGeneration += 1
            selected = fresh
            note = document
            // A note that did not exist a moment ago cannot have backlinks yet.
            backlinks = []
            backlinksError = nil
            unlinkedMentions = []
            unlinkedMentionsError = nil
            unlinkedMentionsLoading = false
            creating = false
            createBusy = false
            createError = nil
            await refreshUnlinkedMentions(fresh)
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
                unlinkedMentionsGeneration += 1
                selected = fresh
                note = renamed.document
                unlinkedMentions = []
                unlinkedMentionsError = nil
                unlinkedMentionsLoading = false
                await refreshUnlinkedMentions(fresh)
                await parseBody(renamed.document)
                await refreshBacklinks(fresh)
                if notePaneMode == .graph { await loadGraph() }
            } else if let open = selected {
                await refreshUnlinkedMentions(open)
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
                unlinkedMentionsGeneration += 1
                selected = nil
                note = nil
                blocks = []
                blocksPath = nil
                backlinks = []
                backlinksError = nil
                unlinkedMentions = []
                unlinkedMentionsError = nil
                unlinkedMentionsLoading = false
                notePaneMode = .document
                clearGraph()
                return
            }
            // The deleted note may have been one of the notes pointing at the one on screen, so that
            // panel is re-read instead of keeping a row that cannot open.
            if let open = selected {
                await refreshBacklinks(open)
                await refreshUnlinkedMentions(open)
            }
        }
    }

    // MARK: - Searching

    /// The engine's matches for the current search, or `nil` while the list shows the whole vault.
    @Published private(set) var searchResults: [NoteSummary]?

    /// Why the search found nothing although it ran, if it failed at all.
    @Published private(set) var searchError: String?

    /// Increases with every search, so an answer for an older query is dropped.
    private var searchGeneration = 0

    /// The latest global-search results, kept separate from the quick-switcher note list.
    @Published private(set) var globalSearchResults: [GlobalSearchHit] = []

    /// Warnings returned with the latest global-search answer.
    @Published private(set) var globalSearchWarnings: [String] = []

    /// Why the latest global-search query failed, if it failed.
    @Published private(set) var globalSearchError: String?

    /// Whether the current global-search query is waiting for its engine answer.
    @Published private(set) var globalSearchBusy = false

    /// Increases with every query or vault change, so an older global-search answer is dropped.
    private var globalSearchGeneration = 0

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

    /// Replaces the global-search result set without changing the note-list search or selection.
    func globalSearch(_ text: String) async {
        globalSearchGeneration += 1
        let mine = globalSearchGeneration
        let query = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isOpen, !query.isEmpty else {
            globalSearchResults = []
            globalSearchWarnings = []
            globalSearchError = nil
            globalSearchBusy = false
            return
        }

        globalSearchBusy = true
        let answer = await engine.globalSearch(query)
        guard mine == globalSearchGeneration else { return }
        globalSearchBusy = false
        switch answer {
        case let .failure(message):
            globalSearchResults = []
            globalSearchWarnings = []
            globalSearchError = message
        case let .value(result):
            globalSearchResults = result.results
            globalSearchWarnings = result.warnings
            globalSearchError = nil
        }
    }

    /// Invalidates pending work and clears results when the active vault changes or closes.
    private func clearGlobalSearch() {
        globalSearchGeneration += 1
        globalSearchResults = []
        globalSearchWarnings = []
        globalSearchError = nil
        globalSearchBusy = false
    }

    /// Shows only starred notes, or restores the current search or full vault listing.
    func toggleStarredFilter() {
        guard isOpen else { return }
        starredOnly.toggle()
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

    private func workspaceFile(createParent: Bool) throws -> URL {
        guard !vaultPath.isEmpty else { throw OnyxEngineError("No vault is open.") }
        let manager = FileManager.default
        let directory = URL(fileURLWithPath: vaultPath, isDirectory: true)
            .appendingPathComponent(".onyx", isDirectory: true)
        if manager.fileExists(atPath: directory.path) {
            let attributes = try manager.attributesOfItem(atPath: directory.path)
            guard attributes[.type] as? FileAttributeType == .typeDirectory else {
                throw OnyxEngineError("The workspace directory is not a regular directory.")
            }
        } else if createParent {
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
        }

        let file = directory.appendingPathComponent("workspace.json")
        if manager.fileExists(atPath: file.path) {
            let attributes = try manager.attributesOfItem(atPath: file.path)
            guard attributes[.type] as? FileAttributeType == .typeRegular,
                  (attributes[.size] as? NSNumber)?.intValue ?? 0 <= 64 * 1024
            else { throw OnyxEngineError("The workspace path is not a small regular file.") }
        }
        return file
    }

    private func fileExistsOrSymbolicLink(_ url: URL) -> Bool {
        if FileManager.default.fileExists(atPath: url.path) { return true }
        return (try? url.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) == true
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

    /// Re-reads the notes whose prose mentions `target`, without changing the backlink result.
    private func refreshUnlinkedMentions(_ target: NoteSummary) async {
        unlinkedMentionsGeneration += 1
        let mine = unlinkedMentionsGeneration
        unlinkedMentionsLoading = true
        unlinkedMentionsError = nil
        let answer = await engine.unlinkedMentions(target.title)
        guard mine == unlinkedMentionsGeneration, selected?.path == target.path else { return }
        switch answer {
        case let .failure(message):
            unlinkedMentionsError = message
        case let .value(listed):
            unlinkedMentions = listed
        }
        unlinkedMentionsLoading = false
    }

    /// Forgets the pane's selection and everything that belonged to the note it showed.
    private func resetPane() {
        unlinkedMentionsGeneration += 1
        selected = nil
        note = nil
        treeEntries = []
        blocks = []
        blocksPath = nil
        backlinks = []
        backlinksError = nil
        unlinkedMentions = []
        unlinkedMentionsError = nil
        unlinkedMentionsLoading = false
        clearSlashCommandState()
        notePaneMode = .document
        clearGraph()
    }

    // MARK: - Generations

    /// Leaves edit mode and forgets the draft; only a save or a cancel reaches here.
    private func clearEdit(deletePendingAudio: Bool = true) {
        if deletePendingAudio {
            cancelAudioRecording()
        } else {
            audioGeneration += 1
            audioRecorder = nil
            audioRecordingPath = nil
            audioRecording = false
            audioRecordingBusy = false
            pendingAudioPaths = []
        }
        editing = false
        noteBodyMode = .read
        editedNote = nil
        draft = ""
        draftSelection = NSRange(location: 0, length: 0)
        seededDraft = ""
        clearSlashCommandState()
        saveError = nil
    }

    private func clearSlashCommandState() {
        slashCommandContext = nil
        slashCommandSelection = 0
        currentSlashCommandKey = nil
        dismissedSlashCommandKey = nil
    }

    /// Drops per-vault template data and invalidates template requests still in flight.
    private func clearTemplateState() {
        templatesGeneration += 1
        templateConfiguration = .defaults
        templatePaths = []
        templateError = nil
        templateLoading = false
        templateSaving = false
    }

    /// Drops per-vault Daily Notes data and invalidates reads or writes still in flight.
    private func clearDailyNotesState() {
        dailyNotesGeneration += 1
        dailyNoteGeneration += 1
        dailyNotesConfiguration = .defaults
        dailyNotesTemplatePaths = []
        dailyNotesLoading = false
        dailyNotesSaving = false
        dailyNoteBusy = false
        dailyNotesError = nil
    }

    /// Starts one query and returns its generation, so its answer can be recognised as current.
    private func begin() -> Int {
        generation += 1
        busy = true
        error = nil
        return generation
    }

    private func isCurrent(_ mine: Int) -> Bool { mine == generation }

    private func isCurrentDailyNote(_ mine: Int, query: Int, vault: String) -> Bool {
        mine == dailyNoteGeneration && isCurrent(query) && isOpen && vaultPath == vault
    }

    private func end(_ mine: Int) {
        if isCurrent(mine) { busy = false }
    }
}
