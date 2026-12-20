import XCTest
@testable import app

@MainActor
final class NoteBodyModeTests: XCTestCase {
    func testChangingEditorModePreservesTheDraftAndRequiresConfirmationToRead() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: vault) }
        try Data("---\ntitle: First\n---\n\nOriginal body.\n".utf8)
            .write(to: vault.appendingPathComponent("first.md"))
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let note = try XCTUnwrap(model.notes.first)
        await model.select(note)

        XCTAssertEqual(model.noteBodyMode, .read)
        XCTAssertTrue(model.selectNoteBodyMode(.livePreview))
        model.draft = "Changed body.\n"
        model.draftSelection = NSRange(location: 7, length: 0)

        XCTAssertTrue(model.selectNoteBodyMode(.source))
        XCTAssertEqual(model.noteBodyMode, .source)
        XCTAssertEqual(model.draft, "Changed body.\n")
        XCTAssertEqual(model.draftSelection, NSRange(location: 7, length: 0))
        XCTAssertFalse(model.selectNoteBodyMode(.read))
        XCTAssertTrue(model.editing)

        model.cancelEdit()

        XCTAssertEqual(model.noteBodyMode, .read)
        XCTAssertFalse(model.editing)
        XCTAssertEqual(model.note?.body, "Original body.\n")
        await model.closeVault()
    }
}