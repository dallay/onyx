package com.dallay.onyx

/**
 * The note body as a small document: the blocks of [parseMarkdown], in document order.
 *
 * The model is deliberately free of Compose types so the pane can be tested without a window and
 * the layout can change without touching the parser.
 */
data class MarkdownDocument(val blocks: List<MarkdownBlock>)

/** One block of a note body. */
sealed interface MarkdownBlock {
    /** An ATX heading with the [level] it was written at, 1 to 6. */
    data class Heading(val level: Int, val spans: List<MarkdownSpan>) : MarkdownBlock

    /** A run of body text, already joined into one line and ready for inline styles. */
    data class Paragraph(val spans: List<MarkdownSpan>) : MarkdownBlock

    /** A `-`/`*`/`+` list. */
    data class BulletList(val items: List<MarkdownListItem>) : MarkdownBlock

    /** A `1.`/`1)` list that starts counting at [start]. */
    data class OrderedList(val start: Int, val items: List<MarkdownListItem>) : MarkdownBlock

    /** A fenced block: the text after the opening fence as [info], the lines between the fences as [code]. */
    data class CodeBlock(val info: String, val code: String) : MarkdownBlock

    /** A `>` quote, with the blocks its lines parse into. */
    data class Blockquote(val blocks: List<MarkdownBlock>) : MarkdownBlock

    /**
     * A `>` quote whose first line opens a callout: `> [!type] optional title`.
     *
     * [type] is kept exactly as it was written, lower or upper case, known or not — what a type
     * means is the renderer's callout table, not the parser's. [title] is the text after the
     * header, already parsed inline, or `null` when it was omitted: the renderer then titles the
     * callout with the capitalized type name. [blocks] are the quote's remaining lines parsed the
     * usual way, so nested markup inside a callout body renders as anywhere else.
     */
    data class Callout(
        val type: String,
        val fold: CalloutFold,
        val title: List<MarkdownSpan>?,
        val blocks: List<MarkdownBlock>,
    ) : MarkdownBlock

    /**
     * A `[^name]: text` definition line.
     *
     * The parser leaves it where it was written, in document order; the renderer collects every
     * definition of a document into the Footnotes section it draws at the end, the way Obsidian
     * shows them. A reference with no definition anywhere in the document renders as plain text.
     */
    data class FootnoteDefinition(val name: String, val spans: List<MarkdownSpan>) : MarkdownBlock

    /** A pipe table: the header cells and the body rows, both already split into spans. */
    data class Table(
        val header: List<List<MarkdownSpan>>,
        val rows: List<List<List<MarkdownSpan>>>,
    ) : MarkdownBlock

    /** A `---`/`***`/`___` rule. */
    data object ThematicBreak : MarkdownBlock
}

/**
 * Whether a callout can fold, and what it starts as.
 *
 * The marker decides: `[!type]-` collapses the body by default, `[!type]+` expands it, and no
 * marker at all means the body always shows.
 */
enum class CalloutFold {
    /** No fold marker: the body always shows. */
    NotFoldable,

    /** A `+` marker: foldable, and open until the user folds it. */
    ExpandedByDefault,

    /** A `-` marker: foldable, and closed until the user unfolds it. */
    CollapsedByDefault,
}

/** One entry of a list. */
data class MarkdownListItem(
    val spans: List<MarkdownSpan>,
    /**
     * The items indented under this one, in order.
     *
     * The parser reads one nesting level at a time: a marker line indented deeper than its parent
     * becomes a child of the item above it, and the child's own deeper markers recurse the same
     * way. The kind of marker a child was written with is not kept — nested bullets render as
     * bullets — but a checkbox is, so `- [ ]` tasks nest and stay toggleable.
     */
    val children: List<MarkdownListItem> = emptyList(),
    /**
     * Whether the item is a task, and when it is, whether its box is checked.
     *
     * `null` unless the item was written as `- [ ]`/`- [x]` (a numbered marker may carry one too);
     * otherwise `false` for an empty box and `true` for a checked one. The renderer draws the box
     * in place of the bullet, and the toggle write path edits the line it came from.
     */
    val checkbox: Boolean? = null,
    /**
     * The zero-based line of the parsed text the item was written on.
     *
     * The renderer only needs it for a task: clicking its box toggles `[ ]`↔`[x]` on exactly this
     * line of the note body ([toggleTaskCheckboxLine]), so an untouched line stays byte-identical.
     * The body the pane parses and the body the toggle edits are the same text.
     */
    val line: Int = -1,
)

