import Foundation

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

/// The engine's C session ABI behind a Swift object.
///
/// The handle names a session the engine owns, so this wrapper only carries the pointer and
/// the closed flag. `onyx_session_open` never returns null and `onyx_session_exchange` never
/// returns null, which is why a failed open or a closed handle arrives as an `ok: false`
/// protocol line instead of as a nil pointer the client would have to interpret.
final class OnyxEngineSession {
    private var handle: OpaquePointer?
    private var closed = false

    /// Opens a session over `workspace`, indexing `notesRoot` relative to it.
    init(workspace: String, notesRoot: String) {
        handle = workspace.withCString { workspace in
            notesRoot.withCString { notesRoot in
                onyx_session_open(workspace, notesRoot)
            }
        }
    }

    /// Answers one request line with the one response line the engine wrote.
    func exchange(_ requestLine: String) throws -> String {
        guard !closed, let handle else {
            throw OnyxEngineError("the engine session is already closed")
        }
        // The answer is owned by this wrapper until `onyx_string_free`, and the engine only
        // fails to produce one when it cannot allocate it.
        guard let answer = requestLine.withCString({ onyx_session_exchange(handle, $0) }) else {
            throw OnyxEngineError("the engine returned no answer line")
        }
        defer { onyx_string_free(answer) }
        return String(cString: answer)
    }

    /// Releases the handle. Harmless when called twice, and called on deinit otherwise.
    func close() {
        guard !closed, let handle else { return }
        closed = true
        self.handle = nil
        onyx_session_close(handle)
    }

    deinit { close() }
}

// MARK: - Payloads of the `onyx serve` protocol

/// One note as the engine serializes it: `{id, title, kind, path, tags}`.
struct EngineNote: Decodable {
    /// The frontmatter `id`, or `nil` when the note does not declare one.
    let id: String?
    let title: String
    let kind: String
    /// Path relative to the notes root, with `/` as the separator.
    let path: String
    let tags: [String]
}

/// One note whose relationship points at the note being queried: `{source, predicate}`.
struct EngineBacklink: Decodable {
    let source: EngineNote
    let predicate: String
}

/// `check`: `{notes, relationships, warnings}`.
struct EngineCheck: Decodable {
    let notes: Int
    let relationships: Int
    let warnings: [String]
}

/// `list`: `{notes, warnings}`.
struct EngineNotes: Decodable {
    let notes: [EngineNote]
    let warnings: [String]
}

/// `show`: the note fields flattened next to `source`, `links` and `warnings`.
struct EngineShow: Decodable {
    let id: String?
    let title: String
    let kind: String
    let path: String
    let tags: [String]
    /// The original Markdown of the note, frontmatter included.
    let source: String
    /// The `[[...]]` destinations found in the note body, in document order.
    let links: [String]
    let warnings: [String]
}

/// `backlinks`: `{backlinks, warnings}`.
struct EngineBacklinks: Decodable {
    let backlinks: [EngineBacklink]
    let warnings: [String]
}

// MARK: - The client

/// A synchronous client for the in-process engine session.
///
/// This is the Swift counterpart of the shared `OnyxClient`: one request line out, one
/// response line in, matched by the `id` the client sent, with `ok: false` reported as a
/// displayable message. It never reconnects; the session is opened once and closed with it.
final class OnyxClient {
    private let session: OnyxEngineSession
    private let decoder = JSONDecoder()
    private var lastRequestID = 0

    init(session: OnyxEngineSession) {
        self.session = session
    }

    /// Note and relationship counts of the whole vault.
    func check() throws -> EngineCheck {
        try call("check", [:], as: EngineCheck.self)
    }

    /// The notes of the vault, optionally narrowed to one `type`.
    func list(type: String? = nil) throws -> EngineNotes {
        var params: [String: Any] = [:]
        if let type { params["type"] = type }
        return try call("list", params, as: EngineNotes.self)
    }

    /// The note with its original Markdown and the destinations of its body.
    func show(_ note: String) throws -> EngineShow {
        try call("show", ["note": note], as: EngineShow.self)
    }

    /// The notes whose relationships point at `note`.
    func backlinks(_ note: String) throws -> EngineBacklinks {
        try call("backlinks", ["note": note], as: EngineBacklinks.self)
    }

