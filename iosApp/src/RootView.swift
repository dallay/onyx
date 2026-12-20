import SwiftUI

/// The window the app opens: the launcher while no vault is open, and otherwise the vault bar, the
/// notes of the vault and the note that is selected.
///
/// The whole view layer is SwiftUI. Kotlin owns the queries (`OnyxClient`), the document model
/// (`parseMarkdown`), the body trimming (`noteBody`) and the launcher's recent-vaults rules
/// (`androidx`-free `sharedLogic`); this file only presents what they answer.
///
/// **One source of truth.** The pushed screen follows `OnyxModel.selected` instead of being decided
/// here: a created note opens because the model selects it, a deleted one closes because the model
/// clears the selection, and a renamed one stays open because the model selects the note at the path
/// it moved to. Back pops the stack, so the model's selection is cleared to match.
struct RootView: View {
    @ObservedObject var model: OnyxModel

    /// The pushed notes, outermost first. One note at a time: pushing another replaces the stack, so
    /// the path is always what the model's selection says it is.
    @State private var path: [NoteSummary] = []

    /// The search field's text, which is the engine query it produces.
    @State private var query = ""

    /// Whether the Daily Notes settings form is presented.
    @State private var dailyNotesSettingsPresented = false
    @State private var zkPrefixerSettingsPresented = false
    @State private var globalSearchPresented = false

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if model.isOpen {
                    notesScreen
                } else {
                    LauncherView(model: model)
                        .navigationTitle("")
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: NoteSummary.self) { note in
                NoteDetailView(model: model, note: note) { target in
                    path.append(target)
                }
            }
        }
        .sheet(isPresented: editorPresented) {
            NoteEditorView(model: model)
        }
        .task {
            model.prepareLauncher()
            // A plain launch opens the launcher. `GraphScreenshotRoute` is the one developer entry
            // point that opens a vault (and a note) from a launch argument, so the pictures in
            // `design/` can be taken without a way to inject touches.
            await GraphScreenshotRoute.show(in: model, path: $path)
        }
        .onChange(of: model.selected) { _, selection in
            syncPath(with: selection)
        }
        .onChange(of: path) { _, stack in
            // Back leaves the note: the pane shows the selection, so it goes with the stack.
            if stack.isEmpty, model.selected != nil { model.clearSelection() }
        }
        .onChange(of: model.isOpen) { _, open in
            if !open { path = [] }
        }
    }

    /// The editor sheet follows `model.editing`; a dismissal with no unsaved text is a cancel.
    private var editorPresented: Binding<Bool> {
        Binding(
            get: { model.editing },
            set: { presented in
                if !presented { model.cancelEdit() }
            })
    }

    /// The create and rename forms, as the one sheet the notes screen presents.
    ///
    /// They are one sheet rather than two because a phone can only show one at a time, and the model
    /// already refuses to open one while the other is up. The sheet's identity is the note being
    /// renamed, so a rename of another note is a new presentation instead of a stale title.
    private enum NoteForm: Identifiable {
        case create
        case rename(NoteSummary)
        case dailyNotes
        case zkPrefixer
        case globalSearch

        var id: String {
            switch self {
            case .create: return "create"
            case .rename(let note): return "rename:\(note.path)"
            case .dailyNotes: return "daily-notes"
            case .zkPrefixer: return "zk-prefixer"
            case .globalSearch: return "global-search"
            }
        }
    }

    private var form: Binding<NoteForm?> {
        Binding(
            get: {
                if dailyNotesSettingsPresented { return .dailyNotes }
                if zkPrefixerSettingsPresented { return .zkPrefixer }
                if globalSearchPresented { return .globalSearch }
                if model.creating { return .create }
                if let target = model.renameTarget { return .rename(target) }
                return nil
            },
            set: { presented in
                guard presented == nil else { return }
                dailyNotesSettingsPresented = false
                zkPrefixerSettingsPresented = false
                globalSearchPresented = false
                if model.creating { model.cancelCreate() }
                if model.renameTarget != nil { model.cancelRename() }
            })
    }

    /// Makes the pushed stack agree with the note the model has selected.
    private func syncPath(with selection: NoteSummary?) {
        guard model.isOpen else {
            if !path.isEmpty { path = [] }
            return
        }
        guard let selection else {
            if !path.isEmpty { path = [] }
            return
        }
        if path.last?.path != selection.path { path = [selection] }
    }

    // MARK: - The vault

    private var notesScreen: some View {
        VStack(spacing: 0) {
            VaultBar(model: model)
            if model.busy {
                ProgressView()
                    .progressViewStyle(.linear)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 4)
            }
            if let message = model.error {
                ErrorBanner(text: message)
            }
            if let notice = model.renameNotice {
                QuietNotice(text: notice) { model.dismissRenameNotice() }
            }
            if let notice = model.workspaceNotice {
                QuietNotice(text: notice) { model.dismissWorkspaceNotice() }
            }
            Divider()
            notes
        }
        .navigationTitle(model.vaultName)
        .searchable(
            text: $query,
            placement: .navigationBarDrawer(displayMode: .always),
            prompt: "Search notes")
        .task(id: query) { await search(query) }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Menu {
                    Button {
                        Task { await model.openDailyNote() }
                    } label: {
                        Label("Open today's note", systemImage: "calendar")
                    }
                    .disabled(model.editing || model.dailyNoteBusy)
                    Button {
                        dailyNotesSettingsPresented = true
                    } label: {
                        Label("Daily Notes settings", systemImage: "calendar.badge.gearshape")
                    }
                    Button {
                        Task { await model.openZettel() }
                    } label: {
                        Label("New Zettelkasten note", systemImage: "number")
                    }
                    .disabled(model.busy || model.editing)
                    Button {
                        zkPrefixerSettingsPresented = true
                    } label: {
                        Label("ZK Prefixer settings", systemImage: "number.circle")
                    }
                    Divider()
                    Button {
                        model.saveWorkspace(navigationPath: path)
                    } label: {
                        Label("Save workspace", systemImage: "square.and.arrow.down")
                    }
                    .disabled(model.busy || model.editing)
                    Button {
                        Task {
                            if let restored = await model.restoreWorkspace() { path = restored }
                        }
                    } label: {
                        Label("Restore workspace", systemImage: "arrow.uturn.backward")
                    }
                    .disabled(model.busy || model.editing)
                    Divider()
                    Button {
                        Task { await model.reopenVault() }
                    } label: {
                        Label("Reopen vault", systemImage: "arrow.clockwise")
                    }
                    Button {
                        Task { await model.closeVault() }
                    } label: {
                        Label("Close vault", systemImage: "xmark.circle")
                    }
                } label: {
                    Label("Vault actions", systemImage: "ellipsis.circle")
                }
                .disabled(model.editing)
            }
            ToolbarItem(placement: .primaryAction) {
                Button {
                    model.beginCreate()
                } label: {
                    Label("New note", systemImage: "square.and.pencil")
                }
                .disabled(model.editing)
            }
            ToolbarItem(placement: .primaryAction) {
                Button {
                    Task { await model.openRandomNote() }
                } label: {
                    Label("Open random note", systemImage: "shuffle")
                }
                .disabled(model.notes.isEmpty || model.editing)
            }
            ToolbarItem(placement: .primaryAction) {
                Button {
                    globalSearchPresented = true
                } label: {
                    Label("Search vault", systemImage: "magnifyingglass")
                }
                .disabled(model.editing)
            }
        }
        .sheet(item: form) { presented in
            switch presented {
            case .create:
                NewNoteView(model: model)
            case .rename(let note):
                RenameNoteView(model: model, note: note)
            case .dailyNotes:
                DailyNotesSettingsView(model: model)
            case .zkPrefixer:
                ZkPrefixerSettingsView(model: model)
            case .globalSearch:
                GlobalSearchView(model: model)
            }
        }
    }

    /// The search asks the engine once the typing pauses, so a word is one request rather than one
    /// per character; a keystroke cancels the query it supersedes by cancelling this task.
    private func search(_ text: String) async {
        if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            try? await Task.sleep(nanoseconds: 140_000_000)
            if Task.isCancelled { return }
        }
        await model.search(text)
    }

    @ViewBuilder
    private var notes: some View {
        let rows = model.searchResults ?? model.notes
        if model.searchResults == nil && model.notes.isEmpty {
            PlaceholderText("This vault has no notes.")
        } else if let message = model.searchError {
            PlaceholderText("The search failed: \(message)")
        } else if rows.isEmpty {
            PlaceholderText("No note matches that search.")
        } else {
            List(rows) { note in
                NavigationLink(value: note) {
                    NoteRow(note: note, selected: model.selected?.path == note.path)
                }
                .listRowBackground(
                    model.selected?.path == note.path
                        ? Color.accentColor.opacity(0.12)
                        : Color(.systemBackground))
                // Delete and rename are a swipe away, and nothing asks before a delete: a note goes
                // to the vault's trash, where it can be taken back, rather than being destroyed.
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    Button(role: .destructive) {
                        Task { await model.delete(note) }
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                    Button {
                        model.beginRename(note)
                    } label: {
                        Label("Rename", systemImage: "pencil")
                    }
                }
                .contextMenu {
                    Button {
                        model.beginRename(note)
                    } label: {
                        Label("Rename…", systemImage: "pencil")
                    }
                    Button(role: .destructive) {
                        Task { await model.delete(note) }
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                }
            }
            .listStyle(.plain)
        }
    }
}

