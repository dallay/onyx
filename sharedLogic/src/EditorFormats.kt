package com.dallay.onyx

/**
 * The Obsidian-style editor format commands as pure text edits: what `editor:toggle-bold` and its
 * siblings do to the body being written, decided entirely by the text and the current selection.
 *
 * Everything here is plain Kotlin — text in, text out — so the toggles are tested on the JVM and
 * the Compose editor only applies what they return. Nothing here knows about notes, files or
 * frontmatter: the caller hands in the draft it owns and the draft never gains or loses anything
 * but the markers themselves.
 *
 * **The selection convention.** A selection is the character range `first..last` inclusive, so
 * `2..6` covers the five characters at offsets 2–6 and `first == last` is the caret sitting
 * between the characters — at offset `p`, before character `p`. A caret may sit at
 * `text.length`, after the last character. Every function answers the new text and where the
 * caret or selection moved, and the caller applies both together.
 *
 * **Toggling off.** No toggle ever doubles a marker it can see. When the selection sits inside a
 * wrapped region, when the markers already surround the selection, or when the selected text
 * itself carries them, the markers come off instead of going on — the whole region, the way
 * Obsidian removes the formatting of the region a caret is standing in, not just the selected
 * slice.
 */
data class EditorEdit(
    /** The text the draft becomes. */
    val text: String,
    /** Where the caret or selection lands in [text], as `first..last` inclusive. */
    val selection: IntRange,
)

/** A format edit with a UTF-16 selection range for native editor bridges. */
data class EditorTextEdit(
    val text: String,
    val selectionStart: Int,
    val selectionLength: Int,
)

/** One format command: the pure edit it applies to a draft text and selection. */
typealias EditorFormat = (text: String, selection: IntRange) -> EditorEdit

/** Toggles `**bold**` around the selection. */
fun toggleBold(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "**")

/** Toggles `*italic*` around the selection. */
fun toggleItalic(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "*")

/** Toggles `~~strikethrough~~` around the selection. */
fun toggleStrikethrough(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "~~")

/** Toggles `==highlight==` around the selection. */
fun toggleHighlight(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "==")

/** Toggles `` `inline code` `` around the selection. */
fun toggleInlineCode(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "`")

/** Toggles `[[wikilink]]` around the selection. */
fun toggleWikiLink(text: String, selection: IntRange): EditorEdit =
    toggleWrap(text, selection, "[[", "]]")

/**
 * Toggles `[text](url)` around the selection.
 *
 * The url is the part that needs filling in after a wrap, so wrapping a selection leaves it
 * selected; a bare caret inserts the template with the caret where the text goes.
 */
fun toggleMarkdownLink(text: String, selection: IntRange): EditorEdit =
    toggleWrap(
        text = text,
        selection = selection,
        open = "[",
        close = "]",
        findClose = ::findMarkdownLinkClose,
        insertClose = "](url)",
        selectionAfterWrap = { _, last -> (last + 3)..(last + 5) },
    )

/**
 * Toggles a `> ` blockquote prefix on every line the selection touches.
 *
 * A line that already carries the marker keeps it when only some of the touched lines carry it,
 * so a mixed selection ends uniformly formatted without nesting a second marker into the lines
 * that had one.
 */
fun toggleBlockquote(text: String, selection: IntRange): EditorEdit =
    toggleLines(text, selection, BlockquoteLines)

/**
 * Toggles a `- ` bullet prefix on every line the selection touches.
 *
 * A line that already carries the marker keeps it when only some of the touched lines carry it,
 * so a mixed selection ends uniformly formatted without nesting a second marker into the lines
 * that had one.
 */
fun toggleBulletList(text: String, selection: IntRange): EditorEdit =
    toggleLines(text, selection, BulletLines)

/**
 * Toggles a `1. `-style numbered prefix on every line the selection touches, numbering from one.
 *
 * A line that already carries the marker keeps it when only some of the touched lines carry it,
 * so a mixed selection ends uniformly formatted without nesting a second marker into the lines
 * that had one.
 */
fun toggleNumberedList(text: String, selection: IntRange): EditorEdit =
    toggleLines(text, selection, NumberedLines)

/**
 * Toggles a `- [ ] ` task checkbox on every line the selection touches.
 *
 * A line that already carries the marker keeps it when only some of the touched lines carry it,
 * so a mixed selection ends uniformly formatted without nesting a second marker into the lines
 * that had one.
 */
