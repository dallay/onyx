package com.dallay.onyx

import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertySave
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.PropertyOperation
import com.dallay.onyx.engine.asNotePropertyValue
import com.dallay.onyx.engine.isCanonicalIsoDate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Properties panel's pure layer: the type a value is, what each type's editor starts from and
 * refuses, how changing a row's type converts the value it shows, and how the panel's staged rows
 * become the one `set-properties` batch its Apply sends.
 *
 * Everything here takes data and answers data; the state ([com.dallay.onyx.OnyxDesktopState]) and
 * the screen only carry it. That is what keeps a staged edit from ever reaching the engine as a
 * different type than the row shows — and what makes the batch the engine receives free of
 * duplicated or superseded operations.
 */

/** The five types a property row can be edited as, with the words the panel shows. */
enum class PropertyType(val label: String) {
    Text("Text"),
    Number("Number"),
    Checkbox("Checkbox"),
    List("List"),
    Date("Date"),
}

/**
 * The type [value]'s editor is: a boolean is a checkbox, a number a number field, a list a list
 * editor, a canonical ISO date string a date field, and everything else — a string, a key the
 * engine does not model, a nested mapping, a key with no value — text.
 */
fun propertyTypeOf(value: NotePropertyValue): PropertyType = when (value) {
    is NotePropertyValue.Bool -> PropertyType.Checkbox
    is NotePropertyValue.Number -> PropertyType.Number
    is NotePropertyValue.Items -> PropertyType.List
    is NotePropertyValue.Text -> if (isValidPropertyDate(value.text)) PropertyType.Date else PropertyType.Text
    else -> PropertyType.Text
}

/** Whether [value] is a real date in the canonical `YYYY-MM-DD` format used by Date properties. */
fun isValidPropertyDate(value: String): Boolean = isCanonicalIsoDate(value)

/** The UTC milliseconds for [value]'s calendar day, or `null` when it is not a valid Date value. */
fun propertyDateToUtcMillis(value: String): Long? {
    if (!isValidPropertyDate(value)) return null
    return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
}

/** The canonical date for [utcMillis], interpreted at UTC to keep the picker day unchanged. */
fun propertyDateFromUtcMillis(utcMillis: Long): String =
    Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate().toString()

/**
 * The text a row's editor starts from, or `null` when the row offers no editor at all.
 *
 * A string is itself, a number the literal YAML wrote (so `7` never comes back `7.0`), a boolean
 * the words `true` or `false`, and a list its items one per line — each item as the text it reads
 * as, whatever its own type is. A nested mapping has no text that reads back as itself and offers
 * no editor; a key with no value edits as empty text, because staging it writes an empty string
 * and nothing is guessed about what the key was.
 */
fun propertyDraftText(value: NotePropertyValue): String? = when (value) {
    is NotePropertyValue.Text -> value.text
    is NotePropertyValue.Number -> value.literal
    is NotePropertyValue.Bool -> value.value.toString()
    is NotePropertyValue.Items -> value.items.joinToString(separator = "\n") { it.scalarText() }
    is NotePropertyValue.Fields -> null
    NotePropertyValue.Empty -> ""
}

/**
 * What a typed draft becomes when it is staged: the JSON value the batch is asked to write, or the
 * sentence the panel shows and nothing staged.
 *
 * The row's type decides, never the shape of the text: a text row keeps text even when the draft
 * looks like a number, a number row refuses a draft that is not one, a checkbox row takes only
 * `true` or `false`, a date row takes a real `YYYY-MM-DD` date, and a list row reads its draft one
 * item per line.
 *
 * [original] is the value the row showed when the editor opened, and a list stage uses it to keep
 * the type of every item whose line is unchanged: a list of numbers stays a list of numbers where
 * the user did not retype the item, and only the lines actually edited become strings.
 */
