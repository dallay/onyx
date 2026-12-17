import Foundation
import KotlinModules
import XCTest
@testable import app

@MainActor
final class GraphDrawingTests: XCTestCase {
    func testTypedNodesRenderMetadataAndOnlyNotesCanOpen() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let support = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer {
            try? FileManager.default.removeItem(at: vault)
            try? FileManager.default.removeItem(at: support)
        }
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\nid: alpha\ntitle: Alpha\ntags: [saas]\n---\n\n[[Beta]] ![[assets/map.png]] [[Missing]]\n".utf8)
            .write(to: vault.appendingPathComponent("Alpha.md"))
        try Data("---\nid: beta\ntitle: Beta\n---\n\nTarget.\n".utf8)
            .write(to: vault.appendingPathComponent("Beta.md"))
        let assets = vault.appendingPathComponent("assets", isDirectory: true)
        try FileManager.default.createDirectory(at: assets, withIntermediateDirectories: true)
        try Data("fixture".utf8).write(to: assets.appendingPathComponent("map.png"))

        let model = OnyxModel(documentsDirectory: support)
        await model.openVault(at: vault.path)
        let alpha = try XCTUnwrap(model.notes.first { $0.path == "Alpha.md" })
        await model.select(alpha)
        await model.showGraph()

        let picture: LocalNoteGraph = try XCTUnwrap(model.graph)
        let drawing = GraphDrawing(picture: picture)
        XCTAssertTrue(picture.nodes.contains { !$0.openable })
        for node in picture.nodes {
            let rendered: GraphNode = try XCTUnwrap(drawing.nodes.first { $0.id == node.key })
            XCTAssertEqual(node.title, rendered.label)
            XCTAssertEqual(node.styleKey, rendered.styleKey)
            XCTAssertEqual(node.detail, rendered.detail)
            XCTAssertEqual(node.openable, drawing.openableNote(id: node.key) != nil)
        }
        await model.closeVault()
    }
}