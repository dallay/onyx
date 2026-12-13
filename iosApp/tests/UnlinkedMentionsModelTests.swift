import Foundation
import XCTest
@testable import app

@MainActor
final class UnlinkedMentionsModelTests: XCTestCase {
    func testSelectionLoadsUnlinkedMentionsSeparatelyFromBacklinks() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: North Star\naliases:\n  - Polaris\n---\nTarget.\n".utf8)
            .write(to: vault.appendingPathComponent("target.md"))
        try Data("Polaris guides sailors.\n".utf8)
            .write(to: vault.appendingPathComponent("alias.md"))
        try Data("[[North Star]] is linked.\n".utf8)
            .write(to: vault.appendingPathComponent("linked.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "North Star" })
        await model.select(target)

        XCTAssertEqual(model.unlinkedMentions.map(\.source.path), ["alias.md"])
        XCTAssertEqual(model.unlinkedMentions.map(\.term), ["Polaris"])
        XCTAssertEqual(model.backlinks.map(\.source.path), ["linked.md"])
        XCTAssertNil(model.unlinkedMentionsError)
        XCTAssertFalse(model.unlinkedMentionsLoading)
        await model.closeVault()
    }

    func testOutlineUsesSourceLinesAndJumpRequestTargetsTheSelectedNote() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Outline\n---\n# Alpha\n\n## Beta\n".utf8)
            .write(to: vault.appendingPathComponent("outline.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Outline" })
        await model.select(target)

        XCTAssertEqual(model.outlineHeadings, [
            NoteOutlineHeading(level: 1, title: "Alpha", line: 0),
            NoteOutlineHeading(level: 2, title: "Beta", line: 2),
        ])
        model.jumpToHeading(line: 2)
        XCTAssertEqual(model.outlineJumpRequest?.path, "outline.md")
        XCTAssertEqual(model.outlineJumpRequest?.line, 2)
        await model.closeVault()
    }

    func testMovingAnOutlineSectionPersistsTheNewBodyOrder() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Outline\n---\n# First\nFirst body.\n\n# Second\nSecond body.\n".utf8)
            .write(to: vault.appendingPathComponent("outline.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Outline" })
        await model.select(target)
        await model.moveOutlineHeading(fromLine: 0, toLine: 3)

