import SwiftUI
import KotlinModules
import ImageIO
import UIKit

private let MAX_REMOTE_IMAGE_BYTES = 5 * 1024 * 1024
private let REMOTE_IMAGE_EXTENSIONS: Set<String> = ["png", "jpg", "jpeg", "gif", "webp", "bmp"]

/// Draws a note body from the blocks `parseMarkdown` produced.
///
/// Every block gets the shape it was written in: headings at their level's size, bullets and
/// numbers in a gutter, fenced code on its own monospaced surface, a quoted run behind a bar, a
/// rule for a thematic break, and a table column by column. Inline spans become styled text, and a
/// `[[wikilink]]` becomes tappable only when `isResolved` says the vault has that note: a dangling
/// target keeps the secondary colour and a dotted underline, and goes nowhere.
struct MarkdownBodyView: View {
    var model: OnyxModel? = nil
    let blocks: [NoteBlock]
    var chain: [String] = []

    /// Whether the vault has the note a `[[wikilink]]` names.
    let isResolved: (String) -> Bool

    /// Selects the note a resolved `[[wikilink]]` names.
    let open: (String) -> Void

    /// The scheme a wikilink run carries into `openURL`; it never leaves the app.
    private static let scheme = "onyx-note"

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { entry in
                blockView(entry.element)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .environment(
            \.openURL,
            OpenURLAction { url in
                guard let target = Self.wikiTarget(of: url) else { return .systemAction }
                guard isResolved(target) else { return .discarded }
                open(target)
                return .handled
            })
    }

    // MARK: - Blocks

    /// One block, type-erased because a quote draws its inner blocks through this same function.
    private func blockView(_ block: NoteBlock) -> AnyView {
        if case let .paragraph(spans) = block, spans.count == 1 {
            if case let .image(alt, target) = spans[0], isRemoteImageAddress(target) {
                return AnyView(RemoteMarkdownImage(alt: alt, address: target))
            }
            if case let .embed(target, _, label) = spans[0], isRemoteImageAddress(target) {
                return AnyView(RemoteMarkdownImage(alt: label ?? "", address: target))
            }
        }
        if let model,
           case let .paragraph(spans) = block,
           spans.count == 1,
           case let .embed(target, heading, _) = spans[0]
        {
            return AnyView(
                EmbeddedNoteView(
                    model: model,
                    target: target,
                    heading: heading,
                    chain: chain,
                    isResolved: isResolved,
                    open: open))
        }
        switch block {
        case let .heading(level, spans, line):
            return AnyView(
                Text(text(for: spans))
                    .font(headingFont(level))
                    .fontWeight(level <= 2 ? .bold : .semibold)
                    .padding(.top, level <= 2 ? 8 : 2)
                    .id(line))

        case let .paragraph(spans):
            return AnyView(
                Text(text(for: spans))
                    .font(.body)
                    .lineSpacing(4))

        case let .bulletList(items):
            return AnyView(listView(items, marker: { _ in "\u{2022}" }))

        case let .orderedList(start, items):
            return AnyView(listView(items, marker: { "\(start + $0)." }))

        case let .code(info, code):
            return AnyView(codeView(info: info, code: code))

        case let .quote(inner):
            return AnyView(quoteView(inner))

        case let .table(header, rows):
            return AnyView(tableView(header: header, rows: rows))

        case .rule:
            return AnyView(Divider().padding(.vertical, 4))
        }
    }

    private func headingFont(_ level: Int) -> Font {
        switch level {
        case 1: return .title
        case 2: return .title2
        case 3: return .title3
        case 4: return .headline
        default: return .subheadline
        }
    }

