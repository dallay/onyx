import SwiftUI

/// The create-note form: a title, a type, and optional tags.
///
/// The form holds only the text the person is typing. Everything done with it — refusing a blank
/// title, sending the request, opening the note and closing the form — is `OnyxModel.createNote`,
/// so the screen cannot create a note in a way the model does not own. A failure keeps the form on
/// screen with the engine's own message under the fields, so a title is never retyped because the
/// engine said no.
///
/// The type starts on the kind this vault uses most (`OnyxModel.suggestedType`), which is what makes
/// the field worth pre-filling: most vaults have one kind they write all day.
struct NewNoteView: View {
    @ObservedObject var model: OnyxModel

    @State private var title = ""
    @State private var type = ""
    @State private var tags = ""
    @FocusState private var titleFocused: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Title", text: $title)
                        .focused($titleFocused)
                        .submitLabel(.done)
                    TextField("Type", text: $type)
                    TextField("Tags (optional, separated by commas)", text: $tags)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                } footer: {
                    Text("The note is written into the vault and opened.")
                }
                if let message = model.createError {
                    Section {
                        Text(message)
                            .font(.callout)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("New note")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancelCreate() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.createBusy ? "Creating\u{2026}" : "Create") {
                        Task {
                            await model.createNote(
                                title: title,
                                type: type,
                                tags: Self.parseTags(tags))
                        }
                    }
                    .disabled(model.createBusy || title.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            // The type is seeded once, from the vault as it is now; a create that failed leaves the
            // title and the tags exactly as they were.
            .onAppear {
                if type.isEmpty { type = model.suggestedType }
                titleFocused = true
            }
        }
        .interactiveDismissDisabled(model.createBusy)
    }

    /// The one tags field, split the way people already type tags in a vault.
    private static func parseTags(_ text: String) -> [String] {
        text.split(whereSeparator: { $0 == "," || $0 == " " || $0 == "\t" })
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
    }
}

/// The rename form: one field, seeded with the title the note has now.
///
/// Renaming names the file after the new title, updates the `title` key if the note has one, and
/// rewrites every note that linked here. A failure keeps the form on screen with the engine's own
/// message, so the title is not retyped because the engine said no.
struct RenameNoteView: View {
    @ObservedObject var model: OnyxModel

    /// The note this form renames, as it was when the form opened.
    let note: NoteSummary

    @State private var title: String
    @FocusState private var titleFocused: Bool

    init(model: OnyxModel, note: NoteSummary) {
        self.model = model
        self.note = note
        _title = State(initialValue: note.title)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Title", text: $title)
                        .focused($titleFocused)
                        .submitLabel(.done)
                        .onSubmit { submit() }
                } footer: {
                    Text(
                        "The file is renamed after the title, and every note that links here is "
                            + "rewritten to follow it."
                    )
                }
                if let message = model.renameError {
                    Section {
                        Text(message)
                            .font(.callout)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Rename note")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancelRename() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.renameBusy ? "Renaming\u{2026}" : "Rename", action: submit)
                        .disabled(
                            model.renameBusy
                                || title.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear { titleFocused = true }
        }
        .interactiveDismissDisabled(model.renameBusy)
    }

    private func submit() {
        guard !model.renameBusy else { return }
        Task { await model.renameNote(title: title) }
    }
}
