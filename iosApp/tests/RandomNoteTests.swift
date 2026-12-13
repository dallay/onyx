import Foundation
import XCTest
@testable import app

final class RandomNoteTests: XCTestCase {
    func testChooserMapsEachInjectedIndexToItsNote() {
        let notes = [
            NoteSummary(title: "First", kind: "Note", path: "first.md", tags: []),
            NoteSummary(title: "Second", kind: "Note", path: "second.md", tags: []),
            NoteSummary(title: "Third", kind: "Note", path: "third.md", tags: []),
        ]

        for index in notes.indices {
            var bound: Int?
            let selected = chooseRandomNote(from: notes) { upperBound in
                bound = upperBound
                return index
            }

            XCTAssertEqual(selected, notes[index])
            XCTAssertEqual(bound, notes.count)
        }
    }

    func testChooserDoesNotRequestAnIndexForAnEmptyVault() {
        var indexRequested = false

        let selected = chooseRandomNote(from: [NoteSummary]()) { _ in
            indexRequested = true
            return 0
        }

        XCTAssertNil(selected)
        XCTAssertFalse(indexRequested)
    }
}

@MainActor
final class RandomNoteModelTests: XCTestCase {
    func testOpenRandomNoteUsesModelSelectionForTheChosenMarkdownNote() async throws {
        let vault = try makeVault(with: [
            ("first.md", "# First\n\nFirst body."),
            ("second.md", "# Second\n\nSecond body."),
            ("ignored.txt", "Not a Markdown note."),
        ])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let notes = model.notes
        XCTAssertEqual(notes.map(\.title), ["first", "second"])

        await model.openRandomNote(nextIndex: { upperBound in
            XCTAssertEqual(upperBound, notes.count)
            return 1
        })

        XCTAssertEqual(model.selected, notes[1])
        XCTAssertEqual(model.note?.path, notes[1].path)
        await model.closeVault()
    }

    func testOpenRandomNoteAllowsTheCurrentNoteAndDoesNotDuplicateItsTab() async throws {
        let vault = try makeVault(with: [
            ("first.md", "# First\n\nFirst body."),
            ("second.md", "# Second\n\nSecond body."),
        ])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let current = try XCTUnwrap(model.notes.first)
        await model.select(current)
        let shown = model.note

        await model.openRandomNote(nextIndex: { upperBound in
            XCTAssertEqual(upperBound, model.notes.count)
            return 0
        })

        XCTAssertEqual(model.selected, current)
        XCTAssertEqual(model.note, shown)
        await model.closeVault()
    }

    func testOpenRandomNoteLeavesAnEmptyVaultUnchangedWithoutRequestingAnIndex() async throws {
        let vault = try makeVault(with: [("ignored.txt", "Not a Markdown note.")])
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()
        var indexRequested = false

        await model.openVault(at: vault.path)
        XCTAssertTrue(model.notes.isEmpty)
        let originalError = model.error

        await model.openRandomNote(nextIndex: { _ in
            indexRequested = true
            return 0
        })

        XCTAssertFalse(indexRequested)
        XCTAssertNil(model.selected)
        XCTAssertNil(model.note)
        XCTAssertEqual(model.error, originalError)
        await model.closeVault()
    }

    private func makeVault(with files: [(String, String)]) throws -> URL {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        for (name, contents) in files {
            try Data(contents.utf8).write(to: vault.appendingPathComponent(name))
        }
        return vault
    }
}