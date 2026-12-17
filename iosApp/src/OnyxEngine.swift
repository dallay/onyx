import Foundation
import KotlinModules

/// The one failure this file reports: a line of text the screen can show.
///
/// The engine never crashes the host (it turns its own panics into `ok: false` lines), so
/// everything that can go wrong here is a message, never a trap.
struct OnyxEngineError: LocalizedError {
    let message: String

    init(_ message: String) {
        self.message = message
    }

    var errorDescription: String? { message }
}

// MARK: - The vault the app ships

/// The notes bundled with the app, copied to Documents on first launch.
///
/// The engine reads real files, so the bundle's copy is only the seed: once it is in
/// Documents the app can open it the same way a desktop host opens a vault directory.
enum BundledVault {
    /// The notes the app ships, mirroring `androidApp/assets/vault`.
    static let noteNames = ["welcome", "kotlin", "cortex"]

    /// Copies the bundled notes into `documents/vault`, or returns the copy already there.
    static func install(into documents: URL) throws -> URL {
        let vault = documents.appendingPathComponent("vault", isDirectory: true)
        let manager = FileManager.default
        if manager.fileExists(atPath: vault.path) {
            return vault
        }

        let bundled = try locateBundledNotes()
        do {
            try manager.createDirectory(at: vault, withIntermediateDirectories: true)
            for note in bundled {
                try manager.copyItem(
                    at: note, to: vault.appendingPathComponent(note.lastPathComponent))
            }
        } catch {
            throw OnyxEngineError(
                "the bundled vault could not be copied to \(vault.path): \(error.localizedDescription)")
        }
        return vault
    }

    /// Finds the bundled notes, whether Xcode kept them in a `vault` folder or flattened them.
    private static func locateBundledNotes() throws -> [URL] {
        var found: [URL] = []
        var missing: [String] = []
        for name in noteNames {
            let url = Bundle.main.url(forResource: name, withExtension: "md")
                ?? Bundle.main.url(forResource: name, withExtension: "md", subdirectory: "vault")
            if let url {
                found.append(url)
            } else {
                missing.append("\(name).md")
            }
        }
        guard missing.isEmpty else {
            throw OnyxEngineError(
                "the bundled vault is incomplete: missing \(missing.joined(separator: ", ")) "
                    + "in \(Bundle.main.bundlePath)")
        }
        return found
    }
}

// MARK: - What one query answered

/// One query's answer: the value, or the engine's own message explaining why there is none.
///
/// The engine reports a rejected query as `ok: false` with an `error` line, and Kotlin's client
/// turns that into a thrown `EngineException`. Every query is annotated `@Throws`, so that
/// exception arrives here as a catchable Swift error and becomes `.failure`, which is text on the
/// screen instead of a dead process.
enum EngineAnswer<Value> {
    case value(Value)
    case failure(String)
}

extension EngineAnswer: Sendable where Value: Sendable {}

// MARK: - The vault as Swift values

/// One note of the vault as the list shows it.
struct NoteSummary: Identifiable, Hashable, Sendable {
    let title: String
    let kind: String
    /// Path relative to the vault, with `/` as the separator.
    let path: String
    let tags: [String]
    let starred: Bool

    var id: String { path }

    init(title: String, kind: String, path: String, tags: [String], starred: Bool = false) {
        self.title = title
        self.kind = kind
        self.path = path
        self.tags = tags
        self.starred = starred
    }

    init(_ reference: NoteRef) {
        self.init(
            title: reference.title,
            kind: reference.kind,
            path: reference.path,
            tags: reference.tags,
            starred: reference.starred)
    }
}

/// One note as the detail screen draws it.
struct NoteDocument: Identifiable, Equatable, Sendable {
    let title: String
    let kind: String
    let path: String
    let tags: [String]
    let starred: Bool
    /// The note's frontmatter values, kept in the order the engine returned them.
    let properties: [NotePropertyRow]
    /// The `[[...]]` destinations the engine found in the body, in document order.
    let links: [String]
    /// The body without its frontmatter, exactly as `noteBody` returns it; the editor is seeded
    /// from this, so the frontmatter can never reach the editor.
    let body: String