fun toggleTaskCheckbox(text: String, selection: IntRange): EditorEdit =
    toggleLines(text, selection, TaskLines)

/** Applies a `#` heading of level 1 to every line the selection touches. */
fun heading1(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 1)

/** Applies a `##` heading of level 2 to every line the selection touches. */
fun heading2(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 2)

/** Applies a `###` heading of level 3 to every line the selection touches. */
fun heading3(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 3)

/** Applies a `####` heading of level 4 to every line the selection touches. */
fun heading4(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 4)

/** Applies a `#####` heading of level 5 to every line the selection touches. */
fun heading5(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 5)

/** Applies a `######` heading of level 6 to every line the selection touches. */
fun heading6(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, 6)

/** Removes the heading prefix from every line the selection touches. */
fun removeHeading(text: String, selection: IntRange): EditorEdit = applyHeading(text, selection, null)

/** Applies one slash-command format id to a UTF-16 selection, or returns `null` when unsupported. */
fun editorFormatCommand(
    text: String,
    selectionStart: Int,
    selectionLength: Int,
    commandId: String,
): EditorTextEdit? {
    val start = selectionStart.coerceIn(0, text.length)
    val length = selectionLength.coerceIn(0, text.length - start)
    val selection = if (length == 0) start..start else start until start + length
    val edit = when (commandId) {
        "editor.bold" -> toggleBold(text, selection)
        "editor.italic" -> toggleItalic(text, selection)
        "editor.strikethrough" -> toggleStrikethrough(text, selection)
        "editor.highlight" -> toggleHighlight(text, selection)
        "editor.inline-code" -> toggleInlineCode(text, selection)
        "editor.wikilink" -> toggleWikiLink(text, selection)
        "editor.markdown-link" -> toggleMarkdownLink(text, selection)
        "editor.blockquote" -> toggleBlockquote(text, selection)
        "editor.bullet-list" -> toggleBulletList(text, selection)
        "editor.numbered-list" -> toggleNumberedList(text, selection)
        "editor.task-checkbox" -> toggleTaskCheckbox(text, selection)
        "editor.heading-1" -> heading1(text, selection)
        "editor.heading-2" -> heading2(text, selection)
        "editor.heading-3" -> heading3(text, selection)
        "editor.heading-4" -> heading4(text, selection)
        "editor.heading-5" -> heading5(text, selection)
        "editor.heading-6" -> heading6(text, selection)
        "editor.remove-heading" -> removeHeading(text, selection)
        else -> return null
    }
    val resultLength = if (edit.selection.first == edit.selection.last) {
        0
    } else {
        edit.selection.last - edit.selection.first + 1
    }
    return EditorTextEdit(edit.text, edit.selection.first, resultLength)
}

/**
 * Applies the heading [level] — `1`–`6`, or `null` to remove the heading — to every line the
 * selection touches, replacing whatever heading prefix the line already carried.
 *
 * A line that already carries exactly [level] is left alone, so `heading2` on a `## ` line
 * changes nothing at all, not even the selection.
 */
fun applyHeading(text: String, selection: IntRange, level: Int?): EditorEdit {
    val bounds = selectionBounds(text, selection)
    val lines = textLines(text)
    val plans = mutableListOf<LinePlan>()
    for (index in lineIndex(text, lines, bounds.first)..lineIndex(text, lines, bounds.last)) {
        val line = lines[index]
        val change = headingChange(line.textOf(text), level) ?: continue
        plans.add(line.plan(change, text))
    }
    return applyPlans(text, bounds, plans)
}

/** The heading prefix a Markdown line may open with, indent included; `#Title` is not a heading. */
private val HEADING_PREFIX = Regex("""^(\s*)(#{1,6}\s+)""")

/** The change that turns [line] into a heading of [level], or removes it for `null`. */
private fun headingChange(line: String, level: Int?): LineChange? {
    val existing = HEADING_PREFIX.find(line)
    val indent = indentLength(line)
    if (level == null) {
        return existing?.let {
            LineChange(at = indent, removedLength = it.groupValues[2].length, inserted = "")
        }
    }
    val inserted = "#".repeat(level) + " "
    if (existing != null && existing.groupValues[2].trim().length == level) return null
    return LineChange(
        at = indent,
        removedLength = existing?.groupValues[2]?.length ?: 0,
        inserted = inserted,
    )
}

