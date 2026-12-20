import Foundation

struct IOSGraphColorGroup: Codable, Equatable, Identifiable {
    var id: String
    var query: String
    var color: String
    var visible: Bool = true
}

struct IOSGraphFilters: Codable, Equatable {
    var showAttachments = false
    var showTags = false
    var showOrphans = true
    var showUnresolved = false
    var searchQuery = ""
    var colorGroups: [IOSGraphColorGroup] = []
}

struct IOSGraphPreferences: Codable, Equatable {
    static let defaults = IOSGraphPreferences()

    var depth = 1
    var outgoing = true
    var backlinks = true
    var internalLinks = false
    var filters = IOSGraphFilters()
}

private struct IOSGraphPreferencesFile: Codable {
    let version: Int
    var vaults: [String: IOSGraphPreferences]
}

struct IOSGraphPreferencesStore {
    private let directory: URL?

    init(directory: URL?) {
        self.directory = directory
    }

    func load(vaultPath: String) throws -> IOSGraphPreferences {
        guard let file = preferencesFile,
              FileManager.default.fileExists(atPath: file.path) else { return .defaults }
        let stored = try JSONDecoder().decode(IOSGraphPreferencesFile.self, from: Data(contentsOf: file))
        guard stored.version == 1 else {
            throw OnyxEngineError("Unsupported graph-preferences version \(stored.version).")
        }
        return stored.vaults[Self.vaultKey(vaultPath)] ?? .defaults
    }

    func save(_ preferences: IOSGraphPreferences, vaultPath: String) throws {
        guard let file = preferencesFile else {
            throw OnyxEngineError("The application-support directory is unavailable.")
        }
        let manager = FileManager.default
        try manager.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        var stored: IOSGraphPreferencesFile
        if manager.fileExists(atPath: file.path) {
            stored = try JSONDecoder().decode(IOSGraphPreferencesFile.self, from: Data(contentsOf: file))
            guard stored.version == 1 else {
                throw OnyxEngineError("Unsupported graph-preferences version \(stored.version).")
            }
        } else {
            stored = IOSGraphPreferencesFile(version: 1, vaults: [:])
        }
        stored.vaults[Self.vaultKey(vaultPath)] = preferences
        try JSONEncoder().encode(stored).write(to: file, options: .atomic)
    }

    private var preferencesFile: URL? {
        directory?.appendingPathComponent("graph-preferences.json")
    }

    private static func vaultKey(_ path: String) -> String {
        URL(fileURLWithPath: path).standardizedFileURL.resolvingSymlinksInPath().path
    }
}