    var id: String { path }

    /// Whether the note has anything to draw besides its frontmatter.
    var hasBody: Bool { !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

/// One frontmatter row the iOS detail screen can display, with canonical dates marked for editing.
struct NotePropertyRow: Identifiable, Equatable, Sendable {
    let key: String
    let value: String
    let dateValue: String?

    var id: String { key }
}

extension NoteSummary {
    init(_ document: NoteDocument) {
        self.init(
            title: document.title,
            kind: document.kind,
            path: document.path,
            tags: document.tags,
            starred: document.starred)
    }

    /// The note as the shared model names it.
    ///
    /// The engine's `NoteRef` also carries the frontmatter `id`, which nothing the graph layout
    /// reads depends on: a note is identified by its path, else its title. This is the one way back
    /// from the screen's summary to the model's own note, for the calls that need the latter — the
    /// vault's listing a graph marks its unknown neighbours against.
    var reference: NoteRef {
        NoteRef(id: nil, title: title, kind: kind, path: path, tags: tags, starred: starred)
    }
}

/// One note whose relationships point at the open note.
struct BacklinkSummary: Identifiable, Hashable, Sendable {
    let source: NoteSummary
    let predicate: String

    var id: String { "\(source.path)|\(predicate)" }
}

/// One note whose prose mentions an unlinked title or alias of the open note.
struct UnlinkedMentionSummary: Identifiable, Hashable, Sendable {
    let source: NoteSummary
    let term: String

    var id: String { source.path }
}

/// A rename's answer: the note as it now reads, where it came from, and what followed it.
///
/// The engine edits references as text, so a rename moves the file, retitles the note and rewrites
/// every note that linked here. `previousPath` is the path the note **had**, which is the only way to
/// find the pushed screen still holding it now that the file has moved; `rewritten` is how many other
/// notes followed the new name, and `brokenLinks` how many links the rename could not make resolve
/// again.
struct NoteRename: Sendable {
    let document: NoteDocument
    let previousPath: String
    let rewritten: Int
    let brokenLinks: Int
}

/// Where a deleted note's bytes now sit.
///
/// The engine never deletes a file: it moves it into the vault's `.trash`, so `trashed` is where the
/// note landed, relative to the vault, and the delete is recoverable from the Files app.
struct NoteDeletion: Sendable {
    let path: String
    let trashed: String
}

/// The per-vault folder and formats used when a Markdown template is expanded.
struct TemplateConfiguration: Equatable, Sendable {
    let folder: String
    let dateFormat: String
    let timeFormat: String

    static let defaults = TemplateConfiguration(
        folder: "Templates", dateFormat: "YYYY-MM-DD", timeFormat: "HH:mm")

    init(folder: String, dateFormat: String, timeFormat: String) {
        self.folder = folder
        self.dateFormat = dateFormat
        self.timeFormat = timeFormat
    }

    init(_ configuration: TemplatesConfig) {
        self.init(
            folder: configuration.folder,
            dateFormat: configuration.dateFormat,
            timeFormat: configuration.timeFormat)
    }

    var sharedLogicValue: TemplatesConfig {
        TemplatesConfig(folder: folder, dateFormat: dateFormat, timeFormat: timeFormat)
    }
}

/// The per-vault destination, date format, and optional Markdown template for Daily Notes.
struct DailyNotesConfiguration: Equatable, Sendable {
    let folder: String
    let dateFormat: String
    let template: String?

    static let defaults = DailyNotesConfiguration(
        folder: "", dateFormat: "YYYY-MM-DD", template: nil)

    init(folder: String, dateFormat: String, template: String?) {
        self.folder = folder
        self.dateFormat = dateFormat
        self.template = template
    }

    init(_ configuration: DailyNotesConfig) {
        self.init(
            folder: configuration.folder,
            dateFormat: configuration.dateFormat,
            template: configuration.template_)
    }

    var sharedLogicValue: DailyNotesConfig {
        DailyNotesConfig(folder: folder, dateFormat: dateFormat, template: template)
    }
}

/// The per-vault ID format and optional template path for ZK Prefixer.
struct ZkPrefixerConfiguration: Equatable, Sendable {
    let format: String
    let template: String?

    static let defaults = ZkPrefixerConfiguration(format: "YYYYMMDDHHmm", template: nil)

    init(format: String, template: String?) {
        self.format = format
        self.template = template
    }

    init(_ configuration: ZkPrefixerConfig) {
        self.init(format: configuration.format, template: configuration.template_)
    }

    var sharedLogicValue: ZkPrefixerConfig {
        ZkPrefixerConfig(format: format, template: template)
    }
}

// MARK: - The engine

/// The engine behind the screen: one client, and the serial queue every query runs on.
///
/// Nothing here blocks the caller. Each method awaits an answer that `queue` produces, so the view
/// layer never waits on the engine: the client is opened, used and closed on that queue, and it
/// serializes the calls itself.
final class VaultEngine: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.dallay.onyx.engine")
    private let core = EngineCore()

    /// Replaces the open session with one over `workspace`, indexing `notesRoot` inside it.
    func open(workspace: String, notesRoot: String) async {
        await perform { core in core.open(workspace: workspace, notesRoot: notesRoot) }
    }

    /// The notes of the open vault, or the engine's message.
    func notes() async -> EngineAnswer<[NoteSummary]> {
        await perform { $0.notes() }
    }

    /// The vault's notes, folders and attachments in the engine's path order.
    func tree() async -> EngineAnswer<[TreeEntry]> {
        await perform { $0.tree() }
    }

    /// The note `target` names, or the engine's message.
    func show(_ target: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.show(target) }
    }

