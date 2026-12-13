import Foundation
import XCTest
@testable import app

@MainActor
final class DailyNotesModelTests: XCTestCase {
    func testOpenDailyNoteCreatesConfiguredNoteFromTemplateAndSelectsIt() async throws {
        let vault = try makeVault(
            dailyNotes: #"{"folder":"Journal/Daily","date_format":"[Today]","template":"Templates/daily.md"}"#,
            template: "Daily note for {{title}}.")
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        XCTAssertFalse(model.notes.contains { $0.path == "Journal/Daily/Today.md" })

        await model.openDailyNote()

        let note = try XCTUnwrap(model.selected)
        XCTAssertEqual(note.title, "Today")
        XCTAssertEqual(note.path, "Journal/Daily/Today.md")
        XCTAssertEqual(model.note?.path, note.path)
        XCTAssertTrue(model.notes.contains(note))
        let source = try String(
            contentsOf: vault.appendingPathComponent(note.path),
            encoding: .utf8)
        XCTAssertTrue(source.contains("Daily note for Today."), source)
        await model.closeVault()
    }

    func testOpenDailyNoteUsesNestedDatePathAndBasenameAsTitle() async throws {
        let vault = try makeVault(
            dailyNotes: #"{"folder":"Journal/Daily","date_format":"[2026]/[12]/[11]","template":null}"#)
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        await model.openDailyNote()

        let note = try XCTUnwrap(model.selected)
        XCTAssertEqual(note.title, "11")
        XCTAssertEqual(note.path, "Journal/Daily/2026/12/11.md")
        let source = try String(
            contentsOf: vault.appendingPathComponent(note.path),
            encoding: .utf8)
        let frontmatterTitle = source
            .split(separator: "\n")
            .first { $0.hasPrefix("title: ") }
            .map {
                String($0.dropFirst("title: ".count))
                    .trimmingCharacters(in: CharacterSet(charactersIn: "\"'"))
            }
        XCTAssertEqual(frontmatterTitle, "11", source)
        await model.closeVault()
    }

    func testOpenDailyNoteLeavesAnExistingNoteUnchanged() async throws {
        let vault = try makeVault(
            dailyNotes: #"{"folder":"Journal/Daily","date_format":"[Today]","template":null}"#)
        let noteURL = vault.appendingPathComponent("Journal/Daily/Today.md")
        try FileManager.default.createDirectory(
            at: noteURL.deletingLastPathComponent(),
            withIntermediateDirectories: true)
        let original = Data("# Today\n\nKeep these bytes.\n".utf8)
        try original.write(to: noteURL)
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        await model.openDailyNote()

        XCTAssertEqual(model.selected?.path, "Journal/Daily/Today.md")
        XCTAssertEqual(try Data(contentsOf: noteURL), original)
        XCTAssertTrue(model.note?.body.contains("Keep these bytes.") == true)
        await model.closeVault()
    }

    func testDailyNotesSettingsLoadAndSaveTheSharedVaultConfiguration() async throws {
        let vault = try makeVault(
            dailyNotes: #"{"folder":"Journal/Daily","date_format":"[Today]","template":null}"#)
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        await model.loadDailyNotes()

        XCTAssertEqual(model.dailyNotesConfiguration.folder, "Journal/Daily")
        XCTAssertEqual(model.dailyNotesConfiguration.dateFormat, "[Today]")
        XCTAssertNil(model.dailyNotesConfiguration.template)

        let updated = DailyNotesConfiguration(
            folder: "Journal/Notes",
            dateFormat: "YYYY.MM.DD",
            template: "Templates/daily.md")
        await model.saveDailyNotesConfiguration(updated)

        let savedJSON = try XCTUnwrap(
            JSONSerialization.jsonObject(
                with: Data(contentsOf: vault.appendingPathComponent(".onyx/daily-notes.json")))
                as? [String: Any])
        XCTAssertEqual(savedJSON["folder"] as? String, updated.folder)
        XCTAssertEqual(savedJSON["date_format"] as? String, updated.dateFormat)
        XCTAssertEqual(savedJSON["template"] as? String, updated.template)
        await model.closeVault()
    }

    private func makeVault(dailyNotes: String, template: String? = nil) throws -> URL {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let configDirectory = vault.appendingPathComponent(".onyx", isDirectory: true)
        try FileManager.default.createDirectory(at: configDirectory, withIntermediateDirectories: true)
        try Data(dailyNotes.utf8).write(to: configDirectory.appendingPathComponent("daily-notes.json"))
        if let template {
            let templateDirectory = vault.appendingPathComponent("Templates", isDirectory: true)
            try FileManager.default.createDirectory(at: templateDirectory, withIntermediateDirectories: true)
            try Data(template.utf8).write(to: templateDirectory.appendingPathComponent("daily.md"))
        }
        return vault
    }
}