// -- Inline wrap toggles -------------------------------------------------------------------

/**
 * One wrapped region found in the text: its two markers and the inner text between them.
 *
 * The inner text runs [innerStart]..[innerEnd] inclusive; an empty inner region has [innerEnd] one
 * before [innerStart], which is how a caret sitting between the two markers is recognised.
 */
private class WrapRegion(
    /** Where the opening marker starts. */
    val openStart: Int,
    /** The opening marker, so its length travels with the region. */
    val open: String,
    /** Where the closing marker starts. */
    val closeStart: Int,
    /** How long the closing marker is, which varies for a `[text](url)` link. */
    val closeLength: Int,
) {
    val innerStart: Int get() = openStart + open.length
    val innerEnd: Int get() = closeStart - 1
    val closeEnd: Int get() = closeStart + closeLength
}

/**
 * Finds the close marker for an inline wrap at or after [from], as its inclusive character range.
 *
 * [text] is the text being searched, so one finder shape covers both a literal marker and the
 * `](url)` a markdown link closes with, whose length only the text knows.
 */
private typealias CloseFinder = (text: String, from: Int) -> IntRange?

/** A literal close marker, matched wherever it occurs at or after [from]. */
private fun literalClose(close: String): CloseFinder = { text, from ->
    text.indexOf(close, from).takeIf { it >= 0 }?.let { it..(it + close.length - 1) }
}

/** The `](url)` close of a markdown link: the first `)` after the `](`. */
private fun findMarkdownLinkClose(text: String, from: Int): IntRange? {
    val bracket = text.indexOf("](", from)
    if (bracket < 0) return null
    val end = text.indexOf(')', bracket + 2)
    return end.takeIf { it >= 0 }?.let { bracket..it }
}

/**
 * The shared body of every inline wrap toggle: find a wrap to remove, or wrap the selection.
 *
 * [open] opens the region; [findClose] locates its close; [insertClose] is what a wrap adds when
 * there is nothing to remove — the template a bare markdown link inserts, `](url)`, rather than a
 * close whose url would have to be invented.
 */
private fun toggleWrap(
    text: String,
    selection: IntRange,
    open: String,
    close: String = open,
    findClose: CloseFinder = literalClose(close),
    insertClose: String = close,
    /** Where the selection lands after a wrap; by default it keeps covering the inner text. */
    selectionAfterWrap: ((first: Int, last: Int) -> IntRange)? = null,
): EditorEdit {
    val caret = selection.first == selection.last
    val bounds = selectionBounds(text, selection)

    // The selection stands inside a wrapped region — or between two empty markers: the region
    // comes off, whatever part of it the selection actually covers.
    findWrap(text, open, findClose, bounds.first, bounds.last)?.let { wrap ->
        return unwrap(text, selection, wrap, caret)
    }
    // The selected text itself spells the markers out, markers included in the selection: strip them.
    if (!caret) {
        findSelfWrapped(text, bounds.first, bounds.last, open, findClose)?.let { wrap ->
            return unwrap(text, selection, wrap, caret)
        }
    }
    // Nothing to remove: wrap. A bare caret gets both markers with the caret between them; a
    // selection keeps covering the inner text.
    return if (caret) {
        EditorEdit(
            text = text.replaceRange(bounds.first, bounds.first, open + insertClose),
            selection = (bounds.first + open.length)..(bounds.first + open.length),
        )
    } else {
        EditorEdit(
            text = text
                .replaceRange(bounds.last + 1, bounds.last + 1, insertClose)
                .replaceRange(bounds.first, bounds.first, open),
            selection = selectionAfterWrap
                ?.invoke(bounds.first, bounds.last)
                ?: ((bounds.first + open.length)..(bounds.last + open.length)),
        )
    }
}

/**
 * Finds the wrap whose inner text covers the selection — for a caret, the position the caret sits
 * at, which includes standing right after the opening marker or right before the closing one.
 *
 * The search walks the opening markers left of the selection, nearest first, and refuses a
 * candidate whose inner text carries another opening marker, so a `*` inside `**bold**` is never
 * mistaken for the start of its own region.
 */