    /// The notes whose relationships point at `target`, or the engine's message.
    func backlinks(_ target: String) async -> EngineAnswer<[BacklinkSummary]> {
        await perform { $0.backlinks(target) }
    }

    /// Notes whose prose mentions `target`'s title or aliases without a wikilink.
    func unlinkedMentions(_ target: String) async -> EngineAnswer<[UnlinkedMentionSummary]> {
        await perform { $0.unlinkedMentions(target) }
    }

    /// The directed relationships of `target`, in both directions, or the engine's message.
    func graph(_ target: String) async -> EngineAnswer<[GraphEdge]> {
        await perform { $0.graph(target) }
    }

    /// The note-centred BFS graph, with independent depth and direction settings.
    func localGraph(
        _ target: String,
        depth: Int,
        outgoing: Bool,
        backlinks: Bool,
        internalLinks: Bool
    ) async -> EngineAnswer<LocalGraphResult> {
        await perform {
            $0.localGraph(
                target,
                depth: depth,
                outgoing: outgoing,
                backlinks: backlinks,
                internalLinks: internalLinks)
        }
    }

    /// Advanced graph query matches, which contain note paths but never Markdown bodies.
    func graphQuery(_ queries: [String]) async -> EngineAnswer<GraphQueryResult> {
        await perform { $0.graphQuery(queries) }
    }