/** A styled run inside a block. */
sealed interface MarkdownSpan {
    /** Text that carries no markup. Also what an unmatched marker becomes. */
    data class Text(val text: String) : MarkdownSpan

    /** `**strong**`. */
    data class Strong(val spans: List<MarkdownSpan>) : MarkdownSpan

    /** `*emphasis*` or `_emphasis_`. */
    data class Emphasis(val spans: List<MarkdownSpan>) : MarkdownSpan

    /** `` `code` ``. */
    data class Code(val text: String) : MarkdownSpan

    /**
     * `[[target]]` or `[[target|label]]`.
     *
     * [target] is the text the engine resolves, so a `#heading` or `^block` suffix stays in it, as
     * it does in `body_links` on the engine side. [label] is what the pane shows.
     */
    data class WikiLink(val target: String, val label: String) : MarkdownSpan

    /** `[label](target)`. */
    data class Link(val label: String, val target: String) : MarkdownSpan

    /**
     * `![[target]]`, `![[target#heading]]`, `![[target|width]]` and `![[target|label]]`.
     *
     * What the target names — an image, another note, an audio file — is the vault's answer, not the
     * parser's, so [target] carries it exactly as it was written: a `#heading` suffix is split out
     * into [heading] because that names a section of the target, and a `^block` suffix stays inside
     * it, as in a `[[wikilink]]`, until block references are modelled. A `|` suffix becomes
     * [width] when it is a positive number, in dp, and [label] otherwise.
     */
    data class Embed(
        val target: String,
        /** The section of the target the embed slices to, or `null` when it names it whole. */
        val heading: String? = null,
        /** The alias after `|`, when it is not a width. */
        val label: String? = null,
        /** The width after `|`, in dp, when it is a positive number. */
        val width: Int? = null,
    ) : MarkdownSpan

    /** `![alt](target)` — an image, written the Markdown way, by a path or an address. */
    data class Image(val alt: String, val target: String) : MarkdownSpan

    /**
     * A `[^name]` footnote reference.
     *
     * The parser emits one for every marker it can read, whether or not the document defines it;
     * what the renderer does with a definition-less reference — plain text, not a link — is its
     * decision, made with the document's definitions at hand.
     */
    data class FootnoteRef(val name: String) : MarkdownSpan
}

/**
 * Parses the Markdown of a note body into [MarkdownDocument].
 *
 * The parser is pure, allocation-light and dependency-free: it never throws, never drops input, and
 * handles only the subset the pane draws. Anything it does not model — setext headings, nested
 * lists, HTML, backslash escapes — stays in the text as it was written.
 *
 * A leading byte order mark is ignored and CRLF is folded to LF before anything else, so a note
 * written on Windows parses exactly like the same note written here.
 */
fun parseMarkdown(source: String): MarkdownDocument =
    MarkdownDocument(parseBlocks(normalize(source)))

private fun normalize(source: String): String =
    source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

private val HEADING = Regex("""^ {0,3}(#{1,6})(?:[ \t]+(.*))?$""")
private val THEMATIC_BREAK = Regex("""^ {0,3}(?:(?:\*[ \t]*){3,}|(?:-[ \t]*){3,}|(?:_[ \t]*){3,})$""")
private val QUOTE_LINE = Regex("""^ {0,3}>[ \t]?(.*)$""")
private val BULLET_ITEM = Regex("""^( *)[-*+][ \t]+(.*)$""")
private val ORDERED_ITEM = Regex("""^( *)(\d{1,9})[.)][ \t]+(.*)$""")
private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
private val CLOSING_HASHES = Regex("""[ \t]+#+$""")
private val TABLE_DELIMITER_CELL = Regex("""^:?-+:?$""")