    private func listView(_ items: [[NoteSpan]], marker: @escaping (Int) -> String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(Array(items.enumerated()), id: \.offset) { entry in
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text(marker(entry.offset))
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .frame(minWidth: 22, alignment: .trailing)
                    Text(text(for: entry.element))
                        .font(.body)
                        .lineSpacing(4)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func codeView(info: String, code: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if !info.isEmpty {
                Text(info)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                Text(code)
                    .font(.system(.callout, design: .monospaced))
                    .textSelection(.enabled)
                    .fixedSize(horizontal: true, vertical: false)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 8)
                .fill(Color(.secondarySystemBackground)))
    }

    private func quoteView(_ inner: [NoteBlock]) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Rectangle()
                .fill(Color(.systemGray4))
                .frame(width: 3)
            VStack(alignment: .leading, spacing: 10) {
                ForEach(Array(inner.enumerated()), id: \.offset) { entry in
                    blockView(entry.element)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func tableView(header: [[NoteSpan]], rows: [[[NoteSpan]]]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            tableRow(header, isHeader: true)
                .padding(.vertical, 6)
            Divider()
            ForEach(Array(rows.enumerated()), id: \.offset) { entry in
                tableRow(entry.element, isHeader: false)
                    .padding(.vertical, 6)
                if entry.offset < rows.count - 1 {
                    Divider()
                }
            }
        }
        .padding(.horizontal, 10)
        .overlay(
            RoundedRectangle(cornerRadius: 6)
                .stroke(Color(.systemGray5)))
    }

    private func tableRow(_ cells: [[NoteSpan]], isHeader: Bool) -> some View {
        HStack(alignment: .top, spacing: 10) {
            ForEach(Array(cells.enumerated()), id: \.offset) { entry in
                Text(text(for: entry.element))
                    .font(.callout)
                    .fontWeight(isHeader ? .semibold : .regular)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - Inline spans

    /// The attributed text of one run of spans.
    private func text(for spans: [NoteSpan]) -> AttributedString {
        var result = AttributedString()
        append(spans, to: &result, intents: [])
        return result
    }

    private func append(
        _ spans: [NoteSpan],
        to result: inout AttributedString,
        intents: InlinePresentationIntent
    ) {
        for span in spans {
            switch span {
            case let .text(value):
                result += run(value, intents: intents)

            case let .strong(inner):
                append(inner, to: &result, intents: intents.union(.stronglyEmphasized))

            case let .emphasis(inner):
                append(inner, to: &result, intents: intents.union(.emphasized))

            case let .code(value):
                result += run(value, intents: intents.union(.code))

            case let .wikiLink(target, label):
                var attributed = run(label, intents: intents)
                if isResolved(target), let url = Self.wikiURL(for: target) {
                    attributed[AttributeScopes.FoundationAttributes.LinkAttribute.self] = url
                    attributed[AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute.self] = .single
                } else {
                    // No link at all: the tap has nowhere to go, and the run says so visually.
                    attributed[AttributeScopes.SwiftUIAttributes.ForegroundColorAttribute.self] =
                        Color.secondary
                    attributed[AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute.self] =
                        Text.LineStyle(pattern: .dot)
                }
                result += attributed

            case let .link(label, target):
                var attributed = run(label, intents: intents)
                if let url = URL(string: target) {
                    attributed[AttributeScopes.FoundationAttributes.LinkAttribute.self] = url
                    attributed[AttributeScopes.SwiftUIAttributes.UnderlineStyleAttribute.self] = .single
                }
                result += attributed

            case let .embed(target, _, label):
                result += run(label ?? "![[\(target)]]", intents: intents)

            case let .image(alt, target):
                result += run(alt.isEmpty ? target : alt, intents: intents)
            }
        }
    }

    private func run(_ text: String, intents: InlinePresentationIntent) -> AttributedString {
        var run = AttributedString(text)
        if !intents.isEmpty {
            run[AttributeScopes.FoundationAttributes.InlinePresentationIntentAttribute.self] = intents
        }
        return run
    }

    // MARK: - The wikilink URL

    /// The URL a resolved `[[wikilink]]` carries, which `openURL` turns back into a selection.
    private static func wikiURL(for target: String) -> URL? {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-._~"))
        guard let encoded = target.addingPercentEncoding(withAllowedCharacters: allowed) else {
            return nil
        }
        return URL(string: "\(scheme)://note/\(encoded)")
    }

    /// The wikilink target a URL carries, or `nil` when the URL belongs to something else.
    private static func wikiTarget(of url: URL) -> String? {
        guard url.scheme == scheme else { return nil }
        let raw = url.lastPathComponent
        return raw.removingPercentEncoding ?? raw
    }
}

private struct EmbeddedNoteView: View {
    @ObservedObject var model: OnyxModel
    let target: String
    let heading: String?
    let chain: [String]
    let isResolved: (String) -> Bool
    let open: (String) -> Void

    @State private var blocks: [NoteBlock] = []
    @State private var loading = true
    @State private var unavailable = false

    private var resolved: MarkdownEmbedTarget? { model.resolveEmbedTarget(target) }
    private var transclusionStatus: String? {
        guard let resolved, resolved.kind == "note" else { return nil }
        return MarkdownKt.markdownTransclusionVerdict(chain: chain, targetPath: resolved.path)
    }

    var body: some View {
        Group {
            if MarkdownKt.markdownIsRemoteEmbedTarget(target: target) {
                Label("Remote embeds are not loaded on this device.", systemImage: "link")
                    .foregroundStyle(.secondary)
            } else if let resolved {
                switch resolved.kind {
                case "note":
                    switch transclusionStatus {
                    case "cycle":
                        Label("Embed cycle stopped: \(resolved.title ?? resolved.path)", systemImage: "arrow.trianglehead.2.clockwise")
                            .foregroundStyle(.secondary)
                    case "too-deep":
                        Label("Embed depth limit reached.", systemImage: "arrow.down.right.and.arrow.up.left")
                            .foregroundStyle(.secondary)
                    default:
                        if unavailable {
                            Text("Embedded note section unavailable: \(target)")
                                .foregroundStyle(.secondary)
                        } else if loading {
                            ProgressView("Loading embedded note")
                        } else {
                            MarkdownBodyView(
                                model: model,
                                blocks: blocks,
                                chain: chain + [resolved.path],
                                isResolved: isResolved,
                                open: open)
                        }
                    }
                case "file":
                    let vaultRoot = URL(fileURLWithPath: model.vaultPath, isDirectory: true)
                    if let url = IOSVaultMediaURL.resolve(vaultRoot: vaultRoot, relativePath: resolved.path) {
                        switch MarkdownKt.markdownEmbedFileClass(path: resolved.path) {
                        case "image":
                            LocalAttachmentImage(url: url, alt: target)
                        case "audio":
                            IOSMediaPlaybackView(url: url, isVideo: false).id(url)
                        case "video":
                            IOSMediaPlaybackView(url: url, isVideo: true).id(url)
                        default:
                            ShareLink(item: url) {
                                Label("Open or share attachment: \(resolved.path)", systemImage: "paperclip")
                            }
                            .foregroundStyle(.secondary)
                        }
                    } else {
                        Label("Attachment unavailable: \(resolved.path)", systemImage: "exclamationmark.triangle")
                            .foregroundStyle(.secondary)
                    }
                default:
                    Text("Unsupported embed: \(target)")
                        .foregroundStyle(.secondary)
                }
            } else {
                Label("Embed not found: \(target)", systemImage: "questionmark.folder")
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 8))
        .task(id: "\(target)|\(heading ?? "")|\(chain.joined(separator: "/"))") {
            await load()
        }
    }

    @MainActor
    private func load() async {
        guard let resolved,
              resolved.kind == "note",
              transclusionStatus == "render"
        else {
            loading = false
            return
        }
        loading = true
        unavailable = false
        guard let document = await model.embeddedNote(path: resolved.path) else {
            unavailable = true
            loading = false
            return
        }
        guard let parsed = await model.embeddedBlocks(
            document.body,
            heading: heading,
            blockId: resolved.blockId)
        else {
            unavailable = true
            loading = false
            return
        }
        blocks = parsed
        loading = false
    }
}

private struct RemoteMarkdownImage: View {
    let alt: String
    let address: String

    @State private var attempts = 0
    @State private var loading = false
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel(alt.isEmpty ? address : alt)
            } else if loading {
                ProgressView("Loading remote image")
                    .frame(maxWidth: .infinity, minHeight: 44)
            } else if attempts == 0 {
                Button {
                    attempts += 1
                } label: {
                    Label(alt.isEmpty ? "Load remote image" : alt, systemImage: "arrow.down.circle")
                }
            } else if failed {
                Button("Remote image could not be loaded. Tap to retry.") {
                    attempts += 1
                }
            }
        }
        .task(id: attempts) {
            guard attempts > 0 else { return }
            await load()
        }
    }

    private func load() async {
        guard let url = URL(string: address),
              let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme)
        else {
            failed = true
            return
        }
        loading = true
        failed = false
        defer { loading = false }
        do {
            var request = URLRequest(url: url, timeoutInterval: 10)
            request.cachePolicy = .reloadIgnoringLocalCacheData
            let (stream, response) = try await URLSession.shared.bytes(for: request)
            guard let response = response as? HTTPURLResponse,
                  (200...299).contains(response.statusCode),
                  response.mimeType?.lowercased().hasPrefix("image/") == true,
                  response.expectedContentLength <= Int64(MAX_REMOTE_IMAGE_BYTES)
            else {
                failed = true
                return
            }
            var data = Data()
            for try await byte in stream {
                guard data.count < MAX_REMOTE_IMAGE_BYTES else {
                    failed = true
                    return
                }
                data.append(byte)
            }
            let decoded = await Task.detached(priority: .utility) {
                Self.thumbnail(data, maxPixel: 1_600)
            }.value
            if Task.isCancelled { return }
            image = decoded.map(UIImage.init(cgImage:))
            failed = image == nil
        } catch {
            failed = true
        }
    }

    nonisolated private static func thumbnail(_ data: Data, maxPixel: Int) -> CGImage? {
        let sourceOptions = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithData(data as CFData, sourceOptions) else { return nil }
        let thumbnailOptions = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary
        return CGImageSourceCreateThumbnailAtIndex(source, 0, thumbnailOptions)
    }
}

private func isRemoteImageAddress(_ address: String) -> Bool {
    guard let components = URLComponents(string: address),
          let scheme = components.scheme?.lowercased(), ["http", "https"].contains(scheme)
    else { return false }
    let extensionName = (components.path as NSString).pathExtension.lowercased()
    return REMOTE_IMAGE_EXTENSIONS.contains(extensionName)
}

private struct LocalAttachmentImage: View {
    let url: URL
    let alt: String
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel(alt)
            } else {
                Label("Image unavailable: \(alt)", systemImage: "photo")
                    .foregroundStyle(.secondary)
            }
        }
        .task(id: url) {
            let cgImage = await Task.detached(priority: .utility) {
                Self.thumbnail(url: url, maxPixel: 1_600)
            }.value
            image = cgImage.map(UIImage.init(cgImage:))
        }
    }

    nonisolated private static func thumbnail(url: URL, maxPixel: Int) -> CGImage? {
        let options = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithURL(url as CFURL, options) else { return nil }
        let thumbnailOptions = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary
        return CGImageSourceCreateThumbnailAtIndex(source, 0, thumbnailOptions)
    }
}
