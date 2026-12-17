import Foundation
import XCTest
@testable import app

@MainActor
final class LocalGraphQueryTests: XCTestCase {
    func testLocalFiltersAndColorGroupsUseSharedProjectionAndKeepLastValidPicture() async throws {
        let vault = try makeVault()
        let support = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer {
            try? FileManager.default.removeItem(at: vault)
            try? FileManager.default.removeItem(at: support)
        }
        let model = OnyxModel(applicationSupportDirectory: support)

        await model.openVault(at: vault.path)
        let alpha = try XCTUnwrap(model.notes.first { $0.path == "Alpha.md" })
        await model.select(alpha)
        await model.showGraph()

        let group = IOSGraphColorGroup(id: "shared-tag", query: "tag:shared", color: "palette-2")
        var filters = IOSGraphFilters(showAttachments: true, showTags: true)
        filters.colorGroups = [group]
        await model.updateLocalGraphFilters(filters)

        let groupedGraph = try XCTUnwrap(model.graph)
        XCTAssertTrue(groupedGraph.nodes.contains { $0.type == .tag })
        XCTAssertTrue(groupedGraph.nodes.contains { $0.type == .attachment })
        XCTAssertEqual(
            groupedGraph.nodes.first { $0.note?.path == "Beta.md" }?.styleKey,
            "group:palette-2")

        filters.searchQuery = "line:needle"
        await model.updateLocalGraphFilters(filters)
        XCTAssertTrue(model.graph?.nodes.contains { $0.note?.path == "Beta.md" } == true)
        let lastValidGraph = try XCTUnwrap(model.graph)

        filters.searchQuery = "line:/[/"
        await model.updateLocalGraphFilters(filters)

        XCTAssertNotNil(model.localGraphQueryErrors["line:/[/"])
        XCTAssertEqual(lastValidGraph, model.graph)
        await model.closeVault()
    }

    private func makeVault() throws -> URL {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try write(
            "Alpha.md",
            "---\nid: alpha\ntitle: Alpha\ntags: [shared]\n---\n\n[[Beta]] ![[assets/map.png]] [[Missing]]\n",
            to: vault)
        try write(
            "Beta.md",
            "---\nid: beta\ntitle: Beta\ntags: [shared]\n---\n\nneedle [[Gamma]]\n",
            to: vault)
        try write("Gamma.md", "---\nid: gamma\ntitle: Gamma\n---\n\nEnd.\n", to: vault)
        try write("Incoming.md", "---\nid: incoming\ntitle: Incoming\n---\n\n[[Alpha]]\n", to: vault)
        try write("Sibling.md", "---\nid: sibling\ntitle: Sibling\ntags: [shared]\n---\n\nNo link.\n", to: vault)
        try write("assets/map.png", "image fixture", to: vault)
        return vault
    }

    private func write(_ path: String, _ contents: String, to vault: URL) throws {
        let file = vault.appendingPathComponent(path)
        try FileManager.default.createDirectory(
            at: file.deletingLastPathComponent(),
            withIntermediateDirectories: true)
        try Data(contents.utf8).write(to: file)
    }
}