/** The callout header a quote's first line may open with: `[!type]`, a fold marker, a title. */
private val CALLOUT_HEADER = Regex("""^\[!([^\]]+)\]([+\-]?)(?:[ \t]+(.*))?$""")

/** A block-level footnote definition: `[^name]: text`. */
private val FOOTNOTE_DEFINITION = Regex("""^ {0,3}\[\^([^\]]+)\]:[ \t]*(.*)$""")

/** The task box an item's text may open with: an empty box or a checked one, then the task. */
private val TASK_BOX = Regex("""^\[([ xX])\](?:[ \t]+|$)(.*)$""")

/** A task line the checkbox toggle edits: the list marker, the box, and everything after it. */
private val TASK_LINE = Regex("""^( *(?:[-*+]|\d{1,9}[.)])[ \t]+)\[([ xX])\](.*)$""")

private data class FenceMarker(val marker: Char, val length: Int, val info: String)

/** Parses already-normalized [text] into blocks. A quote recurses through this same function. */
private fun parseBlocks(text: String): List<MarkdownBlock> {
    val lines = text.split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0

    while (index < lines.size) {
        val line = lines[index].trimEnd()
        if (line.isBlank()) {
            index += 1
            continue
        }

        val fence = openingFence(line)
        if (fence != null) {
            val code = mutableListOf<String>()
            var cursor = index + 1
            while (cursor < lines.size && !closesFence(lines[cursor], fence)) {
                code += lines[cursor]
                cursor += 1
            }
            blocks += MarkdownBlock.CodeBlock(fence.info, code.joinToString("\n"))
            index = if (cursor < lines.size) cursor + 1 else cursor
            continue
        }

        val heading = HEADING.matchEntire(line)
        if (heading != null) {
            blocks += MarkdownBlock.Heading(
                level = heading.groupValues[1].length,
                spans = parseInline(headingText(heading.groupValues[2])),
            )
            index += 1
            continue
        }

        if (THEMATIC_BREAK.matches(line)) {
            blocks += MarkdownBlock.ThematicBreak
            index += 1
            continue
        }

        if (QUOTE_LINE.matches(line)) {
            val quoted = mutableListOf<String>()
            var cursor = index
            while (cursor < lines.size) {
                val quote = QUOTE_LINE.matchEntire(lines[cursor].trimEnd()) ?: break
                quoted += quote.groupValues[1]
                cursor += 1
            }
            val header = CALLOUT_HEADER.matchEntire(quoted.firstOrNull() ?: "")
            blocks += if (header != null && header.groupValues[1].trim().isNotEmpty()) {
                MarkdownBlock.Callout(
                    type = header.groupValues[1].trim(),
                    fold = when (header.groupValues[2]) {
                        "-" -> CalloutFold.CollapsedByDefault
                        "+" -> CalloutFold.ExpandedByDefault
                        else -> CalloutFold.NotFoldable
                    },
                    title = header.groupValues[3]
                        .takeIf { it.isNotBlank() }
                        ?.let { parseInline(it.trim()) },
                    blocks = parseBlocks(quoted.drop(1).joinToString("\n")),
                )
            } else {
                MarkdownBlock.Blockquote(parseBlocks(quoted.joinToString("\n")))
            }
            index = cursor
            continue
        }

        val list = listAt(lines, index)
        if (list != null) {
            blocks += list.first
            index = list.second
            continue
        }

        val footnote = FOOTNOTE_DEFINITION.matchEntire(line)
        if (footnote != null && footnote.groupValues[1].isNotEmpty()) {
            blocks += MarkdownBlock.FootnoteDefinition(
                name = footnote.groupValues[1],
                spans = parseInline(footnote.groupValues[2]),
            )
            index += 1
            continue
        }

        val table = tableAt(lines, index)
        if (table != null) {
            blocks += table.first
            index = table.second
            continue
        }

        val paragraph = mutableListOf<String>()
        var cursor = index
        while (cursor < lines.size && lines[cursor].isNotBlank() && !startsBlock(lines, cursor)) {
            paragraph += lines[cursor].trim()
            cursor += 1
        }
        if (paragraph.isEmpty()) {
            paragraph += lines[index].trim()
            cursor = index + 1
        }
        blocks += MarkdownBlock.Paragraph(parseInline(paragraph.joinToString(" ")))
        index = cursor
    }

    return blocks
}

