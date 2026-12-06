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
/// turns that into an exception. `VaultSession` catches it in Kotlin — Swift cannot — and hands it
/// back as `.failure`, so a failed query is text on the screen instead of a dead process.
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

    var id: String { path }

    init(title: String, kind: String, path: String, tags: [String]) {
        self.title = title
        self.kind = kind
        self.path = path
        self.tags = tags
    }

    init(_ reference: NoteRef) {
        self.init(
            title: reference.title,
            kind: reference.kind,
            path: reference.path,
            tags: reference.tags)
    }
}

/// One note as the detail screen draws it.
struct NoteDocument: Identifiable, Equatable, Sendable {
    let title: String
    let kind: String
    let path: String
    let tags: [String]
    /// The `[[...]]` destinations the engine found in the body, in document order.
    let links: [String]
    /// The body without its frontmatter, exactly as `noteBody` returns it; the editor is seeded
    /// from this, so the frontmatter can never reach the editor.
    let body: String
    /// The blocks `parseMarkdown` produced from that body.
    let blocks: [NoteBlock]

    var id: String { path }

    /// Whether the note has anything to draw besides its frontmatter.
    var hasBody: Bool { !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

extension NoteSummary {
    init(_ document: NoteDocument) {
        self.init(
            title: document.title, kind: document.kind, path: document.path, tags: document.tags)
    }
}

/// One note whose relationships point at the open note.
struct BacklinkSummary: Identifiable, Hashable, Sendable {
    let source: NoteSummary
    let predicate: String

    var id: String { "\(source.path)|\(predicate)" }
}

// MARK: - The engine

/// The engine behind the screen: one session, and the serial queue every query runs on.
///
/// Nothing here blocks the caller. Each method awaits an answer that `queue` produces, so the view
/// layer never waits on the engine: the session is opened, used and closed on that queue, and the
/// calls themselves come from Kotlin's client, which serializes them a second time.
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

    /// The note `target` names, or the engine's message.
    func show(_ target: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.show(target) }
    }

    /// The notes whose relationships point at `target`, or the engine's message.
    func backlinks(_ target: String) async -> EngineAnswer<[BacklinkSummary]> {
        await perform { $0.backlinks(target) }
    }

    /// Replaces the body of `target` and answers the note as it now reads, or the engine's message.
    func saveBody(_ target: String, body: String) async -> EngineAnswer<NoteDocument> {
        await perform { $0.saveBody(target, body: body) }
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

/// The queue-owned part of [`VaultEngine`]: the Kotlin session and the mapping to Swift values.
///
/// It is never touched from another thread, which is why it is unchecked-Sendable rather than
/// isolated: the serial queue *is* its isolation.
private final class EngineCore: @unchecked Sendable {
    /// The open session, or `nil` before the first `open`.
    private var session: VaultSession?

    /// Replaces the session, closing the previous one first so at most one engine session exists.
    func open(workspace: String, notesRoot: String) {
        session?.close()
        session = nil
        // The transport is created here, on the queue, so it is only ever used from one thread.
        let transport = OnyxEngineTransport(workspace: workspace, notesRoot: notesRoot)
        session = VaultSession(transport: transport)
    }

    func notes() -> EngineAnswer<[NoteSummary]> {
        guard let session else { return .failure("No vault is open yet.") }
        let answer = session.notes()
        if let message = answer.error { return .failure(message) }
        return .value(answer.notes.map(NoteSummary.init))
    }

    func show(_ target: String) -> EngineAnswer<NoteDocument> {
        guard let session else { return .failure("No vault is open yet.") }
        let answer = session.show(target: target)
        if let message = answer.error { return .failure(message) }
        guard let shown = answer.note else {
            return .failure("The engine showed no note for \(target).")
        }
        return .value(NoteDocument(shown))
    }

    func backlinks(_ target: String) -> EngineAnswer<[BacklinkSummary]> {
        guard let session else { return .failure("No vault is open yet.") }
        let answer = session.backlinks(target: target)
        if let message = answer.error { return .failure(message) }
        return .value(
            answer.backlinks.map { BacklinkSummary(source: NoteSummary($0.source), predicate: $0.predicate) })
    }

    func saveBody(_ target: String, body: String) -> EngineAnswer<NoteDocument> {
        guard let session else { return .failure("No vault is open yet.") }
        let answer = session.save(target: target, body: body)
        if let message = answer.error { return .failure(message) }
        guard let saved = answer.note else {
            return .failure("The engine answered the save of \(target) without the note.")
        }
        return .value(NoteDocument(saved))
    }

    func close() {
        session?.close()
        session = nil
    }
}

extension NoteDocument {
    /// The screen model of `show`'s answer: the fields, the body without its frontmatter, and the
    /// document Kotlin's parser built from that body.
    init(_ shown: ShowResult) {
        title = shown.title
        kind = shown.kind
        path = shown.path
        tags = shown.tags
        links = shown.links
        body = NoteTextKt.noteBody(source: shown.source)
        blocks = NoteBlock.blocks(
            from: MarkdownKt.parseMarkdown(
                source: body.trimmingCharacters(in: .whitespacesAndNewlines)))
    }
}
