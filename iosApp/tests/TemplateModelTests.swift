import Foundation
import XCTest
@testable import app

@MainActor
final class TemplateModelTests: XCTestCase {
    func testReadFailurePreservesDraftAndSelectionAndInsertionDoesNotSaveNote() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let templateFolder = vault.appendingPathComponent("Templates", isDirectory: true)
        let noteURL = vault.appendingPathComponent("note.md")
        let templateURL = templateFolder.appendingPathComponent("closing.md")
        try FileManager.default.createDirectory(at: templateFolder, withIntermediateDirectories: true)
        try Data("# Draft\n\nBody 🧠\n".utf8).write(to: noteURL)
        try Data("From {{title}} 🌱".utf8).write(to: templateURL)
        defer { try? FileManager.default.removeItem(at: vault) }

        let model = OnyxModel()
        await model.openVault(at: vault.path)
        let note = try XCTUnwrap(model.notes.first)
        await model.select(note)
        model.startEdit()
        await model.loadTemplates()

        XCTAssertEqual(model.templatePaths, ["Templates/closing.md"])
        let originalFile = try Data(contentsOf: noteURL)
        let originalDraft = model.draft
        let inserted = try await model.insertTemplate("Templates/closing.md")

        XCTAssertTrue(inserted)
        XCTAssertEqual(model.draft, originalDraft + "From \(model.editedTitle) 🌱")
        XCTAssertEqual(
            model.draftSelection,
            NSRange(location: (model.draft as NSString).length, length: 0))
        XCTAssertEqual(try Data(contentsOf: noteURL), originalFile)

        let draftBeforeReadFailure = model.draft
        let selectionBeforeReadFailure = NSRange(location: 0, length: 2)
        model.draftSelection = selectionBeforeReadFailure
        try FileManager.default.removeItem(at: templateURL)
        let insertedAfterReadFailure = try await model.insertTemplate("Templates/closing.md")

        XCTAssertFalse(insertedAfterReadFailure)
        XCTAssertEqual(model.draft, draftBeforeReadFailure)
        XCTAssertEqual(model.draftSelection, selectionBeforeReadFailure)
        XCTAssertNotNil(model.templateError)
        XCTAssertEqual(try Data(contentsOf: noteURL), originalFile)

        model.cancelEdit()
        await model.closeVault()
    }

    func testConcurrentTemplateInsertionInsertsOnlyOneCopy() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let templateFolder = vault.appendingPathComponent("Templates", isDirectory: true)
        let noteURL = vault.appendingPathComponent("note.md")
        let templateURL = templateFolder.appendingPathComponent("closing.md")
        try FileManager.default.createDirectory(at: templateFolder, withIntermediateDirectories: true)
        try Data("# Draft\n\nBody 🧠\n".utf8).write(to: noteURL)
        try Data("From {{title}} 🌱".utf8).write(to: templateURL)
        defer { try? FileManager.default.removeItem(at: vault) }

        let model = OnyxModel()
        await model.openVault(at: vault.path)
        let note = try XCTUnwrap(model.notes.first)
        await model.select(note)
        model.startEdit()

        let originalDraft = model.draft
        async let firstInsertion = try await model.insertTemplate("Templates/closing.md")
        async let secondInsertion = try await model.insertTemplate("Templates/closing.md")
        let insertionResults = try await [firstInsertion, secondInsertion]

        XCTAssertEqual(insertionResults.filter { $0 }.count, 1)
        XCTAssertEqual(model.draft, originalDraft + "From \(model.editedTitle) 🌱")

        model.cancelEdit()
        await model.closeVault()
    }

    func testCancelledTemplateInsertionPreservesDraftAndSelection() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let noteURL = vault.appendingPathComponent("note.md")
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("# Draft\n\nBody 🧠\n".utf8).write(to: noteURL)
        defer { try? FileManager.default.removeItem(at: vault) }

        let model = OnyxModel()
        await model.openVault(at: vault.path)
        let note = try XCTUnwrap(model.notes.first)
        await model.select(note)
        model.startEdit()

        let originalDraft = model.draft
        let originalSelection = NSRange(location: 1, length: 2)
        model.draftSelection = originalSelection
        let insertion = Task { @MainActor in
            withUnsafeCurrentTask { $0?.cancel() }
            try await model.insertTemplate("Templates/closing.md")
        }

        do {
            _ = try await insertion.value
            XCTFail("Expected template insertion to propagate cancellation.")
        } catch is CancellationError {
        }

        XCTAssertFalse(model.templateReading)
        XCTAssertEqual(model.draft, originalDraft)
        XCTAssertEqual(model.draftSelection, originalSelection)

        model.cancelEdit()
        await model.closeVault()
    }
}