/**
 * The list that starts at [index] — its first line decides the kind — with the index just past
 * its last line, or `null` when no marker starts there.
 */
private fun listAt(lines: List<String>, index: Int): Pair<MarkdownBlock, Int>? {
    val first = lines[index].trimEnd()
    val bullet = BULLET_ITEM.matchEntire(first)
    val ordered = ORDERED_ITEM.matchEntire(first)
    val marker = bullet ?: ordered ?: return null
    val baseIndent = marker.groupValues[1].length
    val (items, next) = readItems(lines, index, baseIndent)
    val block = if (bullet != null) {
        MarkdownBlock.BulletList(items)
    } else {
        MarkdownBlock.OrderedList(ordered!!.groupValues[2].toInt(), items)
    }
    return block to next
}

/**
 * The items of one nesting level, whose marker lines are indented exactly [indent] spaces.
 *
 * A marker line indented deeper opens a child list of the item above it, read recursively; a
 * shallower one belongs to a level above and ends this one. A non-marker line indented by two
 * spaces continues the current item, which keeps a wrapped item from becoming a paragraph of its
 * own — exactly what the flat parser did before nesting was modelled.
 */
private fun readItems(lines: List<String>, start: Int, indent: Int): Pair<List<MarkdownListItem>, Int> {
    val items = mutableListOf<MarkdownListItem>()
    var cursor = start
    var text: String? = null
    var line = -1
    var children: List<MarkdownListItem> = emptyList()

    fun closeItem() {
        val current = text
        if (current != null) {
            items += buildItem(current, line, children)
            text = null
            children = emptyList()
        }
    }

    while (cursor < lines.size) {
        val candidate = lines[cursor].trimEnd()
        val bullet = BULLET_ITEM.matchEntire(candidate)
        val ordered = ORDERED_ITEM.matchEntire(candidate)
        val marker = bullet ?: ordered
        if (marker != null) {
            val childIndent = marker.groupValues[1].length
            if (childIndent == indent) {
                closeItem()
                text = (bullet ?: ordered!!).groupValues[if (bullet != null) 2 else 3]
                line = cursor
                cursor += 1
                continue
            }
            if (childIndent > indent && text != null) {
                val (nested, next) = readItems(lines, cursor, childIndent)
                children += nested
                cursor = next
                continue
            }
            break
        }
        if (text != null && candidate.startsWith("  ") && candidate.isNotBlank() &&
            !startsBlock(lines, cursor)
        ) {
            text = text + " " + candidate.trim()
            cursor += 1
            continue
        }
        break
    }

    closeItem()
    return items to cursor
}

/** The item one raw marker text becomes: its task box peeled off, its line and children kept. */
private fun buildItem(text: String, line: Int, children: List<MarkdownListItem>): MarkdownListItem {
    val box = TASK_BOX.matchEntire(text)
    val raw = if (box == null) text else box.groupValues[2]
    return MarkdownListItem(
        spans = parseInline(raw.trim()),
        children = children,
        checkbox = box?.groupValues?.get(1)?.let { it != " " },
        line = line,
    )
}

/** The heading text without its closing `#` run. */
private fun headingText(raw: String): String {
    val text = raw.replace(CLOSING_HASHES, "")
    return if (text.isBlank() || text.all { it == '#' }) "" else text.trim()
}

private fun openingFence(line: String): FenceMarker? {
    val match = FENCE.matchEntire(line) ?: return null
    val run = match.groupValues[1]
    val info = match.groupValues[2].trim()
    // A backtick fence cannot carry a backtick in its info string, which keeps it a code block
    // instead of an accidental opener for the next span.
    if (run[0] == '`' && info.contains('`')) return null
    return FenceMarker(run[0], run.length, info)
}

private fun closesFence(line: String, fence: FenceMarker): Boolean {
    val trimmed = line.trimStart()
    var count = 0
    while (count < trimmed.length && trimmed[count] == fence.marker) count += 1
    return count >= fence.length && trimmed.substring(count).isBlank()
}

