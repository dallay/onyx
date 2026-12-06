import SwiftUI

/// Edits the body of the selected note, and only the body.
///
/// The draft was seeded from `noteBody`, so the frontmatter is never on screen and never sent.
/// `Save` sends it through the engine and shows the note the engine answers; `Cancel` sends
/// nothing. A rejected save keeps the draft and the editor exactly where they were and puts the
/// engine's own message above the text, so a draft is never lost silently.
struct NoteEditorView: View {
    @ObservedObject var model: OnyxModel

    @State private var confirmingDiscard = false

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 10) {
                Text(
                    "Editing the body of \(model.editedTitle). The frontmatter stays as it is and "
                        + "is not editable here."
                )
                .font(.caption)
                .foregroundStyle(.secondary)

                if let message = model.saveError {
                    ErrorBanner(text: message)
                }

                TextEditor(text: $model.draft)
                    .font(.system(.body, design: .monospaced))
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .scrollContentBackground(.hidden)
                    .padding(8)
                    .background(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(Color(.systemGray4)))
            }
            .padding(16)
            .navigationTitle("Body")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        if model.hasUnsavedDraft {
                            confirmingDiscard = true
                        } else {
                            model.cancelEdit()
                        }
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        Task { await model.save() }
                    }
                    .disabled(model.busy)
                }
            }
            .confirmationDialog(
                "Discard the unsaved body?",
                isPresented: $confirmingDiscard,
                titleVisibility: .visible
            ) {
                Button("Discard and close", role: .destructive) { model.cancelEdit() }
                Button("Keep editing", role: .cancel) {}
            } message: {
                Text("The body has not been saved yet. Closing loses what you typed.")
            }
        }
        .interactiveDismissDisabled(model.hasUnsavedDraft)
    }
}