    /// Replaces the body of `target` and answers the note as it now reads, or the engine's message.
    func saveBody(_ target: String, body: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.saveBody(target, body: body) }
    }

    /// Writes one text-valued property and answers the note as it now reads, or the engine's message.
    func setTextProperty(_ target: String, key: String, value: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.setTextProperty(target, key: key, value: value) }
    }

    /// Updates the vault-level starred manifest, then answers the note as it now reads.
    func setStarred(_ target: String, starred: Bool) async -> EngineAnswer<NoteDocument> {
        await perform { $0.setStarred(target, starred: starred) }
    }

    /// Creates a note in the open vault and answers it as it now reads, or the engine's message.
    func create(title: String, type: String?, tags: [String], body: String = "") async -> EngineAnswer<NoteDocument> {
        await perform { $0.create(title: title, type: type, tags: tags, body: body) }
    }

    /// Creates a uniquely prefixed Zettelkasten note and answers with its generated name.
    func createZettel(prefix: String, body: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.createZettel(prefix: prefix, body: body) }
    }

    /// Retitles `target` and answers the moved note with what followed it, or the engine's message.
    func rename(_ target: String, title: String) async -> EngineAnswer<NoteRename> {
        await perform { $0.rename(target, title: title) }
    }

    /// Moves `target` to the vault's trash and answers where it landed, or the engine's message.
    func delete(_ target: String) async -> EngineAnswer<NoteDeletion> {
        await perform { $0.delete(target) }
    }

    /// The notes whose title, path or text matches `query`, or the engine's message.
    func search(_ query: String) async -> EngineAnswer<[NoteSummary]> {
        await perform { $0.search(query) }
    }

    /// The vault-wide typed search results, or the engine's message.
    func globalSearch(_ query: String) async -> EngineAnswer<GlobalSearchResult> {
        await perform { $0.globalSearch(query) }
    }

    /// The open vault's template folder and date/time formats, or the engine's message.
    func templatesConfig() async -> EngineAnswer<TemplateConfiguration> {
        await perform { $0.templatesConfig() }
    }

    /// Saves the template settings for the open vault, or the engine's message.
    func setTemplatesConfig(_ configuration: TemplateConfiguration) async -> EngineAnswer<TemplateConfiguration> {
        await perform { $0.setTemplatesConfig(configuration) }
    }

    /// The Markdown templates in the configured folder, relative to the notes root.
    func templates() async -> EngineAnswer<[String]> {
        await perform { $0.templates() }
    }

    /// Reads the original Markdown of one vault-relative template path.
    func readTemplate(_ path: String) async -> EngineAnswer<String> {
        await perform { $0.readTemplate(path) }
    }

    /// The open vault's Daily Notes folder, date format, and optional template.
    func dailyNotesConfig() async -> EngineAnswer<DailyNotesConfiguration> {
        await perform { $0.dailyNotesConfig() }
    }

    /// Saves the Daily Notes settings for the open vault.
    func setDailyNotesConfig(
        _ configuration: DailyNotesConfiguration
    ) async -> EngineAnswer<DailyNotesConfiguration> {
        await perform { $0.setDailyNotesConfig(configuration) }
    }

    /// The open vault's ZK Prefixer format and optional template path.
    func zkPrefixerConfig() async -> EngineAnswer<ZkPrefixerConfiguration> {
        await perform { $0.zkPrefixerConfig() }
    }

    /// Saves the ZK Prefixer format and optional template path for the open vault.
    func setZkPrefixerConfig(
        _ configuration: ZkPrefixerConfiguration
    ) async -> EngineAnswer<ZkPrefixerConfiguration> {
        await perform { $0.setZkPrefixerConfig(configuration) }
    }

    /// Opens today's note at the configured path, creating it with `body` only when absent.
    func dailyNote(title: String, datePath: String, body: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.dailyNote(title: title, datePath: datePath, body: body) }
    }

    /// The blocks of one note body, parsed on the engine's own queue.
    ///
    /// `parseMarkdown` is a Swift call into Kotlin that builds the whole block tree, so it belongs
    /// where every other engine call belongs: off the main actor. It is a separate step from `show`
    /// rather than part of it, so a long note's text is on screen while its blocks are still being
    /// built — and so the parse of one note cannot hold up the engine's next query for a newer one.
    func parseBlocks(_ body: String) async -> [NoteBlock] {
        await perform { _ in
            NoteBlock.blocks(
                from: MarkdownKt.parseMarkdown(
                    source: body))
        }
    }

    /// Splits a note into presentation slides on the engine's queue.
    func parseSlides(_ body: String) async -> [String] {
        await perform { _ in MarkdownKt.markdownSlides(source: body) }
    }

    /// Parses one transclusion on the engine queue, optionally slicing it to a heading.
    func parseEmbeddedBlocks(_ body: String, heading: String?, blockId: String?) async -> [NoteBlock]? {
        await perform { $0.parseEmbeddedBlocks(body, heading: heading, blockId: blockId) }
    }

    /// Moves a Markdown section away from the screen and answers the rewritten body.
    func reorderedBody(_ body: String, fromLine: Int, toLine: Int) async -> String {
        await perform { _ in
            MarkdownKt.moveMarkdownSection(
                source: body,
                fromLine: Int32(fromLine),
                toLine: Int32(toLine))
        }
    }

    /// Closes the open session. The next `open` starts a fresh one.
    func close() async {
        await perform { $0.close() }
    }

    /// Runs `work` on the engine queue and resumes with its answer. Every engine call takes this
    /// path, which is what keeps it off the main thread.
    private func perform<Value: Sendable>(
        _ work: @escaping @Sendable (EngineCore) -> Value
    ) async -> Value {
        let core = self.core
        return await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: work(core)) }
        }
    }
}

