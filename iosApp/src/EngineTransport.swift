import Foundation
import KotlinModules

/// The engine's C session ABI behind the shared `EngineTransport` protocol.
///
/// Kotlin cannot reach the Rust C ABI on iOS without cinterop, so this file is the only Swift
/// code in the client stack: it opens the session, writes one line and returns the one line the
/// engine answered, and closes it. Request ids, the `ok` flag, JSON decoding and every payload
/// type stay in `shared`, where the Android and desktop hosts use them too.
///
/// **Failures cross as errors.** `EngineTransport.exchange` is annotated `@Throws` in Kotlin, so
/// this implementation is a throwing method in Swift and a Kotlin failure arrives at the caller as
/// a catchable error. The engine reports an unreadable vault or a missing notes root as an
/// `ok: false` line, so those still reach the screen as text; the only failure raised from here is
/// the engine producing no line at all, which no protocol answer can describe.
final class OnyxEngineTransport: NSObject, EngineTransport {
    /// The session the engine owns. The pointer is a table key, never memory this class frees.
    private var handle: OpaquePointer?

    /// The failure reported when the engine produced no line at all.
    ///
    /// `onyx_session_exchange` promises a line for every input and only fails to allocate one,
    /// so this branch is unreachable unless the process is already out of memory. It is a typed
    /// Kotlin exception, thrown through `asError()`, so the shared client reports it the same way as
    /// any other transport failure instead of returning half an answer.
    private static let noAnswer = "the engine returned no answer line"

    /// Opens a session over `workspace`, indexing `notesRoot` relative to it.
    ///
    /// The engine reports an unreadable path or a missing notes root as an `ok: false` line on
    /// every exchange, so a session that cannot work still arrives here as a usable transport.
    init(workspace: String, notesRoot: String) {
        handle = workspace.withCString { workspace in
            notesRoot.withCString { notesRoot in
                onyx_session_open(workspace, notesRoot)
            }
        }
    }

    /// Answers one request line with the one response line the engine wrote.
    ///
    /// Throws `EngineTransportException` when the engine handed back nothing to decode.
    func exchange(requestLine: String) throws -> String {
        guard let answer = requestLine.withCString({ onyx_session_exchange(handle, $0) }) else {
            throw Self.failure(Self.noAnswer)
        }
        // The answer is owned by this class until `onyx_string_free`.
        defer { onyx_string_free(answer) }
        let line = String(cString: answer).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !line.isEmpty else {
            throw Self.failure(Self.noAnswer)
        }
        return line
    }

    /// Releases the handle. Harmless when called twice, and called on deinit otherwise: the
    /// engine tolerates a second close and answers a stale or null handle with an error line.
    func close() {
        guard let handle else { return }
        self.handle = nil
        onyx_session_close(handle)
    }

    deinit { close() }

    /// The Kotlin exception the shared client expects from a transport, as the Swift error that
    /// carries it: `asError()` keeps the exception attached, so Kotlin catches the typed failure and
    /// the screen shows its own wording.
    private static func failure(_ message: String) -> any Error {
        EngineTransportException(message: message, cause: nil).asError()
    }
}