/** The table that starts at [index], with the index just past it, or `null` when none starts here. */
private fun tableAt(lines: List<String>, index: Int): Pair<MarkdownBlock, Int>? {
    if (index + 1 >= lines.size) return null
    val header = lines[index].trimEnd()
    if (!header.contains('|')) return null
    val delimiter = lines[index + 1].trimEnd()
    if (!delimiter.contains('|') && !delimiter.contains('-')) return null
    val delimiterCells = splitRow(delimiter)
    if (delimiterCells.isEmpty() || !delimiterCells.all { TABLE_DELIMITER_CELL.matches(it) }) return null

    val headerCells = splitRow(header).map(::parseInline)
    if (headerCells.size != delimiterCells.size) return null
    val rows = mutableListOf<List<List<MarkdownSpan>>>()
    var cursor = index + 2
    while (cursor < lines.size) {
        val candidate = lines[cursor].trimEnd()
        if (candidate.isBlank() || !candidate.contains('|')) break
        val cells = splitRow(candidate).map(::parseInline)
        rows += List(headerCells.size) { column -> cells.getOrElse(column) { emptyList() } }
        cursor += 1
    }
    return MarkdownBlock.Table(headerCells, rows) to cursor
}

private fun splitRow(line: String): List<String> {
    var text = line.trim()
    if (text.startsWith("|")) text = text.substring(1)
    if (text.endsWith("|")) text = text.dropLast(1)
    return text.split('|').map { it.trim() }
}

/** Whether the line at [index] opens a block, which ends a paragraph or an item continuation. */
private fun startsBlock(lines: List<String>, index: Int): Boolean {
    val line = lines[index].trimEnd()
    if (line.isBlank()) return true
    if (openingFence(line) != null) return true
    if (HEADING.matches(line)) return true
    if (THEMATIC_BREAK.matches(line)) return true
    if (QUOTE_LINE.matches(line)) return true
    if (FOOTNOTE_DEFINITION.matches(line)) return true
    if (BULLET_ITEM.matches(line)) return true
    if (ORDERED_ITEM.matches(line)) return true
    return tableAt(lines, index) != null
}

/**
 * The part of [document] under the section one heading names: the heading itself and every block
 * before the next heading of its own level or above, which is where its section ends.
 *
 * The name is matched the way a `#heading` suffix is written: without case, trimmed, and read from
 * the heading's plain text. A heading the document does not have slices to an empty document, so a
 * transclusion that names a missing section draws nothing instead of the whole note.
 */
fun sliceToSection(document: MarkdownDocument, heading: String): MarkdownDocument {
    val blocks = document.blocks
    val wanted = heading.trim()
    val start = blocks.indexOfFirst { block ->
        block is MarkdownBlock.Heading && spansText(block.spans).equals(wanted, ignoreCase = true)
    }
    if (start < 0) return MarkdownDocument(emptyList())
    val level = (blocks[start] as MarkdownBlock.Heading).level
    val end = blocks.drop(start + 1).indexOfFirst { block ->
        block is MarkdownBlock.Heading && block.level <= level
    }
    val section = if (end < 0) blocks.drop(start) else blocks.drop(start).take(end + 1)
    return MarkdownDocument(section)
}

/** The text a run of spans reads as, which is what a heading is matched by. */
private fun spansText(spans: List<MarkdownSpan>): String = spans.joinToString("") { span ->
    when (span) {
        is MarkdownSpan.Text -> span.text
        is MarkdownSpan.Strong -> spansText(span.spans)
        is MarkdownSpan.Emphasis -> spansText(span.spans)
        is MarkdownSpan.Code -> span.text
        is MarkdownSpan.WikiLink -> span.label
        is MarkdownSpan.Link -> span.label
        is MarkdownSpan.Embed -> span.target
        is MarkdownSpan.Image -> span.alt
        is MarkdownSpan.FootnoteRef -> "[^" + span.name + "]"
    }
}

