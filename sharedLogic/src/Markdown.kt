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

    /** A pipe table: the header cells and the body rows, both already split into spans. */
    data class Table(
        val header: List<List<MarkdownSpan>>,
        val rows: List<List<List<MarkdownSpan>>>,
    ) : MarkdownBlock

    /** A `---`/`***`/`___` rule. */
    data object ThematicBreak : MarkdownBlock
}

/** One entry of a list. */
data class MarkdownListItem(val spans: List<MarkdownSpan>)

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
private val BULLET_ITEM = Regex("""^ {0,3}[-*+][ \t]+(.*)$""")
private val ORDERED_ITEM = Regex("""^ {0,3}(\d{1,9})[.)][ \t]+(.*)$""")
private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
private val CLOSING_HASHES = Regex("""[ \t]+#+$""")
private val TABLE_DELIMITER_CELL = Regex("""^:?-+:?$""")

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
            blocks += MarkdownBlock.Blockquote(parseBlocks(quoted.joinToString("\n")))
            index = cursor
            continue
        }

        val bullet = BULLET_ITEM.matchEntire(line)
        if (bullet != null) {
            val (items, next) = listItems(lines, index, BULLET_ITEM, textGroup = 1)
            blocks += MarkdownBlock.BulletList(items)
            index = next
            continue
        }

        val ordered = ORDERED_ITEM.matchEntire(line)
        if (ordered != null) {
            val (items, next) = listItems(lines, index, ORDERED_ITEM, textGroup = 2)
            blocks += MarkdownBlock.OrderedList(ordered.groupValues[1].toInt(), items)
            index = next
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
 * The items of the list that starts at [start], with the index just past the last one.
 *
 * A following line indented by two spaces continues the current item, which keeps a wrapped item
 * from becoming a paragraph of its own.
 */
private fun listItems(
    lines: List<String>,
    start: Int,
    item: Regex,
    textGroup: Int,
): Pair<List<MarkdownListItem>, Int> {
    val items = mutableListOf<MarkdownListItem>()
    var cursor = start
    var text: String? = null

    while (cursor < lines.size) {
        val candidate = lines[cursor].trimEnd()
        val marker = item.matchEntire(candidate)
        if (marker != null) {
            if (text != null) items += MarkdownListItem(parseInline(text))
            text = marker.groupValues[textGroup].trim()
            cursor += 1
            continue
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

    if (text != null) items += MarkdownListItem(parseInline(text))
    return items to cursor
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
