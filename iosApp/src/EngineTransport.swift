import Foundation
import KotlinModules

/// The engine's C session ABI behind the shared `EngineTransport` protocol.
///
/// Kotlin cannot reach the Rust C ABI on iOS without cinterop, so this file is the only Swift
/// code in the client stack: it opens the session, writes one line and returns the one line the
/// engine answered, and closes it. Request ids, the `ok` flag, JSON decoding and every payload
/// type stay in `shared`, where the Android and desktop hosts use them too.
///
/// **Failures are lines, not exceptions.** A Kotlin protocol method has no `throws` on the Swift
/// side, so the only way to raise one from here is an `NSException`, and Kotlin/Native does not
/// catch those on the reverse bridge: the process dies with `Terminating app due to uncaught
/// exception` before any Kotlin `catch` runs. The C ABI is built for exactly that constraint: a
/// null or already-closed handle, a request line it cannot read and a vault it cannot open all
/// answer `{"id":null,"ok":false,"error":"..."}`, so the failure reaches the screen as text.
final class OnyxEngineTransport: NSObject, EngineTransport {
    /// The session the engine owns. The pointer is a table key, never memory this class frees.
    private var handle: OpaquePointer?

    /// The line returned when the engine produced none at all: never empty, never partial.
    ///
    /// `onyx_session_exchange` promises a line for every input and only fails to allocate one,
    /// so this branch is unreachable unless the process is already out of memory. Returning it
    /// still keeps the client decoding a complete object instead of half an answer.
    private static let noAnswer =
        #"{"id":null,"ok":false,"error":"the engine returned no answer line"}"#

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
    func exchange(requestLine: String) -> String {
        guard let answer = requestLine.withCString({ onyx_session_exchange(handle, $0) }) else {
            return Self.noAnswer
        }
        // The answer is owned by this class until `onyx_string_free`.
        defer { onyx_string_free(answer) }
        let line = String(cString: answer)
        return line.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? Self.noAnswer : line
    }

    /// Releases the handle. Harmless when called twice, and called on deinit otherwise: the
    /// engine tolerates a second close and answers a stale or null handle with an error line.
    func close() {
        guard let handle else { return }
        self.handle = nil
        onyx_session_close(handle)
    }

    deinit { close() }
}