/// The queue-owned part of [`VaultEngine`]: the Kotlin client and the mapping to Swift values.
///
/// It is never touched from another thread, which is why it is unchecked-Sendable rather than
/// isolated: the serial queue *is* its isolation.
///
/// The client is called directly, with ordinary `do`/`catch`: every query is `@Throws` in Kotlin, so
/// a refused or broken request arrives as a Swift error instead of terminating the process.
private final class EngineCore: @unchecked Sendable {
    /// The open client, or `nil` before the first `open`.
    private var client: OnyxClient?

    /// Replaces the client, closing the previous one first so at most one engine session exists.
    func open(workspace: String, notesRoot: String) {
        close()
        // The transport is created here, on the queue, so it is only ever used from one thread.
        let transport = OnyxEngineTransport(workspace: workspace, notesRoot: notesRoot)
        client = OnyxClient(transport: transport)
    }

    /// The notes of the open vault, in the one shared order: title without case, then path.
    func notes() -> EngineAnswer<[NoteSummary]> {
        answer { client in
            // The order is Kotlin's, not this file's: `notesInPaneOrder` is the same function the
            // desktop pane uses, so the two clients cannot drift apart.
            NoteOrderKt.notesInPaneOrder(notes: try client.list(type: nil).notes)
                .map { NoteSummary($0) }
        }
    }

    func tree() -> EngineAnswer<[TreeEntry]> {
        answer { client in try client.tree().entries }
    }

    func parseEmbeddedBlocks(_ body: String, heading: String?, blockId: String?) -> [NoteBlock]? {
        if let blockId {
            guard let slice = MarkdownKt.markdownBlockSlice(source: body, id: blockId) else { return nil }
            return NoteBlock.blocks(from: MarkdownKt.parseMarkdown(source: slice))
        }
        let document = MarkdownKt.parseMarkdown(source: body)
        let selected: MarkdownDocument
        if let heading {
            guard let section = MarkdownKt.markdownSliceToSection(document: document, heading: heading) else { return nil }
            selected = section
        } else {
            selected = document
        }
        return NoteBlock.blocks(from: selected)
    }

    func templatesConfig() -> EngineAnswer<TemplateConfiguration> {
        answer { client in TemplateConfiguration(try client.templatesConfig()) }
    }

    func dailyNotesConfig() -> EngineAnswer<DailyNotesConfiguration> {
        answer { client in DailyNotesConfiguration(try client.dailyNotesConfig()) }
    }

    func setDailyNotesConfig(
        _ configuration: DailyNotesConfiguration
    ) -> EngineAnswer<DailyNotesConfiguration> {
        answer { client in
            DailyNotesConfiguration(
                try client.setDailyNotesConfig(config: configuration.sharedLogicValue))
        }
    }