/**
 * Parses the inline markup of one block line into [MarkdownSpan]s.
 *
 * A marker that does not close — an unmatched `**`, a backtick with no partner, a `[[` with no
 * `]]`, a `[label](` with no `)` — becomes the literal characters it was written as, so nothing the
 * author typed disappears.
 */
private fun parseInline(text: String): List<MarkdownSpan> {
    val spans = mutableListOf<MarkdownSpan>()
    val literal = StringBuilder()

    fun flush() {
        if (literal.isNotEmpty()) {
            spans += MarkdownSpan.Text(literal.toString())
            literal.setLength(0)
        }
    }

    var index = 0
    while (index < text.length) {
        val parsed = when {
            text[index] == '`' -> inlineCode(text, index)
            text.startsWith("***", index) -> emphasis(text, index, '*', 3)
            text.startsWith("**", index) -> emphasis(text, index, '*', 2)
            text.startsWith("__", index) -> emphasis(text, index, '_', 2)
            text[index] == '*' -> emphasis(text, index, '*', 1)
            text[index] == '_' -> emphasis(text, index, '_', 1)
            text.startsWith("![[", index) -> embed(text, index)
            text.startsWith("[[", index) -> wikiLink(text, index)
            text.startsWith("![", index) -> markdownImage(text, index)
            text.startsWith("[^", index) -> footnoteRef(text, index)
            text[index] == '[' -> plainLink(text, index)
            else -> null
        }
        if (parsed == null) {
            literal.append(text[index])
            index += 1
        } else {
            flush()
            spans += parsed.first
            index = parsed.second
        }
    }

    flush()
    return spans
}

/** The run of [marker]s that starts at [start]. */
private fun runLength(text: String, start: Int, marker: Char): Int {
    var end = start
    while (end < text.length && text[end] == marker) end += 1
    return end - start
}

/** The start of the first run of exactly [exact] [marker]s at or after [from], or `-1`. */
private fun findRun(text: String, from: Int, marker: Char, exact: Int): Int {
    var index = from
    while (index < text.length) {
        if (text[index] == marker) {
            val length = runLength(text, index, marker)
            if (length == exact) return index
            index += length
        } else {
            index += 1
        }
    }
    return -1
}

private fun inlineCode(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val run = runLength(text, start, '`')
    val close = findRun(text, start + run, '`', run)
    if (close < 0) return null
    return MarkdownSpan.Code(text.substring(start + run, close)) to (close + run)
}

private fun emphasis(text: String, start: Int, marker: Char, length: Int): Pair<MarkdownSpan, Int>? {
    // `snake_case_name` is a word, not emphasis: an underscore must start and end outside a word.
    if (marker == '_' && start > 0 && text[start - 1].isLetterOrDigit()) return null
    val open = start + length
    val close = findRun(text, open, marker, length)
    if (close <= open) return null
    val inner = text.substring(open, close)
    if (inner.isBlank() || inner.first().isWhitespace() || inner.last().isWhitespace()) return null
    if (marker == '_' && close + length < text.length && text[close + length].isLetterOrDigit()) return null

    val spans = parseInline(inner)
    val span = when (length) {
        3 -> MarkdownSpan.Strong(listOf(MarkdownSpan.Emphasis(spans)))
        2 -> MarkdownSpan.Strong(spans)
        else -> MarkdownSpan.Emphasis(spans)
    }
    return span to (close + length)
}

private fun wikiLink(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val open = start + 2
    val close = text.indexOf("]]", open)
    if (close < 0) return null
    val inner = text.substring(open, close)
    if (inner.isEmpty() || inner.contains('[') || inner.contains(']')) return null
    val bar = inner.indexOf('|')
    val target = (if (bar < 0) inner else inner.substring(0, bar)).trim()
    if (target.isEmpty()) return null
    val label = (if (bar < 0) target else inner.substring(bar + 1).trim()).ifEmpty { target }
    return MarkdownSpan.WikiLink(target = target, label = label) to (close + 2)
}

/**
 * The `[^name]` reference that starts at [start], which is the `[` of `[^`.
 *
 * The rules are the wikilink's: an unclosed marker or one whose name holds a bracket leaves the
 * characters as they were written. Whether the document defines the name is not the parser's call.
 */
