import Foundation
import XCTest
@testable import app

@MainActor
final class LocalGraphPreferencesTests: XCTestCase {
    func testGraphPreferencesPersistPerVaultOutsideVaultFolders() async throws {
        let documents = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-documents-\(UUID().uuidString)", isDirectory: true)
        let support = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-support-\(UUID().uuidString)", isDirectory: true)
        let firstVault = documents.appendingPathComponent("First", isDirectory: true)
        let secondVault = documents.appendingPathComponent("Second", isDirectory: true)
        defer {
            try? FileManager.default.removeItem(at: documents)
            try? FileManager.default.removeItem(at: support)
        }
        try makeVault(at: firstVault, title: "First")
        try makeVault(at: secondVault, title: "Second")
        let expected = IOSGraphPreferences(
            depth: 3,
            outgoing: false,
            backlinks: true,
            internalLinks: true,
            filters: IOSGraphFilters(
                showAttachments: true,
                showTags: true,
                showOrphans: false,
                showUnresolved: true,
                searchQuery: "tag:shared",
                colorGroups: [IOSGraphColorGroup(
                    id: "shared-group",
                    query: "tag:shared",
                    color: "palette-2",
                    visible: false,
                )],
            ),
        )
        let model = OnyxModel(documentsDirectory: documents, applicationSupportDirectory: support)

        await model.openVault(at: firstVault.path)
        model.updateLocalGraphPreferences(expected)
        await model.closeVault()

        let reopened = OnyxModel(documentsDirectory: documents, applicationSupportDirectory: support)
        await reopened.openVault(at: firstVault.path)
        XCTAssertEqual(reopened.localGraphPreferences, expected)
        let preferencesFile = support.appendingPathComponent("Onyx/graph-preferences.json")
        XCTAssertTrue(FileManager.default.fileExists(atPath: preferencesFile.path))
        XCTAssertFalse(
            FileManager.default.fileExists(
                atPath: firstVault.appendingPathComponent(".onyx/graph-preferences.json").path))
        await reopened.closeVault()

        let isolated = OnyxModel(documentsDirectory: documents, applicationSupportDirectory: support)
        await isolated.openVault(at: secondVault.path)
        XCTAssertEqual(isolated.localGraphPreferences, .defaults)
        await isolated.closeVault()
    }

    private func makeVault(at url: URL, title: String) throws {
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        let note = url.appendingPathComponent("Note.md")
        try Data("---\ntitle: \(title)\n---\n\nBody.\n".utf8).write(to: note)
    }
}