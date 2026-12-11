package com.dallay.onyx.engine

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * One row of a note's Properties panel: a frontmatter key under its original name, and the value
 * YAML gave it.
 *
 * The engine publishes the whole block in `show`'s `frontmatter` (see `engine/README.md`), modeled
 * keys included; this type is the same data with the shape of each value kept, so a renderer can
 * tell a number from a string and a list from a mapping without parsing text again.
 */
data class NoteProperty(val key: String, val value: NotePropertyValue) {
    val dateValue: String?
        get() = (value as? NotePropertyValue.Text)?.text?.takeIf(::isCanonicalIsoDate)
}

/** Whether [value] is a real date in the canonical `YYYY-MM-DD` format. */
fun isCanonicalIsoDate(value: String): Boolean {
    if (!ISO_PROPERTY_DATE.matches(value)) return false
    val year = value.substring(0, 4).toInt()
    val month = value.substring(5, 7).toInt()
    val day = value.substring(8, 10).toInt()
    val lastDay = when (month) {
        2 -> if (year % 400 == 0 || year % 4 == 0 && year % 100 != 0) 29 else 28
        4, 6, 9, 11 -> 30
        in 1..12 -> 31
        else -> return false
    }
    return day in 1..lastDay
}

/**
 * A frontmatter value with the shape it had in the YAML, never flattened to text at the decode
 * step.
 *
 * The distinction matters to the reader, not only to the code: `weight: 7` and `weight: "7"` are a
 * number and a string, `tags: [a, b]` is a list the panel can draw as chips, and `meta: {…}` is a
 * mapping it draws compactly. [compact] is the one line a nested value is shown as.
 */
sealed interface NotePropertyValue {
    /** A YAML string, whatever it says. */
    data class Text(val text: String) : NotePropertyValue {
        /**
         * Whether [text] is an `http` or `https` address: the one kind of value the panel opens in
         * the system browser.
         *
         * Checked as text on purpose. A URL parser would reject the half-typed and query-only
         * strings a note can hold, and the only decision this drives is "make it clickable"; a
         * scheme-prefixed, space-free string is exactly that. The scheme is matched without case,
         * as RFC 3986 says a scheme is.
         */
        override val isWebAddress: Boolean
            get() {
                val lower = text.lowercase()
                return (lower.startsWith("http://") || lower.startsWith("https://")) &&
                    !text.any { it.isWhitespace() }
            }
    }

    /**
     * A YAML number, kept as the literal the engine wrote.
     *
     * The literal rather than a [Double], because an integer must not come back as `7.0`: the
     * frontmatter said `7` and the panel shows `7`.
     */
    data class Number(val literal: String) : NotePropertyValue

    /** A YAML boolean. */
    data class Bool(val value: Boolean) : NotePropertyValue

    /** A YAML list; each item keeps its own shape. */
    data class Items(val items: List<NotePropertyValue>) : NotePropertyValue

    /** A nested YAML mapping. */
    data class Fields(val fields: List<NoteProperty>) : NotePropertyValue

    /** A key with no value: YAML `null`, published as JSON `null`. */
    data object Empty : NotePropertyValue

    /** Whether this value is a web address; only a [Text] that holds one is. */
    val isWebAddress: Boolean get() = false

    /**
     * The value as one readable line: bare for a scalar, in `[a, b]` for a list and in
     * `{key: value}` for a mapping, so a nested value reads as one thing inside another.
     */
    val compact: String
        get() = when (this) {
            is Text -> text
            is Number -> literal
            is Bool -> value.toString()
            is Items -> items.joinToString(separator = ", ", prefix = "[", postfix = "]") { it.compact }
            is Fields -> fields.joinToString(separator = ", ", prefix = "{", postfix = "}") {
                "${it.key}: ${it.value.compact}"
            }

            Empty -> "null"
        }
}

/**
 * The text an inline editor starts from for this value, or `null` when the panel must not offer an
 * editor at all.
 *
 * A value is editable only when the draft can be read back as **the same value**: a string as
 * itself, a number as the literal YAML wrote (so `7` never comes back `7.0`), a boolean as `true`
 * or `false`, and a list of plain, comma-free text as its items separated by `, `.
 *
 * Everything else is refused rather than flattened: a nested mapping has no one line that reads
 * back as itself, a key with no value has no type to keep, and a list holding a number, a nested
 * value, a comma or surrounding spaces would come back as different items — or as strings where it
 * held numbers. The panel then shows the value and offers no editor, which is the honest answer.
 */
