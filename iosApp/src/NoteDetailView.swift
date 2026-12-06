import SwiftUI

/// One note: its fields, its body drawn from `parseMarkdown`, its link targets and its backlinks.
struct NoteDetailView: View {
    @ObservedObject var model: OnyxModel

    /// The note this screen was pushed with.
    let note: NoteSummary

    /// Pushes another note of the vault, from a wikilink, a link row or a backlink.
    let open: (NoteSummary) -> Void

    /// The shown note, when it is the one this screen is for.
    private var shown: NoteDocument? {
        guard let document = model.note, document.path == note.path else { return nil }
        return document
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let shown {
                    content(shown)
                } else if let message = model.error {
                    ErrorBanner(text: message)
                } else {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text("Loading \(note.title)\u{2026}")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .navigationTitle(note.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("Edit body") { model.startEdit() }
                    .disabled(shown == nil || model.busy)
            }
        }
        .task(id: note.path) { await model.select(note) }
    }

    // MARK: - The note

    @ViewBuilder
    private func content(_ document: NoteDocument) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(document.title)
                .font(.largeTitle)
                .fontWeight(.bold)
                .textSelection(.enabled)
            Text([document.kind, document.path].filter { !$0.isEmpty }.joined(separator: " \u{00B7} "))
                .font(.subheadline)
                .foregroundStyle(.secondary)
            if !document.tags.isEmpty {
                Text(document.tags.map { "#\($0)" }.joined(separator: " "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }

        Divider()

        if document.hasBody {
            MarkdownBodyView(
                blocks: document.blocks,
                isResolved: { model.resolve($0) != nil },
                open: { target in
                    if let resolved = model.resolve(target) { open(resolved) }
                })
        } else {
            Text("This note has no body.")
                .font(.body)
                .foregroundStyle(.secondary)
        }

        Divider()
        links(document)
        Divider()
        backlinks
    }

    // MARK: - Links

    @ViewBuilder
    private func links(_ document: NoteDocument) -> some View {
        Text("Links").font(.headline)
        if document.links.isEmpty {
            Text("This note links nowhere.")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(Array(document.links.enumerated()), id: \.offset) { entry in
                    if let target = model.resolve(entry.element) {
                        Button {
                            open(target)
                        } label: {
                            Text(entry.element).font(.callout)
                        }
                        .buttonStyle(.borderless)
                    } else {
                        // The desktop pane prints the same thing, and neither navigates.
                        Text("\u{2192} \(entry.element) (no such note)")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    // MARK: - Backlinks

    @ViewBuilder
    private var backlinks: some View {
        Text("Backlinks").font(.headline)
        if let message = model.backlinksError {
            Text("Backlinks are unavailable: \(message)")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else if model.busy && model.backlinks.isEmpty {
            Text("Looking for notes that link here\u{2026}")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else if model.backlinks.isEmpty {
            Text("No notes link to this one.")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(model.backlinks) { backlink in
                    Button {
                        open(backlink.source)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(backlink.source.title)
                                .font(.body)
                                .lineLimit(1)
                            Text("\(backlink.source.kind) \u{00B7} \(backlink.predicate)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    Divider()
                }
            }
        }
    }
}