private fun findWrap(
    text: String,
    open: String,
    findClose: CloseFinder,
    coverStart: Int,
    coverEnd: Int,
): WrapRegion? {
    val caret = coverStart == coverEnd
    var candidate = coverStart - open.length
    while (candidate >= 0) {
        // A one-character marker that is the tail of a longer run (`*` inside `**`) opens nothing.
        val opensHere = text.startsWith(open, candidate) &&
            (open.length > 1 || candidate == 0 || text[candidate - 1] != open[0])
        if (opensHere) {
            val innerStart = candidate + open.length
            val close = findClose(text, maxOf(coverEnd, innerStart))
            if (close != null) {
                val innerEnd = close.first - 1
                val covers = if (caret) {
                    innerStart <= coverStart && coverStart <= innerEnd + 1
                } else {
                    innerStart <= coverStart && innerEnd >= coverEnd
                }
                val noMarkerInside = text.indexOf(open, innerStart).let { it == -1 || it >= close.first }
                if (covers && noMarkerInside) {
                    return WrapRegion(candidate, open, close.first, close.count())
                }
            }
        }
        candidate--
    }
    return null
}

/**
 * Finds the wrap the selection itself spells out: the selected text starts with [open] and ends
 * with a close marker that reaches exactly [last].
 */
private fun findSelfWrapped(
    text: String,
    first: Int,
    last: Int,
    open: String,
    findClose: CloseFinder,
): WrapRegion? {
    if (!text.startsWith(open, first)) return null
    val innerStart = first + open.length
    var from = innerStart
    while (true) {
        val close = findClose(text, from) ?: return null
        if (close.first > last) return null
        if (close.last == last && close.first >= innerStart) {
            return WrapRegion(first, open, close.first, close.count())
        }
        from = close.first + 1
    }
}

/**
 * Removes [wrap]'s two markers and moves the selection with the text it was standing in.
 *
 * A caret keeps its place in the inner text; a selection that covered the inner text keeps
 * covering it; a selection that included the markers keeps covering just the inner text.
 */
private fun unwrap(text: String, selection: IntRange, wrap: WrapRegion, caret: Boolean): EditorEdit {
    val newText = text
        .removeRange(wrap.closeStart, wrap.closeEnd)
        .removeRange(wrap.openStart, wrap.innerStart)
    val newSelection = when {
        caret -> (selection.first - wrap.open.length).coerceIn(0, newText.length).let { it..it }
        selection.first == wrap.openStart && selection.last == wrap.closeEnd - 1 ->
            (wrap.innerStart - wrap.open.length)..(wrap.innerEnd - wrap.open.length)
        else -> (selection.first - wrap.open.length)..(selection.last - wrap.open.length)
    }
    return EditorEdit(newText, newSelection)
}

// -- Line-wise toggles ---------------------------------------------------------------------

/**
 * One line's pending change, as the region of the line to replace.
 *
 * [at] is where the replacement happens, [removedLength] how many characters go away and
 * [inserted] what takes their place — the shape every prefix toggle reduces to, and the shape the
 * selection moves by.
 */
private class LineChange(
    /** Where in the line the change happens, after the line's indent. */
    val at: Int,
    /** How many characters of the line are removed at [at]. */
    val removedLength: Int,
    /** What is inserted at [at] in their place. */
    val inserted: String,
)

/**
 * One line-wise format: what counts as the format's own marker, and the change that turns a line
 * on or off.
 */
private interface LineFormat {
    /** Whether [line] already carries this format's marker, which decides the toggle direction. */
    fun hasOwnMarker(line: String): Boolean

    /** The change that turns [line] on; [ordinal] is the line's place in the selection, for numbering. */
    fun changeOn(line: String, ordinal: Int): LineChange

    /** The change that turns [line] off, called only when every touched line carries the marker. */
    fun changeOff(line: String): LineChange
}

/**
 * Any list marker a line may open with, longest form first: a checkbox item, a bullet or a number.
 *
 * Every list toggle reads the same prefix, because turning one list kind into another means
 * removing whatever marker is there before writing its own.
 */
private val LIST_PREFIX = Regex("""^(\s*)([-*+]\s+(?:\[[xX ]\]\s*)?|\d+[.)]\s+)""")

/** The indent of [line] — the whitespace a prefix is written after, never touched by a toggle. */
private fun indentLength(line: String): Int =
    line.indexOfFirst { !it.isWhitespace() }.let { if (it == -1) line.length else it }