/// The vault the app has open: its path and how many notes it holds.
private struct VaultBar: View {
    @ObservedObject var model: OnyxModel

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(model.vaultPath)
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.middle)
                .textSelection(.enabled)
            Text("\(model.notes.count) notes")
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(Color(.secondarySystemBackground))
    }
}

/// One row of the note list: the title, then the kind and the path, with the selection visible.
private struct NoteRow: View {
    let note: NoteSummary
    let selected: Bool

    var body: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(note.title)
                    .font(.body)
                    .fontWeight(selected ? .semibold : .regular)
                    .lineLimit(1)
                Text("\(note.kind) \u{00B7} \(note.path)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
            if selected {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(.tint)
            }
        }
        .padding(.vertical, 2)
    }
}

/// A failure, as text: the engine's own message, never a blank or a crash.
struct ErrorBanner: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.callout)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Color.red.opacity(0.12))
            .foregroundStyle(Color.red)
    }
}

/// One quiet line about what just happened — a rename's rewritten-links count — with its dismiss.
///
/// It is a strip rather than a dialog on purpose: the rename already happened and the vault already
/// agrees with it, so the count is information, not a decision to make.
struct QuietNotice: View {
    let text: String
    let dismiss: () -> Void

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(text)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            Button(action: dismiss) {
                Image(systemName: "xmark")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(Color(.secondarySystemBackground))
    }
}

/// The one line a pane shows when it has nothing to list.
struct PlaceholderText: View {
    let text: String

    init(_ text: String) {
        self.text = text
    }

    var body: some View {
        Text(text)
            .font(.callout)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(20)
    }
}
