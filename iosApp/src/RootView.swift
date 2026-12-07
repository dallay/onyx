import SwiftUI

/// The window the app opens: the vault bar, the notes of the vault, and the note that is selected.
///
/// The whole view layer is SwiftUI. Kotlin owns the queries (`OnyxClient`), the document model
/// (`parseMarkdown`) and the body trimming (`noteBody`); this file only presents what they answer.
struct RootView: View {
    @ObservedObject var model: OnyxModel

    /// The navigation stack, so a wikilink, a link row or a backlink can push a note of its own.
    @State private var path: [NoteSummary] = []

    var body: some View {
        NavigationStack(path: $path) {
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
                Divider()
                notes
            }
            .navigationTitle("Onyx")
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
            await model.openIfNeeded()
            // A plain launch opens the notes list; see `GraphScreenshotRoute` for the one argument
            // that opens a note's graph instead, so the drawing can be captured without touches.
            await GraphScreenshotRoute.show(in: model, path: $path)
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

    @ViewBuilder
    private var notes: some View {
        if !model.isOpen {
            PlaceholderText("Open a vault to list its notes.")
        } else if model.notes.isEmpty {
            PlaceholderText("This vault has no notes.")
        } else {
            List(model.notes) { note in
                NavigationLink(value: note) {
                    NoteRow(note: note, selected: model.selected?.path == note.path)
                }
                .listRowBackground(
                    model.selected?.path == note.path
                        ? Color.accentColor.opacity(0.12)
                        : Color(.systemBackground))
            }
            .listStyle(.plain)
        }
    }
}

/// The vault the app has open: its path and the one action that re-opens it.
private struct VaultBar: View {
    @ObservedObject var model: OnyxModel

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .center) {
                Text("Vault")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Spacer(minLength: 8)
                Button {
                    Task { await model.openVault() }
                } label: {
                    Label("Reopen", systemImage: "arrow.clockwise")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(model.busy || model.editing)
            }
            Text(model.vaultPath.isEmpty ? "No vault is open." : model.vaultPath)
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(model.vaultPath.isEmpty ? .secondary : .primary)
                .lineLimit(2)
                .truncationMode(.middle)
                .textSelection(.enabled)
            if model.isOpen {
                Text("\(model.notes.count) notes")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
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
