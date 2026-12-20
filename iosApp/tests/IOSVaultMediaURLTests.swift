import XCTest
@testable import app

final class IOSVaultMediaURLTests: XCTestCase {
    func testResolvesRegularFileInsideVault() throws {
        let temporary = try temporaryDirectory()
        let vault = temporary.appendingPathComponent("vault", isDirectory: true)
        let attachment = vault.appendingPathComponent("Media/demo.mp4")
        try FileManager.default.createDirectory(
            at: attachment.deletingLastPathComponent(),
            withIntermediateDirectories: true)
        try Data("media".utf8).write(to: attachment)

        XCTAssertEqual(
            IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: "Media/demo.mp4"),
            attachment.resolvingSymlinksInPath().standardizedFileURL)
    }

    func testRejectsPathTraversalAndAbsolutePaths() throws {
        let temporary = try temporaryDirectory()
        let vault = temporary.appendingPathComponent("vault", isDirectory: true)
        let outside = temporary.appendingPathComponent("outside.mp4")
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("media".utf8).write(to: outside)

        XCTAssertNil(IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: "../outside.mp4"))
        XCTAssertNil(IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: outside.path))
    }

    func testRejectsSymlinkThatLeavesVault() throws {
        let temporary = try temporaryDirectory()
        let vault = temporary.appendingPathComponent("vault", isDirectory: true)
        let outside = temporary.appendingPathComponent("outside.mp4")
        let link = vault.appendingPathComponent("linked.mp4")
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("media".utf8).write(to: outside)
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: outside)

        XCTAssertNil(IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: "linked.mp4"))
    }

    func testRejectsDirectoriesAndMissingFiles() throws {
        let temporary = try temporaryDirectory()
        let vault = temporary.appendingPathComponent("vault", isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)

        XCTAssertNil(IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: "."))
        XCTAssertNil(IOSVaultMediaURL.resolve(vaultRoot: vault, relativePath: "missing.mp4"))
    }

    private func temporaryDirectory() throws -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("onyx-media-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }
}