fun stagedPropertyValue(
    type: PropertyType,
    original: NotePropertyValue?,
    draft: String,
): NotePropertySave = when (type) {
    PropertyType.Text -> NotePropertySave.Value(JsonPrimitive(draft))

    PropertyType.Number -> {
        val literal = draft.trim()
        if (JSON_NUMBER.matches(literal)) {
            // Written as the literal that was typed: turning it into a Double would rewrite `7` as
            // `7.0` in the note.
            NotePropertySave.Value(JsonUnquotedLiteral(literal))
        } else {
            NotePropertySave.Refused(NUMBER_MESSAGE)
        }
    }

    PropertyType.Checkbox -> when (draft.trim().lowercase()) {
        "true" -> NotePropertySave.Value(JsonPrimitive(true))
        "false" -> NotePropertySave.Value(JsonPrimitive(false))
        else -> NotePropertySave.Refused(BOOLEAN_MESSAGE)
    }

    PropertyType.Date -> if (isValidPropertyDate(draft)) {
        NotePropertySave.Value(JsonPrimitive(draft))
    } else {
        NotePropertySave.Refused(DATE_MESSAGE)
    }

    PropertyType.List -> {
        val lines = draft.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val originals = (original as? NotePropertyValue.Items)?.items.orEmpty()
        NotePropertySave.Value(
            buildJsonArray {
                lines.forEachIndexed { index, line ->
                    val untouched = originals.getOrNull(index)?.takeIf { it.scalarText() == line }
                    add(untouched?.toStagedJson() ?: JsonPrimitive(line))
                }
            },
        )
    }
}

/**
 * What changing a row's type to [to] makes of the value it shows: the converted value to stage, or
 * the sentence the panel shows when the row cannot make that conversion.
 *
 * The conversions are the sensible ones Obsidian's own type picker implies: a boolean becomes the
 * text it was written as, the text `true` or `false` becomes a checkbox, text and a list turn into
 * each other by splitting or joining on newlines, and text parses into a number — refused, never
 * guessed, when the text is not one. A canonical date string cannot become text because the engine
 * carries no property-type metadata to preserve that distinction. Anything the rule does not name
 * is refused rather than flattened: a number cannot become a list, and a nested mapping cannot
 * become anything here.
 */
fun convertedPropertyValue(value: NotePropertyValue, to: PropertyType): NotePropertySave {
    if (value is NotePropertyValue.Fields) {
        return NotePropertySave.Refused(MAPPING_MESSAGE)
    }
    return when (to) {
        PropertyType.Text -> when (value) {
            is NotePropertyValue.Text -> if (isValidPropertyDate(value.text)) {
                NotePropertySave.Refused(DATE_AS_TEXT_MESSAGE)
            } else {
                NotePropertySave.Value(JsonPrimitive(value.text))
            }

            is NotePropertyValue.Number -> NotePropertySave.Value(JsonPrimitive(value.literal))
            is NotePropertyValue.Bool -> NotePropertySave.Value(JsonPrimitive(value.value.toString()))
            is NotePropertyValue.Items -> NotePropertySave.Value(
                JsonPrimitive(value.items.joinToString(separator = "\n") { it.scalarText() }),
            )

            NotePropertyValue.Empty -> NotePropertySave.Value(JsonPrimitive(""))
            is NotePropertyValue.Fields -> NotePropertySave.Refused(MAPPING_MESSAGE)
        }

        PropertyType.Number -> when (value) {
            is NotePropertyValue.Text ->
                if (JSON_NUMBER.matches(value.text.trim())) {
                    NotePropertySave.Value(JsonUnquotedLiteral(value.text.trim()))
                } else {
                    NotePropertySave.Refused(NUMBER_MESSAGE)
                }

            is NotePropertyValue.Number -> NotePropertySave.Value(JsonUnquotedLiteral(value.literal))
            else -> NotePropertySave.Refused(NUMBER_MESSAGE)
        }

        PropertyType.Checkbox -> when (value) {
            is NotePropertyValue.Text ->
                when (value.text.trim().lowercase()) {
                    "true" -> NotePropertySave.Value(JsonPrimitive(true))
                    "false" -> NotePropertySave.Value(JsonPrimitive(false))
                    else -> NotePropertySave.Refused(BOOLEAN_MESSAGE)
                }

            is NotePropertyValue.Bool -> NotePropertySave.Value(JsonPrimitive(value.value))
            else -> NotePropertySave.Refused(BOOLEAN_MESSAGE)
        }

        PropertyType.Date -> when (value) {
            is NotePropertyValue.Text -> if (isValidPropertyDate(value.text)) {
                NotePropertySave.Value(JsonPrimitive(value.text))
            } else {
                NotePropertySave.Refused(DATE_MESSAGE)
            }

            else -> NotePropertySave.Refused(DATE_MESSAGE)
        }

        PropertyType.List -> when (value) {
            is NotePropertyValue.Text -> NotePropertySave.Value(
                buildJsonArray {
                    value.text.split('\n')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { add(JsonPrimitive(it)) }
                },
            )

            is NotePropertyValue.Items -> NotePropertySave.Value(value.toStagedJson())
            else -> NotePropertySave.Refused(LIST_MESSAGE)
        }
    }
}