/** Turns whatever list marker [prefix] matches at the start of [line] into [inserted]. */
private fun replacePrefix(line: String, prefix: MatchResult, inserted: String): LineChange =
    LineChange(
        at = indentLength(line),
        removedLength = prefix.groupValues[2].length,
        inserted = inserted,
    )

private object BlockquoteLines : LineFormat {
    override fun hasOwnMarker(line: String): Boolean = Regex("""^\s*>""").containsMatchIn(line)

    override fun changeOn(line: String, ordinal: Int): LineChange =
        LineChange(indentLength(line), removedLength = 0, inserted = "> ")

    override fun changeOff(line: String): LineChange {
        // One level comes off: the `>` and the one space after it, when there is one.
        val match = Regex("""^(\s*)>(\s?)""").find(line) ?: return noChange(line)
        return LineChange(indentLength(line), removedLength = match.groupValues[2].length + 1, inserted = "")
    }
}

private object BulletLines : LineFormat {
    override fun hasOwnMarker(line: String): Boolean = Regex("""^\s*[-*+]\s""").containsMatchIn(line)

    override fun changeOn(line: String, ordinal: Int): LineChange =
        LIST_PREFIX.find(line)
            ?.let { replacePrefix(line, it, "- ") }
            ?: LineChange(indentLength(line), removedLength = 0, inserted = "- ")

    override fun changeOff(line: String): LineChange =
        LIST_PREFIX.find(line)?.let { replacePrefix(line, it, "") } ?: noChange(line)
}

private object NumberedLines : LineFormat {
    override fun hasOwnMarker(line: String): Boolean = Regex("""^\s*\d+[.)]\s+""").containsMatchIn(line)

    override fun changeOn(line: String, ordinal: Int): LineChange {
        val number = "${ordinal + 1}. "
        return LIST_PREFIX.find(line)
            ?.let { replacePrefix(line, it, number) }
            ?: LineChange(indentLength(line), removedLength = 0, inserted = number)
    }

    override fun changeOff(line: String): LineChange =
        LIST_PREFIX.find(line)?.let { replacePrefix(line, it, "") } ?: noChange(line)
}

private object TaskLines : LineFormat {
    override fun hasOwnMarker(line: String): Boolean =
        Regex("""^\s*[-*+]\s+\[[xX ]\]""").containsMatchIn(line)

    override fun changeOn(line: String, ordinal: Int): LineChange =
        LIST_PREFIX.find(line)
            ?.let { replacePrefix(line, it, "- [ ] ") }
            ?: LineChange(indentLength(line), removedLength = 0, inserted = "- [ ] ")

    override fun changeOff(line: String): LineChange {
        val match = Regex("""^(\s*)([-*+]\s+\[[xX ]\])(\s?)""").find(line) ?: return noChange(line)
        return LineChange(
            at = indentLength(line),
            removedLength = match.groupValues[2].length + match.groupValues[3].length,
            inserted = "",
        )
    }
}

/** A change that changes nothing, for a line a toggle cannot act on. */
private fun noChange(line: String): LineChange =
    LineChange(at = indentLength(line), removedLength = 0, inserted = "")

/**
 * Runs one line-wise [format] over every line the selection touches.
 *
 * The direction is the whole selection's: when every touched line carries the format's own marker
 * the markers come off every line, otherwise they go on every line. The selection follows the text
 * it covered, so a caret at the start of a line lands after the prefix that appears there and a
 * selection over several lines keeps covering the same words.
 */
private fun toggleLines(text: String, selection: IntRange, format: LineFormat): EditorEdit {
    val bounds = selectionBounds(text, selection)
    val lines = textLines(text)
    val firstIndex = lineIndex(text, lines, bounds.first)
    val lastIndex = lineIndex(text, lines, bounds.last)
    val off = (firstIndex..lastIndex).all { format.hasOwnMarker(lines[it].textOf(text)) }
    val plans = mutableListOf<LinePlan>()
    for (index in firstIndex..lastIndex) {
        val old = lines[index].textOf(text)
        // A line that already carries the marker keeps it unless the whole selection is turning
        // the format off: a mixed selection ends uniformly formatted, never double-marked.
        val change = when {
            off -> format.changeOff(old)
            format.hasOwnMarker(old) -> null
            else -> format.changeOn(old, index - firstIndex)
        } ?: continue
        if (change.removedLength == 0 && change.inserted.isEmpty()) continue
        plans.add(lines[index].plan(change, text))
    }
    return applyPlans(text, bounds, plans)
}