private fun footnoteRef(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val close = text.indexOf(']', start + 2)
    if (close < 0) return null
    val name = text.substring(start + 2, close)
    if (name.isEmpty() || name.contains('[') || name.contains(']')) return null
    return MarkdownSpan.FootnoteRef(name) to (close + 1)
}

/**
 * Toggles the task checkbox on one line of a note body: `[ ]` becomes `[x]`, a checked box —
 * however it was written — becomes `[ ]`, and every other byte stays exactly as it was.
 *
 * The answer is the whole body, so the caller can hand it to the engine's `set-body` unchanged;
 * the frontmatter never enters here. `null` when [line] is past the text or names a line that is
 * not a task item, which is how a stale click on a re-rendered document is refused.
 */
fun toggleTaskCheckboxLine(body: String, line: Int): String? {
    val lines = body.split('\n')
    if (line !in lines.indices) return null
    val task = TASK_LINE.matchEntire(lines[line]) ?: return null
    val checked = task.groupValues[2] != " "
    val updated = task.groupValues[1] +
        "[" + (if (checked) " " else "x") + "]" +
        task.groupValues[3]
    return lines.toMutableList().also { it[line] = updated }.joinToString("\n")
}

private fun plainLink(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val labelEnd = text.indexOf(']', start + 1)
    if (labelEnd < 0) return null
    if (labelEnd + 1 >= text.length || text[labelEnd + 1] != '(') return null
    val targetEnd = text.indexOf(')', labelEnd + 2)
    if (targetEnd < 0) return null
    val label = text.substring(start + 1, labelEnd)
    val target = text.substring(labelEnd + 2, targetEnd).trim()
    if (label.isBlank() || target.isEmpty()) return null
    return MarkdownSpan.Link(label = label, target = target) to (targetEnd + 1)
}

/**
 * The `![[…]]` embed that starts at [start], which is the `!` of `![[`.
 *
 * The rules are the wikilink's: an unclosed embed, one that holds a bracket, or one whose target is
 * blank stays literal text, and nothing the author typed disappears. A `#heading` suffix names a
 * section of the target and is split out; a `|` suffix is a width when it spells a positive number
 * and an alias otherwise.
 */
private fun embed(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val open = start + 3
    val close = text.indexOf("]]", open)
    if (close < 0) return null
    val inner = text.substring(open, close)
    if (inner.isEmpty() || inner.contains('[') || inner.contains(']')) return null
    val bar = inner.indexOf('|')
    val reference = (if (bar < 0) inner else inner.substring(0, bar)).trim()
    if (reference.isEmpty()) return null
    val suffix = if (bar < 0) "" else inner.substring(bar + 1).trim()
    val width = suffix.toIntOrNull()?.takeIf { it > 0 }
    val label = suffix.ifEmpty { null }.takeIf { width == null }
    val hash = reference.indexOf('#')
    val target = (if (hash < 0) reference else reference.substring(0, hash)).trim()
    if (target.isEmpty()) return null
    val heading = if (hash < 0) null else reference.substring(hash + 1).trim().ifEmpty { null }
    return MarkdownSpan.Embed(target = target, heading = heading, label = label, width = width) to (close + 2)
}

/**
 * The `![alt](target)` image that starts at [start], which is the `!` of `![`.
 *
 * The alt text may be empty, which is Markdown's own empty form; a target the image cannot name —
 * no closing bracket or parenthesis — leaves the characters as they were written.
 */
private fun markdownImage(text: String, start: Int): Pair<MarkdownSpan, Int>? {
    val labelEnd = text.indexOf(']', start + 2)
    if (labelEnd < 0) return null
    if (labelEnd + 1 >= text.length || text[labelEnd + 1] != '(') return null
    val targetEnd = text.indexOf(')', labelEnd + 2)
    if (targetEnd < 0) return null
    val alt = text.substring(start + 2, labelEnd)
    val target = text.substring(labelEnd + 2, targetEnd).trim()
    if (target.isEmpty()) return null
    return MarkdownSpan.Image(alt = alt, target = target) to (targetEnd + 1)
}