/** The value a staged property edit writes: the row it came from, its name and the JSON value. */
data class PropertyRowDraft(
    /**
     * The key the row has in the note's frontmatter, or `null` when the row was added in this
     * draft and has no key there yet.
     */
    val originalKey: String?,
    /** The name the row carries now — its own, or the one a staged rename gave it. */
    val key: String,
    /** The value the batch writes for it, of the JSON type the row's editor staged. */
    val value: JsonElement,
)

/**
 * The rows the panel draws with [drafts] staged over [properties]: each staged row replaces its
 * original in place — renamed or not — and the rows added in this draft come last.
 *
 * The preview is what the user reads before Apply; the note on disk only changes when the batch
 * the engine accepts is written.
 */
fun applyPropertyDrafts(
    properties: List<NoteProperty>,
    drafts: List<PropertyRowDraft>,
): List<NoteProperty> =
    properties.map { property ->
        drafts.firstOrNull { it.originalKey == property.key }?.let { draft ->
            NoteProperty(draft.key, draft.value.asNotePropertyValue())
        } ?: property
    } + drafts.filter { it.originalKey == null }.map { NoteProperty(it.key, it.value.asNotePropertyValue()) }

/**
 * The one `set-properties` batch [drafts] become for a note whose frontmatter is [properties].
 *
 * One row yields at most a rename and a set, in that order, and the rules that keep the batch
 * honest are these:
 *
 * - a row the note already has, with its value unchanged and its name unchanged, sends nothing;
 * - a row whose value was staged and then renamed is one value edit at its new name, after the
 *   rename — the set never stays behind on the name the note is losing;
 * - a row **added** in this draft is a single `set` under the name it carries now, so a set staged
 *   on a new key and then renamed collapses into one operation;
 * - a staged value of a different type than the note holds is an edit even when the text matches,
 *   because the engine writes the type it is sent and the file would read differently back.
 */
fun buildPropertyOps(
    properties: List<NoteProperty>,
    drafts: List<PropertyRowDraft>,
): List<PropertyOperation> {
    val current = properties.associate { it.key to it.value.toStagedJson().toString() }
    val ops = mutableListOf<PropertyOperation>()
    drafts.forEach { draft ->
        val original = draft.originalKey
        if (original == null) {
            ops += PropertyOperation.Set(draft.key, draft.value)
            return@forEach
        }
        val changed = current[original] != draft.value.toString()
        if (draft.key != original) {
            ops += PropertyOperation.Rename(original, draft.key)
            if (changed) ops += PropertyOperation.Set(draft.key, draft.value)
        } else if (changed) {
            ops += PropertyOperation.Set(original, draft.value)
        }
    }
    return ops
}

/**
 * The JSON value [value] is on the wire: the exact type the engine wrote the frontmatter with, so
 * comparing a staged value against it can tell a string `"7"` from the number `7`, and staging a
 * row that is only renamed can carry the value it already had.
 */
fun NotePropertyValue.toStagedJson(): JsonElement = when (this) {
    is NotePropertyValue.Text -> JsonPrimitive(text)
    is NotePropertyValue.Number -> JsonUnquotedLiteral(literal)
    is NotePropertyValue.Bool -> JsonPrimitive(value)
    is NotePropertyValue.Items -> buildJsonArray { items.forEach { add(it.toStagedJson()) } }
    is NotePropertyValue.Fields -> buildJsonObject { fields.forEach { put(it.key, it.value.toStagedJson()) } }
    NotePropertyValue.Empty -> JsonNull
}

/** The one line an item reads as inside its row's editor: its own text, whatever its type is. */
private fun NotePropertyValue.scalarText(): String = when (this) {
    is NotePropertyValue.Text -> text
    is NotePropertyValue.Number -> literal
    is NotePropertyValue.Bool -> value.toString()
    else -> compact
}

/** The JSON spelling of a number: what the engine turns into a YAML number, exactly as typed. */
private val JSON_NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

private const val NUMBER_MESSAGE = "A number property needs a number, like 7 or 1.5"
private const val BOOLEAN_MESSAGE = "A boolean property needs true or false"
private const val DATE_MESSAGE = "A date property needs a valid date in YYYY-MM-DD format"
private const val DATE_AS_TEXT_MESSAGE = "A valid YYYY-MM-DD string is inferred as a Date property"
private const val LIST_MESSAGE = "A list can only be made from text or another list"
private const val MAPPING_MESSAGE = "A nested mapping cannot be converted here"