    /// Sends one request and decodes its result, which is the one place the `id` echo, the
    /// `ok` flag and the mapping onto the payload types are enforced.
    private func call<T: Decodable>(
        _ command: String,
        _ params: [String: Any],
        as type: T.Type,
    ) throws -> T {
        lastRequestID += 1
        let id = lastRequestID
        var request = params
        request["id"] = id
        request["cmd"] = command

        let requestLine: String
        do {
            let data = try JSONSerialization.data(withJSONObject: request)
            guard let line = String(data: data, encoding: .utf8) else {
                throw OnyxEngineError("onyx \(command) could not be encoded as UTF-8")
            }
            requestLine = line
        } catch let error as OnyxEngineError {
            throw error
        } catch {
            throw OnyxEngineError("onyx \(command) could not be encoded: \(error.localizedDescription)")
        }

        let answer = try session.exchange(requestLine)
        guard let data = answer.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw OnyxEngineError(
                "onyx \(command) answered with a line that is not a JSON object: \(answer)")
        }

        guard let ok = object["ok"] as? Bool else {
            throw OnyxEngineError("onyx \(command) answered without a boolean \"ok\": \(answer)")
        }
        if !ok {
            // A session that could not be opened answers `ok: false` with `id: null` and the
            // reason in `error`, so the echoed id is checked only for an answer that succeeded.
            // Reporting the engine's own text is what makes the failure visible on screen.
            let message = object["error"] as? String
                ?? "the engine reported a failure without a message"
            throw OnyxEngineError("onyx \(command) failed: \(message)")
        }

        guard let echoed = object["id"] as? Int, echoed == id else {
            let reported = object["id"].map { "\($0)" } ?? "missing"
            throw OnyxEngineError(
                "onyx \(command) answered request \(id) with id \(reported): "
                    + "the response belongs to another request")
        }

        guard let result = object["result"], JSONSerialization.isValidJSONObject(result) else {
            throw OnyxEngineError("onyx \(command) answered ok without a \"result\": \(answer)")
        }
        do {
            let resultData = try JSONSerialization.data(withJSONObject: result)
            return try decoder.decode(type, from: resultData)
        } catch {
            throw OnyxEngineError(
                "onyx \(command) answered with a result that does not match the protocol: \(error)")
        }
    }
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

// MARK: - The probe the screen shows

/// Runs one in-process session and turns its answers into the text the screen shows.
///
/// Every failure becomes text: an engine that cannot open the vault reports it through the
/// protocol, and the report says so instead of leaving the screen empty.
enum EngineProbe {
    /// Installs the vault, opens a session over it, and answers the four queries the screen
    /// shows. Never throws: a failure is the returned text.
    static func run() -> String {
        do {
            let documents = try FileManager.default.url(
                for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            let vault = try BundledVault.install(into: documents)
            let session = OnyxEngineSession(workspace: documents.path, notesRoot: "vault")
            defer { session.close() }
            return try report(for: OnyxClient(session: session), vault: vault)
        } catch let error as OnyxEngineError {
            return "engine error: \(error.message)"
        } catch {
            return "unexpected failure: \(error.localizedDescription)"
        }
    }

    private static func report(for client: OnyxClient, vault: URL) throws -> String {
        var lines: [String] = []

        let check = try client.check()
        lines.append("check → \(check.notes) notes, \(check.relationships) relationships")

        let notes = try client.list().notes
        lines.append("list → \(notes.count) notes: \(notes.map(\.title).joined(separator: ", "))")

        if let welcome = notes.first(where: { $0.title == "Bienvenido" }) {
            let shown = try client.show(welcome.title)
            lines.append("")
            lines.append("show \(welcome.title) →")
            lines.append(
                String(shown.source.trimmingCharacters(in: .whitespacesAndNewlines).prefix(320)))
        }

        lines.append("")
        let backlinks = try client.backlinks("Kotlin")
        lines.append("backlinks Kotlin → \(backlinks.backlinks.count)")
        for backlink in backlinks.backlinks {
            lines.append("  ← \(backlink.source.title) (\(backlink.predicate))")
        }

        let warnings = check.warnings
        if !warnings.isEmpty {
            lines.append("")
            lines.append("warnings → \(warnings.count)")
            for warning in warnings { lines.append("  ! \(warning)") }
        }

        lines.append("")
        lines.append("vault: \(vault.path)")
        return lines.joined(separator: "\n")
    }
}