    func zkPrefixerConfig() -> EngineAnswer<ZkPrefixerConfiguration> {
        answer { client in ZkPrefixerConfiguration(try client.zkPrefixerConfig()) }
    }

    func setZkPrefixerConfig(
        _ configuration: ZkPrefixerConfiguration
    ) -> EngineAnswer<ZkPrefixerConfiguration> {
        answer { client in
            ZkPrefixerConfiguration(
                try client.setZkPrefixerConfig(config: configuration.sharedLogicValue))
        }
    }

    func dailyNote(title: String, datePath: String, body: String) -> EngineAnswer<NoteDocument> {
        answer { client in
            NoteDocument(try client.dailyNote(title: title, body: body, datePath: datePath))
        }
    }

    func setTemplatesConfig(_ configuration: TemplateConfiguration) -> EngineAnswer<TemplateConfiguration> {
        answer { client in
            TemplateConfiguration(try client.setTemplatesConfig(config: configuration.sharedLogicValue))
        }
    }

    func templates() -> EngineAnswer<[String]> {
        answer { client in try client.templates().templates }
    }

    func readTemplate(_ path: String) -> EngineAnswer<String> {
        answer { client in try client.readTemplate(path: path).source }
    }

    func show(_ target: String) -> EngineAnswer<NoteDocument> {
        answer { client in NoteDocument(try client.show(note: target)) }
    }

    func backlinks(_ target: String) -> EngineAnswer<[BacklinkSummary]> {
        answer { client in
            try client.backlinks(note: target).backlinks.map {
                BacklinkSummary(source: NoteSummary($0.source), predicate: $0.predicate)
            }
        }
    }

    func unlinkedMentions(_ target: String) -> EngineAnswer<[UnlinkedMentionSummary]> {
        answer { client in
            try client.unlinkedMentions(note: target).mentions.map {
                UnlinkedMentionSummary(source: NoteSummary($0.source), term: $0.term)
            }
        }
    }

    func saveBody(_ target: String, body: String) -> EngineAnswer<NoteDocument> {
        answer { client in NoteDocument(try client.setBody(note: target, body: body)) }
    }

    func setTextProperty(_ target: String, key: String, value: String) -> EngineAnswer<NoteDocument> {
        answer { client in
            NoteDocument(try client.setTextProperty(note: target, key: key, value: value))
        }
    }

    func setStarred(_ target: String, starred: Bool) -> EngineAnswer<NoteDocument> {
        answer { client in
            NoteDocument(try client.setStarred(note: target, starred: starred))
        }
    }

    /// Creates a note and answers the file the engine wrote, not a guess at it.
    ///
    /// The title is validated by the screen before this is called, so the engine's own refusal here
    /// is the one thing the form cannot check: a title nothing can be named after, or a vault that
    /// refuses the write. Both arrive as the engine's message.
    func create(title: String, type: String?, tags: [String], body: String = "") -> EngineAnswer<NoteDocument> {
        answer { client in
            NoteDocument(try client.create(title: title, type: type, tags: tags, body: body))
        }
    }

    func createZettel(prefix: String, body: String) -> EngineAnswer<NoteDocument> {
        answer { client in NoteDocument(try client.createZettel(prefix: prefix, body: body)) }
    }

    /// Retitles a note and answers the moved note with the paths and counts only a rename publishes.
    func rename(_ target: String, title: String) -> EngineAnswer<NoteRename> {
        answer { client in
            let renamed = try client.rename(note: target, title: title)
            return NoteRename(
                document: NoteDocument(renamed),
                previousPath: renamed.previousPath ?? target,
                rewritten: Int(renamed.rewritten),
                brokenLinks: Int(renamed.brokenLinks))
        }
    }

