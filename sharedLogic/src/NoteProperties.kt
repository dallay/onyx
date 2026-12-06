package com.dallay.onyx.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
data class NoteProperty(val key: String, val value: NotePropertyValue)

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
 * The rows of a note's Properties panel, in the order the engine published them.
 *
 * The engine sorts the block by key, and [JsonObject] keeps the order it was read in, so the panel
 * draws the same table for the same file. A note without frontmatter publishes `{}`, which is an
 * empty list here — the panel then draws nothing at all.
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
