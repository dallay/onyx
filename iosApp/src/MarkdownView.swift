import SwiftUI

/// Draws a note body from the blocks `parseMarkdown` produced.
///
/// Every block gets the shape it was written in: headings at their level's size, bullets and
/// numbers in a gutter, fenced code on its own monospaced surface, a quoted run behind a bar, a
/// rule for a thematic break, and a table column by column. Inline spans become styled text, and a
/// `[[wikilink]]` becomes tappable only when `isResolved` says the vault has that note: a dangling
/// target keeps the secondary colour and a dotted underline, and goes nowhere.
struct MarkdownBodyView: View {
    let blocks: [NoteBlock]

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
        switch block {
        case let .heading(level, spans):
            return AnyView(
                Text(text(for: spans))
                    .font(headingFont(level))
                    .fontWeight(level <= 2 ? .bold : .semibold)
                    .padding(.top, level <= 2 ? 8 : 2))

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
