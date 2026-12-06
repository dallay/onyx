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

// MARK: - The probe the screen shows

/// Runs one in-process session and returns the text the screen shows.
///
/// The queries themselves run in Kotlin, over the shared `OnyxClient`: the only Swift part of
/// the client stack is `OnyxEngineTransport`, which carries the C session. That split is what
/// keeps an `ok: false` answer a line of text here instead of an exception crossing into Swift,
/// where it could only terminate the app.
enum EngineProbe {
    /// Installs the vault, opens a transport over it, and answers the four queries the screen
    /// shows. Never throws: a failure is the returned text.
    static func run() -> String {
        do {
            let documents = try FileManager.default.url(
                for: .documentDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            let vault = try BundledVault.install(into: documents)
            let transport = OnyxEngineTransport(workspace: documents.path, notesRoot: "vault")
            return ViewControllerKt.engineReport(transport: transport, vault: vault.path)
        } catch let error as OnyxEngineError {
            return "engine error: \(error.message)"
        } catch {
            return "unexpected failure: \(error.localizedDescription)"
        }
    }
}
