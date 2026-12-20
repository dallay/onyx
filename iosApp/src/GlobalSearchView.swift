import QuickLook
import SwiftUI
import KotlinModules

struct GlobalSearchView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: OnyxModel

    @State private var query = ""
    @State private var quickLookURL: URL?
    @State private var attachmentError: String?

    var body: some View {
        NavigationStack {
            List {
                if model.globalSearchBusy {
                    ProgressView("Searching the vault…")
                }
                if let error = model.globalSearchError {
                    Text(error)
                        .foregroundStyle(.red)
                }
                if let attachmentError {
                    Text(attachmentError)
                        .foregroundStyle(.red)
                }
                ForEach(model.globalSearchWarnings, id: \.self) { warning in
                    Text(warning)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text("Search note titles, paths and Markdown text. Try file:, path:, tag: or line:")
                        .foregroundStyle(.secondary)
                } else if model.globalSearchResults.isEmpty && !model.globalSearchBusy {
                    Text("No matches for “\(query)”")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(model.globalSearchResults, id: \.path) { result in
                        Button {
                            open(result)
                        } label: {
                            GlobalSearchResultRow(result: result)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(accessibilityLabel(for: result))
                    }
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always))
            .navigationTitle("Search")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task(id: query) {
                await model.globalSearch(query)
            }
            .quickLookPreview($quickLookURL)
        }
    }

    private func open(_ result: GlobalSearchHit) {
        attachmentError = nil
        if result.type == "note" {
            guard let note = model.notes.first(where: { $0.path == result.path }) else {
                attachmentError = "This note is no longer available in the vault."
                return
            }
            Task {
                await model.select(note)
                dismiss()
            }
            return
        }

        guard result.type == "attachment" else {
            attachmentError = "This result type cannot be opened."
            return
        }
        let vaultRoot = URL(fileURLWithPath: model.vaultPath, isDirectory: true)
        guard let url = IOSVaultMediaURL.resolve(vaultRoot: vaultRoot, relativePath: result.path) else {
            attachmentError = "This file is no longer available inside the vault."
            return
        }
        quickLookURL = url
    }

    private func accessibilityLabel(for result: GlobalSearchHit) -> String {
        "\(result.type == "note" ? "Open note" : "Preview attachment") \(result.title), \(result.path)"
    }
}

private struct GlobalSearchResultRow: View {
    let result: GlobalSearchHit

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(result.title)
                .font(.body.weight(.medium))
                .foregroundStyle(.primary)
            Text(result.path)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            ForEach(result.snippets, id: \.line) { snippet in
                Text("\(snippet.line): \(snippet.text)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}