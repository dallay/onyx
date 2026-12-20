import SwiftUI
import KotlinModules

/// One note: its fields, its body drawn from the blocks `parseMarkdown` produced, its link targets,
/// its backlinks and its unlinked mentions.
///
/// Nothing here parses: the blocks arrive from `OnyxModel`, which builds them on the engine's queue,
/// so opening a long note never puts its parse on the main actor.
struct NoteDetailView: View {
    @ObservedObject var model: OnyxModel
    @State private var outlinePresented = false
    @State private var outlineEditMode: EditMode = .inactive
    @State private var presentingSlides = false
    @State private var confirmingDiscard = false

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
        VStack(spacing: 0) {
            paneSwitch
            if let notice = model.renameNotice {
                QuietNotice(text: notice) { model.dismissRenameNotice() }
            }
            Divider()
            if model.notePaneMode == .graph {
                GraphPane(model: model, note: note, open: open)
            } else {
                document
            }
        }
        .navigationTitle(note.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                if model.notePaneMode == .document, model.editing {
                    Button("Cancel", action: requestReadMode)
                        .disabled(model.busy || model.audioRecordingBusy)
                }
            }
            ToolbarItem(placement: .confirmationAction) {
                if model.notePaneMode == .document, model.editing {
                    Button("Save") {
                        Task { await model.save() }
                    }
                    .disabled(model.busy || model.audioRecording || model.audioRecordingBusy)
                }
            }
            ToolbarItem(placement: .primaryAction) {
                if model.notePaneMode == .document, !model.outlineHeadings.isEmpty {
                    Button {
                        outlineEditMode = .inactive
                        outlinePresented = true
                    } label: {
                        Label("Outline", systemImage: "list.bullet.indent")
                    }
                    .disabled(shown == nil || model.busy || model.editing)
                }
            }
            ToolbarItem(placement: .primaryAction) {
                if model.notePaneMode == .document, !model.slideDeck.isEmpty {
                    Button {
                        presentingSlides = true
                    } label: {
                        Label("Present", systemImage: "play.rectangle")
                    }
                    .disabled(shown == nil || model.busy || model.editing)
                }
            }
            ToolbarItem(placement: .primaryAction) {
                // Rename and delete are the note's own lifecycle, so they are on the note: the
                // list offers the same two a swipe away, for a note that is not open.
                Menu {
                    Button {
                        Task { await model.toggleStarred() }
                    } label: {
                        Label(
                            shown?.starred == true ? "Remove star" : "Star note",
                            systemImage: shown?.starred == true ? "star.fill" : "star"
                        )
                    }
                    .disabled(shown == nil || model.busy || model.editing)
                    Button {
                        model.beginRename(note)
                    } label: {
                        Label("Rename\u{2026}", systemImage: "pencil")
                    }
                    Button(role: .destructive) {
                        // Nothing asks first: the engine moves the note to the vault's trash, so a
                        // mistake is recoverable by hand.
                        Task { await model.delete(note) }
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                } label: {
                    Label("Note actions", systemImage: "ellipsis.circle")
                }
                .disabled(model.editing)
            }
        }
        .task(id: note.path) { await model.select(note) }
        .sheet(isPresented: $outlinePresented) { outlineSheet }
        .confirmationDialog(
            "Discard unsaved changes?",
            isPresented: $confirmingDiscard,
            titleVisibility: .visible
        ) {
            Button("Discard and read", role: .destructive) { model.cancelEdit() }
            Button("Keep editing", role: .cancel) {}
        } message: {
            Text("The note body or recorded audio has not been saved.")
        }
        .fullScreenCover(isPresented: $presentingSlides) {
            SlidePresentationView(model: model, notePath: note.path, title: note.title, slides: model.slideDeck, open: open)
        }
    }

    /// The pane's own view switch: the note, or the notes around it.
    ///
    /// The desktop puts this in the note pane's header, and the iOS screen puts it in the same place
    /// — above the content, below the navigation bar. It is disabled while the editor holds the pane:
    /// a switch to the graph there would hide Save and Cancel along with the text they act on.
    private var paneSwitch: some View {
        Picker("View", selection: paneMode) {
            Text("Note").tag(NotePaneMode.document)
            Text("Graph").tag(NotePaneMode.graph)
        }
        .pickerStyle(.segmented)
        .disabled(model.editing || model.selected?.path != note.path)
        .accessibilityLabel("Note view")
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    /// The pane mode, as the switch edits it: switching reads the graph, switching back drops it.
    private var paneMode: Binding<NotePaneMode> {
        Binding(
            get: { model.notePaneMode },
            set: { mode in
                switch mode {
                case .document:
                    model.showDocument()
                case .graph:
                    Task { await model.showGraph() }
                }
            })
    }

    /// The note: its fields, its body drawn from the model's parsed blocks, its link targets,
    /// backlinks and unlinked mentions.
    private var document: some View {
        ScrollViewReader { proxy in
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
            .onChange(of: model.outlineJumpRequest) { _, jump in
                guard let jump, jump.path == note.path else { return }
                withAnimation(.easeInOut(duration: 0.25)) {
                    proxy.scrollTo(jump.line, anchor: .top)
                }
            }
            .onAppear {
                guard let jump = model.outlineJumpRequest, jump.path == note.path else { return }
                proxy.scrollTo(jump.line, anchor: .top)
            }
        }
    }

    private var outlineSheet: some View {
        NavigationStack {
            List {
                if model.outlineHeadings.isEmpty {
                    Text("No headings in this note.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(model.outlineHeadings) { heading in
                        Button {
                            model.jumpToHeading(line: heading.line)
                            outlinePresented = false
                        } label: {
                            Text(heading.title)
                                .lineLimit(1)
                                .padding(.leading, CGFloat((heading.level - 1) * 12))
                        }
                        .disabled(outlineEditMode.isEditing || model.busy)
                    }
                    .onMove { source, destination in
                        guard let sourceIndex = source.first,
                              model.outlineHeadings.indices.contains(sourceIndex)
                        else { return }
                        let destinationIndex = sourceIndex < destination
                            ? min(destination - 1, model.outlineHeadings.count - 1)
                            : min(destination, model.outlineHeadings.count - 1)
                        guard model.outlineHeadings.indices.contains(destinationIndex),
                              sourceIndex != destinationIndex
                        else { return }
                        let headings = model.outlineHeadings
                        Task {
                            await model.moveOutlineHeading(
                                fromLine: headings[sourceIndex].line,
                                toLine: headings[destinationIndex].line)
                        }
                    }
                }
            }
            .environment(\.editMode, $outlineEditMode)
            .navigationTitle("Outline")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { EditButton() }
            }
        }
        .presentationDetents([.medium, .large])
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
        NotePropertiesView(model: model, properties: document.properties)
            .disabled(model.editing)
        Divider()

        bodyModePicker
        if model.editing {
            NoteEditorView(model: model)
        } else if document.hasBody {
            // The blocks are the model's, parsed on the engine's queue and published when they
            // answer: this view never parses Markdown, so the main actor is never the parser's
            // thread (see `OnyxModel.parseBody`). Until they arrive the pane keeps the previous
            // note's blocks or says quietly that it is working, instead of showing an empty body.
            if model.blocksPath == document.path && model.blocksBody == document.body {
                MarkdownBodyView(
                    model: model,
                    blocks: model.blocks,
                    chain: [document.path],
                    isResolved: { model.resolve($0) != nil },
                    open: { target in
                        if let resolved = model.resolve(target) { open(resolved) }
                    })
            } else {
                // A written sentence rather than a spinner: the pane has one thing to say while the
                // blocks are built, and an indicator would animate for as long as the parse takes.
                Text("Formatting the note\u{2026}")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        } else {
            Text("This note has no body.")
                .font(.body)
                .foregroundStyle(.secondary)
        }

        Divider()
        links(document)
        Divider()
        backlinks
        Divider()
        unlinkedMentions
    }

    private var bodyModePicker: some View {
        Picker("Body mode", selection: Binding(
            get: { model.noteBodyMode },
            set: { mode in
                if !model.selectNoteBodyMode(mode) { confirmingDiscard = true }
            })) {
            Text("Read").tag(NoteBodyMode.read)
            Text("Live Preview").tag(NoteBodyMode.livePreview)
            Text("Source").tag(NoteBodyMode.source)
        }
        .pickerStyle(.segmented)
        .accessibilityLabel("Markdown body mode")
        .padding(.vertical, 8)
    }

    private func requestReadMode() {
        if !model.selectNoteBodyMode(.read) { confirmingDiscard = true }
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

    // MARK: - Unlinked mentions

    @ViewBuilder
    private var unlinkedMentions: some View {
        Text("Unlinked mentions").font(.headline)
        if let message = model.unlinkedMentionsError {
            Text("Unlinked mentions are unavailable: \(message)")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else if model.unlinkedMentionsLoading && model.unlinkedMentions.isEmpty {
            HStack(spacing: 8) {
                ProgressView()
                Text("Looking for notes that mention this one\u{2026}")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        } else if model.unlinkedMentions.isEmpty {
            Text("No unlinked mentions found.")
                .font(.callout)
                .foregroundStyle(.secondary)
        } else {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(model.unlinkedMentions) { mention in
                    Button {
                        open(mention.source)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(mention.source.title)
                                .font(.body)
                                .lineLimit(1)
                            Text("\(mention.source.kind) \u{00B7} mentions “\(mention.term)”")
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

private struct SlidePresentationView: View {
    @ObservedObject var model: OnyxModel
    @Environment(\.dismiss) private var dismiss
    let notePath: String
    let title: String
    let slides: [String]
    let open: (NoteSummary) -> Void

    @State private var index = 0

    private var slide: String { slides.indices.contains(index) ? slides[index] : "" }
    private var blocks: [NoteBlock] {
        NoteBlock.blocks(from: MarkdownKt.parseMarkdown(source: slide))
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack {
                    Button("Previous") { index = max(0, index - 1) }
                        .disabled(index == 0)
                    Spacer()
                    Text("\(index + 1) / \(slides.count)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("Next") { index = min(slides.count - 1, index + 1) }
                        .disabled(index >= slides.count - 1)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                Divider()
                ScrollView {
                    MarkdownBodyView(
                        model: model,
                        blocks: blocks,
                        chain: [notePath],
                        isResolved: { target in note(for: target) != nil },
                        open: { target in
                            guard let note = note(for: target) else { return }
                            dismiss()
                            open(note)
                        })
                    .padding(28)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func note(for target: String) -> NoteSummary? {
        model.notes.first {
            $0.title.localizedCaseInsensitiveCompare(target) == .orderedSame || $0.path == target
        }
    }
}
