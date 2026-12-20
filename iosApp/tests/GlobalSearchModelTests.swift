import Foundation
import XCTest
@testable import app

@MainActor
final class GlobalSearchModelTests: XCTestCase {
    func testGlobalSearchReturnsTypedMatchesWithoutChangingSelectedNote() async throws {
        let vault = try makeVault()
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let selected = try XCTUnwrap(model.notes.first { $0.path == "Journal/Weekly.md" })
        await model.select(selected)

        await model.globalSearch("tag:saas")

        XCTAssertEqual(model.globalSearchResults.map(\.path), ["Projects/Release plan.md"])
        let hit = try XCTUnwrap(model.globalSearchResults.first)
        XCTAssertEqual(hit.title, "Release Plan")
        XCTAssertEqual(hit.type, "note")
        XCTAssertEqual(hit.snippets.map(\.text), ["Review the staged release notes. #saas"])
        XCTAssertEqual(hit.snippets.map(\.line), [5])
        XCTAssertEqual(model.selected?.path, selected.path)
        XCTAssertNil(model.globalSearchError)
        XCTAssertFalse(model.globalSearchBusy)
        await model.closeVault()
    }

    func testEmptyGlobalSearchClearsResultsAndInvalidQueryShowsAnError() async throws {
        let vault = try makeVault()
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()
        await model.openVault(at: vault.path)

        await model.globalSearch("tag:saas")
        XCTAssertFalse(model.globalSearchResults.isEmpty)

        await model.globalSearch(" ")
        XCTAssertTrue(model.globalSearchResults.isEmpty)
        XCTAssertNil(model.globalSearchError)

        await model.globalSearch("tag:")
        XCTAssertTrue(model.globalSearchResults.isEmpty)
        XCTAssertNotNil(model.globalSearchError)
        XCTAssertFalse(model.globalSearchBusy)
        await model.closeVault()
    }

    private func makeVault() throws -> URL {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-global-search-\(UUID().uuidString)", isDirectory: true)
        let releasePlan = vault.appendingPathComponent("Projects/Release plan.md")
        let weeklyReview = vault.appendingPathComponent("Journal/Weekly.md")
        try FileManager.default.createDirectory(
            at: releasePlan.deletingLastPathComponent(),
            withIntermediateDirectories: true)
        try FileManager.default.createDirectory(
            at: weeklyReview.deletingLastPathComponent(),
            withIntermediateDirectories: true)
        try Data("---\ntitle: Release Plan\ntags: [saas]\n---\n\nReview the staged release notes. #saas\n".utf8)
            .write(to: releasePlan)
        try Data("---\ntitle: Weekly Review\n---\n\nTrack launch tasks and follow up on blockers.\n".utf8)
            .write(to: weeklyReview)
        return vault
    }
}