        XCTAssertEqual(model.note?.body, "# Second\nSecond body.\n\n# First\nFirst body.\n")
        XCTAssertEqual(model.outlineHeadings.map(\.title), ["Second", "First"])
        let source = try String(contentsOf: vault.appendingPathComponent("outline.md"), encoding: .utf8)
        XCTAssertTrue(source.hasSuffix("# Second\nSecond body.\n\n# First\nFirst body.\n"), source)
        await model.closeVault()
    }

    func testSlashCommandFormatsTheDraftAndRemovesItsTriggerToken() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Draft\n---\nBody.\n".utf8)
            .write(to: vault.appendingPathComponent("draft.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Draft" })
        await model.select(target)
        model.startEdit()
        model.draft = "Before /tbo"
        model.draftSelection = NSRange(location: (model.draft as NSString).length, length: 0)
        model.updateSlashCommandContext()

        let bold = try XCTUnwrap(model.slashCommandResults.first { $0 == "editor.bold" })
        XCTAssertFalse(model.runSlashCommand(bold))
        XCTAssertEqual(model.draft, "Before ****")
        XCTAssertEqual(model.draftSelection, NSRange(location: 9, length: 0))
        XCTAssertNil(model.slashCommandContext)
        model.cancelEdit()
        await model.closeVault()
    }

    func testZkPrefixerUsesItsTemplateAndAddsAUniqueSuffix() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let templates = vault.appendingPathComponent("Templates", isDirectory: true)
        try FileManager.default.createDirectory(at: templates, withIntermediateDirectories: true)
        try Data("Created {{title}}.\n".utf8)
            .write(to: templates.appendingPathComponent("Zettel.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        await model.saveZkPrefixerConfiguration(
            ZkPrefixerConfiguration(format: "YYYY", template: "Templates/Zettel.md"))
        XCTAssertNil(model.zkPrefixerError)

        await model.openZettel()
        let first = try XCTUnwrap(model.note)
        XCTAssertEqual(first.body, "Created \(first.title).\n")
        await model.openZettel()

        XCTAssertEqual(model.note?.title, "\(first.title)-1")
        XCTAssertEqual(model.note?.body, "Created \(first.title)-1.\n")
        await model.closeVault()
    }

    func testSlideDeckIgnoresHorizontalRulesInsideFencedCode() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        let source = "---\ntitle: Slides\n---\n# One\nFirst.\n---\n# Two\n```md\n---\n```\nSecond.\n"
        try Data(source.utf8).write(to: vault.appendingPathComponent("slides.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Slides" })
        await model.select(target)

        XCTAssertEqual(model.slideDeck, [
            "# One\nFirst.",
            "# Two\n```md\n---\n```\nSecond.",
        ])
        await model.closeVault()
    }

    func testEmbeddedNoteResolvesItsHeadingWithoutChangingTheSelectedNote() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Host\n---\n![[Embedded#Section]]\n".utf8)
            .write(to: vault.appendingPathComponent("host.md"))
        try Data("---\ntitle: Embedded\n---\n# Intro\nIntro text.\n\n## Section\nEmbedded body.\n".utf8)
            .write(to: vault.appendingPathComponent("embedded.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let host = try XCTUnwrap(model.notes.first { $0.title == "Host" })
        await model.select(host)
        let resolved = try XCTUnwrap(model.resolveEmbedTarget("Embedded"))
        XCTAssertEqual(resolved.kind, "note")
        XCTAssertEqual(resolved.path, "embedded.md")

        let embeddedValue = await model.embeddedNote(path: resolved.path)
        let embedded = try XCTUnwrap(embeddedValue)
        let blockValue = await model.embeddedBlocks(embedded.body, heading: "Section", blockId: nil)
        let blocks = try XCTUnwrap(blockValue)
        XCTAssertEqual(blocks, [
            .heading(level: 2, spans: [.text("Section")], line: 3),
            .paragraph([.text("Embedded body.")]),
        ])
        XCTAssertEqual(model.selected?.path, host.path)
        await model.closeVault()
    }

    func testAudioAttachmentLinkUsesSharedPathValidationAndPreservesTheTextSelection() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Audio host\n---\nBody.\n".utf8)
            .write(to: vault.appendingPathComponent("host.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Audio host" })
        await model.select(target)
        model.startEdit()
        model.draft = "Before after"
        model.draftSelection = NSRange(location: 7, length: 0)

        XCTAssertTrue(model.insertAudioAttachmentLink("Audio/Recording.wav"))
        XCTAssertEqual(model.draft, "Before ![[Audio/Recording.wav]]after")
        XCTAssertFalse(model.insertAudioAttachmentLink("../outside.wav"))
        model.cancelEdit()
        await model.closeVault()
    }

    func testAudioAttachmentLinkRequiresAVaultRelativeWavPath() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: Audio host\n---\nBody.\n".utf8)
            .write(to: vault.appendingPathComponent("host.md"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let target = try XCTUnwrap(model.notes.first { $0.title == "Audio host" })
        await model.select(target)
        model.startEdit()
        model.draft = "Before after"
        model.draftSelection = NSRange(location: 7, length: 0)

        XCTAssertTrue(model.insertAudioAttachmentLink("Audio/Recording.wav"))
        XCTAssertEqual(model.draft, "Before ![[Audio/Recording.wav]]after")
        XCTAssertFalse(model.insertAudioAttachmentLink("../outside.wav"))
        model.cancelEdit()
        await model.closeVault()
    }

    func testWorkspaceSnapshotRestoresNavigationStackAndStarredFilter() async throws {
        let vault = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: vault, withIntermediateDirectories: true)
        try Data("---\ntitle: First\n---\nFirst.\n".utf8).write(to: vault.appendingPathComponent("first.md"))
        try Data("---\ntitle: Second\n---\nSecond.\n".utf8).write(to: vault.appendingPathComponent("second.md"))
        let onyx = vault.appendingPathComponent(".onyx", isDirectory: true)
        try FileManager.default.createDirectory(at: onyx, withIntermediateDirectories: true)
        try Data("[\"second.md\"]".utf8).write(to: onyx.appendingPathComponent("starred.json"))
        defer { try? FileManager.default.removeItem(at: vault) }
        let model = OnyxModel()

        await model.openVault(at: vault.path)
        let first = try XCTUnwrap(model.notes.first { $0.path == "first.md" })
        let second = try XCTUnwrap(model.notes.first { $0.path == "second.md" })
        await model.select(first)
        await model.select(second)
        model.toggleStarredFilter()
        model.saveWorkspace(navigationPath: [first, second])

        model.toggleStarredFilter()
        await model.select(first)
        let restored = await model.restoreWorkspace()

        XCTAssertEqual(restored?.map(\.path), ["first.md", "second.md"])
        XCTAssertEqual(model.selected?.path, "second.md")
        XCTAssertTrue(model.starredOnly)
        XCTAssertEqual(model.workspaceNotice, "Workspace restored.")
        await model.closeVault()
    }

    func testImportVaultCopiesFilesIntoDocumentsWithoutChangingTheSource() async throws {
        let source = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let documents = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: source, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: documents, withIntermediateDirectories: true)
        let contents = "---\ntitle: External\n---\nSource body.\n"
        try Data(contents.utf8).write(to: source.appendingPathComponent("external.md"))
        defer {
            try? FileManager.default.removeItem(at: source)
            try? FileManager.default.removeItem(at: documents)
        }
        let model = OnyxModel(documentsDirectory: documents)

        await model.importVault(from: source)

        XCTAssertTrue(model.isOpen, model.error ?? "vault did not open")
        XCTAssertEqual(model.notes.map(\.title), ["External"])
        XCTAssertEqual(try String(contentsOf: source.appendingPathComponent("external.md"), encoding: .utf8), contents)
        let copied = URL(fileURLWithPath: model.vaultPath).appendingPathComponent("external.md")
        XCTAssertEqual(try String(contentsOf: copied, encoding: .utf8), contents)
        XCTAssertTrue(copied.path.hasPrefix(documents.appendingPathComponent("Imported Vaults").path))
        await model.closeVault()
    }
}