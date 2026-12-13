import Foundation
import XCTest
@testable import app

@MainActor
final class StarredModelTests: XCTestCase {
    func testStarFilterUsesVaultManifestInsteadOfFrontmatterValues() async throws {
        let vault = try makeVault(with: [
            ("starred.md", "---\ntitle: Starred\nstarred: true\n---\n\nBody.\n"),
            ("false.md", "---\ntitle: False\nstarred: false\n---\n\nBody.\n"),
            ("text.md", "---\ntitle: Text\nstarred: \"true\"\n---\n\nBody.\n"),
            ("plain.md", "---\ntitle: Plain\n---\n\nBody.\n"),
        ], starredPaths: ["plain.md"])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        XCTAssertEqual(model.starredNotes.map(\.title), ["Plain"])

        model.toggleStarredFilter()
        XCTAssertEqual(model.visibleNotes.map(\.title), ["Plain"])
        await model.closeVault()
    }

    func testStarAndUnstarUpdateManifestWithoutChangingMarkdown() async throws {
        let vault = try makeVault(with: [
            ("plain.md", "---\ntitle: Plain\n---\n\nBody stays.\n"),
        ])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let plain = try XCTUnwrap(model.notes.first)
        await model.select(plain)
        await model.toggleStarred()

        XCTAssertTrue(model.note?.starred == true)
        XCTAssertTrue(model.starredNotes.contains { $0.path == plain.path })
        XCTAssertEqual(model.note?.body, "Body stays.\n")
        XCTAssertEqual(try readStarredPaths(from: vault), ["plain.md"])

        await model.toggleStarred()

        XCTAssertFalse(model.note?.starred == true)
        XCTAssertTrue(model.starredNotes.isEmpty)
        XCTAssertEqual(try readStarredPaths(from: vault), [])
        let source = try String(contentsOf: vault.appendingPathComponent("plain.md"), encoding: .utf8)
        XCTAssertFalse(source.contains("starred:"), source)
        XCTAssertTrue(source.hasSuffix("\nBody stays.\n"), source)
        await model.closeVault()
    }

    func testRenameKeepsStarredNoteInFilteredListAtItsNewPath() async throws {
        let vault = try makeVault(with: [
            ("original.md", "---\ntitle: Original\n---\n\nBody.\n"),
        ], starredPaths: ["original.md"])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        model.toggleStarredFilter()
        let original = try XCTUnwrap(model.visibleNotes.first)
        await model.select(original)
        model.beginRename(original)
        await model.renameNote(title: "Renamed")

        XCTAssertEqual(model.visibleNotes.map(\.title), ["Renamed"])
        XCTAssertEqual(model.visibleNotes.first?.path, "Renamed.md")
        XCTAssertTrue(model.visibleNotes.first?.starred == true)
        XCTAssertEqual(try readStarredPaths(from: vault), ["Renamed.md"])
        let source = try String(contentsOf: vault.appendingPathComponent("Renamed.md"), encoding: .utf8)
        XCTAssertFalse(source.contains("starred:"), source)
        await model.closeVault()
    }

    private func makeVault(with files: [(String, String)], starredPaths: [String] = []) throws -> URL {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        for (name, contents) in files {
            try Data(contents.utf8).write(to: vault.appendingPathComponent(name))
        }
        if !starredPaths.isEmpty {
            let configDirectory = vault.appendingPathComponent(".onyx", isDirectory: true)
            try FileManager.default.createDirectory(at: configDirectory, withIntermediateDirectories: true)
            try JSONEncoder().encode(starredPaths).write(to: configDirectory.appendingPathComponent("starred.json"))
        }
        return vault
    }

    private func readStarredPaths(from vault: URL) throws -> [String] {
        let data = try Data(contentsOf: vault.appendingPathComponent(".onyx/starred.json"))
        return try JSONDecoder().decode([String].self, from: data)
    }
}