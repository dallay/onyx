import SwiftUI
import KotlinModules

/// Edits the body of the selected note, and only the body.
///
/// The draft was seeded from `noteBody`, so the frontmatter is never on screen and never sent.
/// `Save` sends it through the engine and shows the note the engine answers; `Cancel` sends
/// nothing. A rejected save keeps the draft and the editor exactly where they were and puts the
/// engine's own message above the text, so a draft is never lost silently.
struct NoteEditorView: View {
    @ObservedObject var model: OnyxModel

    @State private var confirmingDiscard = false
    @State private var showingTemplates = false
    @State private var editorFocused = false
    @State private var livePreview = true

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 10) {
                Text(
                    "Editing the body of \(model.editedTitle). The frontmatter stays as it is and "
                        + "is not editable here."
                )
                .font(.caption)
                .foregroundStyle(.secondary)

                Picker("Editor mode", selection: $livePreview) {
                    Text("Live Preview").tag(true)
                    Text("Source").tag(false)
                }
                .pickerStyle(.segmented)

                if let message = model.saveError {
                    ErrorBanner(text: message)
                }
                if let message = model.audioRecordingError {
                    ErrorBanner(text: message)
                }

                if model.slashCommandContext != nil {
                    slashCommandMenu
                }

                SelectableTextEditor(
                    text: $model.draft,
                    selectedRange: $model.draftSelection,
                    isFocused: $editorFocused,
                    isLivePreview: livePreview,
                    isSlashMenuOpen: model.slashCommandContext != nil,
                    onCommand: handleSlashKey)
                    .frame(maxWidth: .infinity, minHeight: 200, maxHeight: .infinity)
                    .background(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(Color(.systemGray4)))

                HStack {
                    Text(EditorPosition.label(in: model.draft, selection: model.draftSelection))
                    Spacer(minLength: 8)
                    Text(wordCountLabel)
                        .accessibilityLabel(wordCountLabel)
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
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
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        showingTemplates = true
                    } label: {
                        Label("Templates", systemImage: "doc.text.badge.plus")
                    }
                    .disabled(
                        model.busy || model.templateLoading || model.templateSaving
                            || model.templateReading)
                }
                ToolbarItem(placement: .automatic) {
                    Button {
                        Task {
                            if model.audioRecording {
                                await model.stopAudioRecording()
                            } else {
                                await model.startAudioRecording()
                            }
                        }
                    } label: {
                        Label(
                            model.audioRecording ? "Stop recording" : "Record audio",
                            systemImage: model.audioRecording ? "stop.circle.fill" : "waveform")
                    }
                    .disabled(model.busy || model.audioRecordingBusy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        Task { await model.save() }
                    }
                    .disabled(model.busy || model.audioRecording || model.audioRecordingBusy)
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
            .sheet(isPresented: $showingTemplates, onDismiss: { editorFocused = true }) {
                TemplatePickerView(model: model)
            }
            .onChange(of: model.draft) { _, _ in model.updateSlashCommandContext() }
            .onChange(of: model.draftSelection) { _, _ in model.updateSlashCommandContext() }
        }
        .interactiveDismissDisabled(model.hasUnsavedDraft || model.audioRecording || model.audioRecordingBusy)
    }

    private var slashCommandMenu: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Commands")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button("Close") { model.dismissSlashCommand() }
                    .font(.caption)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)

            if model.slashCommandResults.isEmpty {
                Text("No matching commands.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .padding(12)
            } else {
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(Array(model.slashCommandResults.enumerated()), id: \.element) { entry in
                            Button {
                                runSlashCommand(entry.element)
                            } label: {
                                HStack {
                                    Text(MarkdownKt.markdownSlashCommandTitle(id: entry.element) ?? entry.element)
                                        .lineLimit(1)
                                    Spacer(minLength: 8)
                                }
                                .padding(.horizontal, 12)
                                .padding(.vertical, 9)
                                .frame(maxWidth: .infinity)
                                .background(
                                    entry.offset == model.slashCommandSelection
                                        ? Color.accentColor.opacity(0.16)
                                        : Color.clear,
                                    in: RoundedRectangle(cornerRadius: 6))
                            }
                            .buttonStyle(.plain)
                            .disabled(model.busy)
                        }
                    }
                }
                .frame(maxHeight: 200)
            }
        }
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))
        .accessibilityLabel("Slash commands")
    }

    private func runSlashCommand(_ commandId: String) {
        if model.runSlashCommand(commandId) { showingTemplates = true }
        editorFocused = model.editing
    }

    private func handleSlashKey(_ key: String) -> Bool {
        guard model.slashCommandContext != nil else { return false }
        switch key {
        case "up":
            model.moveSlashCommandSelection(-1)
            return true
        case "down":
            model.moveSlashCommandSelection(1)
            return true
        case "escape":
            model.dismissSlashCommand()
            return true
        case "enter":
            guard model.slashCommandResults.indices.contains(model.slashCommandSelection) else { return false }
            runSlashCommand(model.slashCommandResults[model.slashCommandSelection])
            return true
        default:
            return false
        }
    }

    private var wordCountLabel: String {
        let count = WordCount.count(in: model.draft)
        return "\(count) \(count == 1 ? "word" : "words")"
    }
}

enum EditorPosition {
    static func label(in text: String, selection: NSRange) -> String {
        let source = text as NSString
        let activeEnd = selection.location.addingReportingOverflow(selection.length)
        let offset = activeEnd.overflow
            ? (selection.length >= 0 ? source.length : 0)
            : min(max(activeEnd.partialValue, 0), source.length)

        var line = 1
        var column = 1
        for index in 0..<offset {
            if source.character(at: index) == 10 {
                line += 1
                column = 1
            } else {
                column += 1
            }
        }
        return "Ln \(line), Col \(column)"
    }
}