val NotePropertyValue.editableText: String?
    get() = when (this) {
        is NotePropertyValue.Text -> text
        is NotePropertyValue.Number -> literal
        is NotePropertyValue.Bool -> value.toString()
        is NotePropertyValue.Items -> items.carriedAsText()?.joinToString(separator = ", ") { it }
        is NotePropertyValue.Fields -> null
        NotePropertyValue.Empty -> null
    }

/**
 * What a draft becomes when it is saved: the JSON value the engine is asked to write, or the reason
 * this row cannot hold the draft at all.
 *
 * The row's own type decides, never the shape of the text: a text row keeps text even when the
 * draft looks like a number, and a number row refuses a draft that is not one. That is what makes
 * "a number stays a number" a rule instead of a hope.
 */
sealed interface NotePropertySave {
    /** The value to send: a string, a number, a boolean, or a list of strings. */
    data class Value(val json: JsonElement) : NotePropertySave

    /** Why this draft cannot become this row's own type, as the sentence the panel shows. */
    data class Refused(val message: String) : NotePropertySave
}

/** The value [draft] becomes for this row, or the sentence saying why it cannot. */
@OptIn(ExperimentalSerializationApi::class)
fun NotePropertyValue.savedFrom(draft: String): NotePropertySave = when (this) {
    is NotePropertyValue.Text -> NotePropertySave.Value(JsonPrimitive(draft))

    is NotePropertyValue.Number -> {
        val literal = draft.trim()
        if (JSON_NUMBER.matches(literal)) {
            // Written as the literal that was typed: turning it into a Double would rewrite `7` as
            // `7.0` in the note.
            NotePropertySave.Value(JsonUnquotedLiteral(literal))
        } else {
            NotePropertySave.Refused(NUMBER_MESSAGE)
        }
    }

    is NotePropertyValue.Bool -> when (draft.trim().lowercase()) {
        "true" -> NotePropertySave.Value(JsonPrimitive(true))
        "false" -> NotePropertySave.Value(JsonPrimitive(false))
        else -> NotePropertySave.Refused(BOOLEAN_MESSAGE)
    }

    is NotePropertyValue.Items -> if (items.carriedAsText() == null) {
        NotePropertySave.Refused(LIST_MESSAGE)
    } else {
        // Items are separated by commas and trimmed; a blank one is nothing the user meant to keep.
        val items = draft.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { JsonPrimitive(it) }
        NotePropertySave.Value(JsonArray(items))
    }

    is NotePropertyValue.Fields -> NotePropertySave.Refused("A nested mapping cannot be edited here")

    NotePropertyValue.Empty -> NotePropertySave.Refused("A key with no value cannot be edited here")
}

/** The items of a list as text, or `null` when a comma-separated line could not read back as them. */
private fun List<NotePropertyValue>.carriedAsText(): List<String>? {
    val texts = map { item -> (item as? NotePropertyValue.Text)?.text ?: return null }
    val faithful = texts.all { text ->
        text.isNotEmpty() && text == text.trim() && !text.contains(',')
    }
    return texts.takeIf { faithful }
}

/** The JSON spelling of a number: what the engine turns into a YAML number, exactly as typed. */
private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
private val ISO_PROPERTY_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

private const val NUMBER_MESSAGE = "A number property needs a number, like 7 or 1.5"
private const val BOOLEAN_MESSAGE = "A boolean property needs true or false"
private const val LIST_MESSAGE = "This list cannot be edited without changing what it holds"

/**
 * The rows of a note's Properties panel, in the order the engine published them.
 *
 * The engine sorts the block by key, and [JsonObject] keeps the order it was read in, so the panel
 * draws the same table for the same file. A note without frontmatter publishes `{}`, which is an
 * empty list here — the panel then draws nothing but the way to add a key.
 */
fun JsonObject.asNoteProperties(): List<NoteProperty> =
    entries.map { (key, element) -> NoteProperty(key, element.asNotePropertyValue()) }

/** One published frontmatter value as its [NotePropertyValue], keeping its shape. */
fun JsonElement.asNotePropertyValue(): NotePropertyValue = when (this) {
    is JsonObject -> NotePropertyValue.Fields(asNoteProperties())
    is JsonArray -> NotePropertyValue.Items(map { it.asNotePropertyValue() })
    is JsonNull -> NotePropertyValue.Empty
    is JsonPrimitive -> when {
        isString -> NotePropertyValue.Text(content)
        booleanOrNull != null -> NotePropertyValue.Bool(booleanOrNull == true)
        // A JSON number always parses as one; the literal is kept so `7` never shows as `7.0`.
        doubleOrNull != null -> NotePropertyValue.Number(content)
        // Defensive: nothing else should reach here, and text is the honest last resort.
        else -> NotePropertyValue.Text(content)
    }
}