    /// Moves a note into the vault's trash, keeping its bytes.
    func delete(_ target: String) -> EngineAnswer<NoteDeletion> {
        answer { client in
            let deleted = try client.delete(note: target)
            return NoteDeletion(path: deleted.path, trashed: deleted.trashed)
        }
    }

    /// A literal, case-insensitive search over titles, paths and text, in the one pane order.
    func search(_ query: String) -> EngineAnswer<[NoteSummary]> {
        answer { client in
            NoteOrderKt.notesInPaneOrder(notes: try client.search(query: query, type: nil).notes)
                .map { NoteSummary($0) }
        }
    }

    /// Searches note titles, paths, Markdown lines, tags, and supported file names.
    func globalSearch(_ query: String) -> EngineAnswer<GlobalSearchResult> {
        answer { client in try client.globalSearch(query: query) }
    }

    /// The relationships of one note, focused on it and in both directions.
    ///
    /// The query is always narrowed to one note: an unfiltered `graph` is the whole vault, which is
    /// tens of megabytes on a real one and a different picture from this pane's.
    func graph(_ target: String) -> EngineAnswer<[GraphEdge]> {
        answer { client in
            try client.graph(note: target, direction: EdgeDirection.both, predicate: nil, type: nil)
                .edges
        }
    }

    func localGraph(
        _ target: String,
        depth: Int,
        outgoing: Bool,
        backlinks: Bool,
        internalLinks: Bool
    ) -> EngineAnswer<LocalGraphResult> {
        answer { client in
            let options = LocalGraphOptions(
                depth: Int32(depth),
                outgoing: outgoing,
                backlinks: backlinks,
                internalLinks: internalLinks)
            return try client.localGraph(note: target, options: options)
        }
    }

    func graphQuery(_ queries: [String]) -> EngineAnswer<GraphQueryResult> {
        answer { client in try client.graphQuery(queries: queries) }
    }

    func close() {
        client?.close()
        client = nil
    }

    /// Runs one query on the open client and answers its value, or the message the failure carries.
    private func answer<Value>(_ query: (OnyxClient) throws -> Value) -> EngineAnswer<Value> {
        guard let client else { return .failure("No vault is open yet.") }
        do {
            return .value(try query(client))
        } catch {
            return .failure(Self.describe(error))
        }
    }

    /// The message a failure carries, worded the way the screen has always shown it: the engine's
    /// own text for everything Kotlin reported, `unexpected failure: …` for anything else.
    ///
    /// A Kotlin exception crosses into Swift as an `NSError` that still holds the `EngineException`
    /// the client threw, so its message is read from there rather than from the error's own wording.
    static func describe(_ error: Error) -> String {
        let kotlin = (error as NSError).kotlinException
        if let refused = kotlin as? EngineException {
            return refused.message ?? "the engine reported a failure without a message"
        }
        if let throwable = kotlin as? KotlinThrowable {
            return "unexpected failure: \(throwable.message ?? "the engine failed without a message")"
        }
        return "unexpected failure: \((error as NSError).localizedDescription)"
    }
}

extension NoteDocument {
    /// The screen model of `show`'s answer: its fields and the body without its frontmatter.
    ///
    /// The body's blocks are *not* parsed here. A note's text is what the screen can draw at once and
    /// its blocks are what costs time, so the two are separate steps: this one fills in what the
    /// engine already answered, and `VaultEngine.parseBlocks` builds the rest off the main actor (see
    /// `OnyxModel.parseBody`). Obsidian refuses to parse more than 32 KB on its main thread for the
    /// same reason, and pays a worker for the rest.
    init(_ shown: ShowResult) {
        title = shown.title
        kind = shown.kind
        path = shown.path
        tags = shown.tags
        starred = shown.note.starred
        properties = shown.properties.map { property in
            NotePropertyRow(key: property.key, value: property.value.compact, dateValue: property.dateValue)
        }
        links = shown.links
        body = NoteTextKt.noteBody(source: shown.source)
    }
}
