import Foundation
import KotlinModules

/// One block of a note body, in the shape SwiftUI draws.
///
/// Kotlin's `MarkdownBlock` is a sealed interface, which Swift sees only as a protocol it has to
/// downcast at every use. This enum is the same model in Swift's own exhaustive form, built once
/// per note from the document `parseMarkdown` returned, so the renderer switches over cases
/// instead of casting.
indirect enum NoteBlock: Hashable, Sendable {
    /// An ATX or Setext heading with the level it was written at and its source line.
    case heading(level: Int, spans: [NoteSpan], line: Int)
    /// A run of body text, already joined into one line.
    case paragraph([NoteSpan])
    /// A `-`/`*`/`+` list.
    case bulletList([[NoteSpan]])
    /// A `1.`/`1)` list that starts counting at `start`.
    case orderedList(start: Int, items: [[NoteSpan]])
    /// A fenced block: the info string after the opening fence and the lines between the fences.
    case code(info: String, code: String)
    /// A `>` quote, with the blocks its lines parse into.
    case quote([NoteBlock])
    /// A pipe table: the header cells and the body rows.
    case table(header: [[NoteSpan]], rows: [[[NoteSpan]]])
    /// A `---`/`***`/`___` rule.
    case rule
}

struct NoteOutlineHeading: Identifiable, Hashable, Sendable {
    let level: Int
    let title: String
    let line: Int

    var id: Int { line }
}

struct NoteHeadingJump: Equatable, Sendable {
    let path: String
    let line: Int
    let sequence: Int
}

/// One styled run inside a block.
enum NoteSpan: Hashable, Sendable {
    /// Text that carries no markup. Also what an unmatched marker becomes.
    case text(String)
    /// `**strong**`.
    case strong([NoteSpan])
    /// `*emphasis*` or `_emphasis_`.
    case emphasis([NoteSpan])
    /// `` `code` ``.
    case code(String)
    /// `[[target]]` or `[[target|label]]`: `target` is what the engine resolves.
    case wikiLink(target: String, label: String)
    /// `[label](target)`.
    case link(label: String, target: String)
    /// `![[target]]` or `![[target#heading|label]]`.
    case embed(target: String, heading: String?, label: String?)
    /// `![alt](target)`.
    case image(alt: String, target: String)
}

extension NoteBlock {
    /// The blocks of a parsed document, mapped one to one.
    static func blocks(from document: MarkdownDocument) -> [NoteBlock] {
        document.blocks.compactMap { block(from: $0) }
    }

    private static func block(from source: MarkdownBlock) -> NoteBlock? {
        switch source {
        case let heading as MarkdownBlockHeading:
            return .heading(
                level: Int(heading.level),
                spans: inlineSpans(heading.spans),
                line: Int(heading.line))
        case let paragraph as MarkdownBlockParagraph:
            return .paragraph(inlineSpans(paragraph.spans))
        case let bullets as MarkdownBlockBulletList:
            return .bulletList(bullets.items.map { inlineSpans($0.spans) })
        case let ordered as MarkdownBlockOrderedList:
            return .orderedList(
                start: Int(ordered.start),
                items: ordered.items.map { inlineSpans($0.spans) })
        case let code as MarkdownBlockCodeBlock:
            return .code(info: code.info, code: code.code)
        case let quote as MarkdownBlockBlockquote:
            return .quote(quote.blocks.compactMap { block(from: $0) })
        case let table as MarkdownBlockTable:
            return .table(
                header: table.header.map { inlineSpans($0) },
                rows: table.rows.map { row in row.map { inlineSpans($0) } })
        case is MarkdownBlockThematicBreak:
            return .rule
        default:
            // The Kotlin model is sealed, so this cannot be reached. Dropping a block nobody
            // modelled keeps the rest of the note readable instead of crashing the screen.
            return nil
        }
    }

    private static func inlineSpans(_ spans: [MarkdownSpan]) -> [NoteSpan] {
        spans.compactMap { span in
            switch span {
            case let text as MarkdownSpanText:
                return .text(text.text)
            case let strong as MarkdownSpanStrong:
                return .strong(inlineSpans(strong.spans))
            case let emphasis as MarkdownSpanEmphasis:
                return .emphasis(inlineSpans(emphasis.spans))
            case let code as MarkdownSpanCode:
                return .code(code.text)
            case let wiki as MarkdownSpanWikiLink:
                return .wikiLink(target: wiki.target, label: wiki.label)
            case let link as MarkdownSpanLink:
                return .link(label: link.label, target: link.target)
            case let embed as MarkdownSpanEmbed:
                return .embed(target: embed.target, heading: embed.heading, label: embed.label)
            case let image as MarkdownSpanImage:
                return .image(alt: image.alt, target: image.target)
            default:
                return nil
            }
        }
    }
}

extension NoteBlock {
    var outlineHeading: NoteOutlineHeading? {
        guard case let .heading(level, spans, line) = self else { return nil }
        return NoteOutlineHeading(level: level, title: spans.map(\.outlineText).joined(), line: line)
    }
}

private extension NoteSpan {
    var outlineText: String {
        switch self {
        case let .text(text), let .code(text): return text
        case let .strong(spans), let .emphasis(spans): return spans.map(\.outlineText).joined()
        case let .wikiLink(_, label): return label
        case let .link(label, _): return label
        case let .embed(_, _, label): return label ?? ""
        case let .image(alt, _): return alt
        }
    }
}