/**
 * One range of [text] that is one line: its start, and where its content ends — the `\n` that
 * closes it included, so the newline itself belongs to the line it ends.
 */
private class TextLine(val start: Int, val endExclusive: Int) {
    /** The line's own text, without its `\n`. */
    fun textOf(text: String): String = text.substring(start, endExclusive)
}

/** Splits [text] into lines, keeping each line's place in the text. */
private fun textLines(text: String): List<TextLine> {
    val lines = mutableListOf<TextLine>()
    var start = 0
    for (index in text.indices) {
        if (text[index] == '\n') {
            lines.add(TextLine(start, index))
            start = index + 1
        }
    }
    lines.add(TextLine(start, text.length))
    return lines
}

/** Which line the offset [at] belongs to; past the end of [text] means the last line. */
private fun lineIndex(text: String, lines: List<TextLine>, at: Int): Int =
    if (at >= text.length) {
        lines.lastIndex
    } else {
        // The line whose content, closing `\n` included, contains the offset. An offset at the
        // start of the next line belongs to the next line, which is where a caret sits there.
        lines.indexOfFirst { at >= it.start && at < it.endExclusive }
            .coerceAtLeast(0)
    }

/** The selection as character offsets the toggles can work with, clamped into the text. */
private fun selectionBounds(text: String, selection: IntRange): IntRange {
    val caret = selection.first == selection.last
    val first = selection.first.coerceIn(0, text.length)
    val last = if (caret) first else selection.last.coerceIn(0, (text.length - 1).coerceAtLeast(0))
    return first..maxOf(first, last)
}

/**
 * One line's change, placed in the text: where the replacement happens, how much goes away, what
 * replaces it and the net effect on every offset after it.
 */
private class LinePlan(
    /** The first offset the line may claim, the `\n` that closes it included. */
    val endExclusive: Int,
    /** Where in the text the replacement happens. */
    val at: Int,
    /** How many characters are removed at [at]. */
    val removed: Int,
    /** What is inserted at [at] in their place. */
    val inserted: String,
) {
    val delta: Int get() = inserted.length - removed
}

private fun TextLine.plan(change: LineChange, text: String): LinePlan = LinePlan(
    endExclusive = endExclusive,
    at = start + change.at,
    removed = change.removedLength,
    inserted = change.inserted,
)

/** Rebuilds [text] with every [plan] applied, in order. */
private fun plannedText(text: String, plans: List<LinePlan>): String {
    val builder = StringBuilder()
    var cursor = 0
    for (plan in plans) {
        builder.append(text, cursor, plan.at)
        builder.append(plan.inserted)
        cursor = plan.at + plan.removed
    }
    builder.append(text, cursor, text.length)
    return builder.toString()
}

/**
 * Moves one offset with the plans, keeping it on the text it was standing in.
 *
 * Every plan entirely before the offset shifts it; the plan the offset falls inside shifts it when
 * the offset stands after the change point — or at it, when something is inserted there, because a
 * caret at the start of a line follows its text under a new prefix.
 */
private fun movedOffset(offset: Int, plans: List<LinePlan>): Int {
    var shift = 0
    for (plan in plans) {
        if (offset > plan.endExclusive - 1) {
            shift += plan.delta
            continue
        }
        if (offset > plan.at || (offset == plan.at && plan.removed == 0)) {
            shift += plan.delta
        }
        break
    }
    return (offset + shift).coerceAtLeast(0)
}

/** Applies the [plans] to [text] and moves [bounds] with the text they covered. */
private fun applyPlans(text: String, bounds: IntRange, plans: List<LinePlan>): EditorEdit {
    if (plans.isEmpty()) return EditorEdit(text, bounds)
    val newText = plannedText(text, plans)
    val newFirst = movedOffset(bounds.first, plans).coerceIn(0, newText.length)
    val newLast = if (bounds.first == bounds.last) {
        newFirst
    } else {
        movedOffset(bounds.last, plans).coerceIn(0, newText.length)
    }
    return EditorEdit(newText, newFirst..maxOf(newFirst, newLast))
}
