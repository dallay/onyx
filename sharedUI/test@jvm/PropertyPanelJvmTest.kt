package com.dallay.onyx

import com.dallay.onyx.engine.NoteProperty
import com.dallay.onyx.engine.NotePropertySave
import com.dallay.onyx.engine.NotePropertyValue
import com.dallay.onyx.engine.PropertyOperation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The Properties panel's pure rules: how a value is typed, what each type's editor starts from and
 * refuses, how changing a row's type converts its value, and how the panel's staged rows become the
 * one `set-properties` batch Apply sends.
 *
 * These are the rules the state and the screen both follow, pinned here so a row can never stage a
 * value the engine would read back as something else — and so the batch carries no duplicate or
 * superseded operation.
 */
class PropertyPanelJvmTest {
    private fun rows(vararg pairs: Pair<String, NotePropertyValue>): List<NoteProperty> =
        pairs.map { (key, value) -> NoteProperty(key, value) }

    @Test
    fun `a value's type is the shape it was read as`() {
        assertEquals(PropertyType.Text, propertyTypeOf(NotePropertyValue.Text("active")))
        assertEquals(PropertyType.Number, propertyTypeOf(NotePropertyValue.Number("7")))
        assertEquals(PropertyType.Checkbox, propertyTypeOf(NotePropertyValue.Bool(false)))
        assertEquals(
            PropertyType.List,
            propertyTypeOf(NotePropertyValue.Items(listOf(NotePropertyValue.Text("a")))),
        )
        assertEquals(PropertyType.Date, propertyTypeOf(NotePropertyValue.Text("2024-02-29")))
        assertEquals(PropertyType.Text, propertyTypeOf(NotePropertyValue.Text("2024-02-30")))
        assertEquals(PropertyType.Text, propertyTypeOf(NotePropertyValue.Text("2024-2-9")))
        // A key the engine does not model and a nested mapping are Text and no editor at all.
        assertEquals(PropertyType.Text, propertyTypeOf(NotePropertyValue.Fields(emptyList())))
        assertEquals(PropertyType.Text, propertyTypeOf(NotePropertyValue.Empty))
    }

    @Test
    fun `each type's editor starts from the text that reads back as its value`() {
        assertEquals("active", propertyDraftText(NotePropertyValue.Text("active")))
        assertEquals("", propertyDraftText(NotePropertyValue.Text("")))
        assertEquals("7", propertyDraftText(NotePropertyValue.Number("7")))
        assertEquals("true", propertyDraftText(NotePropertyValue.Bool(true)))
        assertEquals("false", propertyDraftText(NotePropertyValue.Bool(false)))
        // A list editor holds one item per line, whatever each item is worth.
        assertEquals(
            "saas\n2",
            propertyDraftText(
                NotePropertyValue.Items(
                    listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Number("2")),
                ),
            ),
        )
        assertEquals("", propertyDraftText(NotePropertyValue.Items(emptyList())))
        // A nested mapping has no faithful text; a key with no value edits as empty text.
        assertEquals(null, propertyDraftText(NotePropertyValue.Fields(emptyList())))
        assertEquals("", propertyDraftText(NotePropertyValue.Empty))
    }

    @Test
    fun `staging a text row keeps text even when it looks like another type`() {
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("7")),
            stagedPropertyValue(PropertyType.Text, NotePropertyValue.Text("x"), "7"),
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("")),
            stagedPropertyValue(PropertyType.Text, NotePropertyValue.Text("x"), ""),
        )
    }

    @Test
    fun `staging a number row writes a number and refuses garbage`() {
        val saved = stagedPropertyValue(PropertyType.Number, NotePropertyValue.Number("7"), " 8 ")
        val value = assertIs<NotePropertySave.Value>(saved).json
        assertEquals("8", value.jsonPrimitive.content)
        assertTrue(!value.toString().contains("\""), "a number is not written as a quoted string: $value")

        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            stagedPropertyValue(PropertyType.Number, NotePropertyValue.Number("7"), "seven"),
        )
        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            stagedPropertyValue(PropertyType.Number, NotePropertyValue.Number("7"), ""),
        )
    }

    @Test
    fun `staging a checkbox row takes only true or false`() {
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(true)),
            stagedPropertyValue(PropertyType.Checkbox, NotePropertyValue.Bool(false), "true"),
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(false)),
            stagedPropertyValue(PropertyType.Checkbox, NotePropertyValue.Bool(true), "false"),
        )
        assertEquals(
            NotePropertySave.Refused("A boolean property needs true or false"),
            stagedPropertyValue(PropertyType.Checkbox, NotePropertyValue.Bool(true), "yes"),
        )
    }

    @Test
    fun `staging a date row keeps a valid ISO date as text and refuses invalid dates`() {
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("2024-03-01")),
            stagedPropertyValue(PropertyType.Date, NotePropertyValue.Text("2024-02-29"), "2024-03-01"),
        )
        assertEquals(
            NotePropertySave.Refused("A date property needs a valid date in YYYY-MM-DD format"),
            stagedPropertyValue(PropertyType.Date, NotePropertyValue.Text("2024-02-29"), "2024-02-30"),
        )
        assertEquals(
            NotePropertySave.Refused("A date property needs a valid date in YYYY-MM-DD format"),
            stagedPropertyValue(PropertyType.Date, null, ""),
        )
    }

    @Test
    fun `date picker conversions preserve the selected calendar day in UTC`() {
        assertEquals("2024-02-29", propertyDateToUtcMillis("2024-02-29")?.let(::propertyDateFromUtcMillis))
        assertEquals(null, propertyDateToUtcMillis("2024-02-30"))
    }

    @Test
    fun `staging a list row keeps the items it did not touch`() {
        val original = NotePropertyValue.Items(
            listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Number("2"), NotePropertyValue.Bool(true)),
        )
        val saved = stagedPropertyValue(PropertyType.List, original, "saas\n3\ntrue")
        val value = assertIs<NotePropertySave.Value>(saved).json
        val items = assertIs<JsonArray>(value)
        // The first line is unchanged, so it stays the string it was; the second was retyped, so it
        // becomes text; the third still reads as the boolean it was.
        assertEquals("saas", items[0].jsonPrimitive.content)
        assertTrue(items[0].toString().contains("\""), items.toString())
        assertEquals("3", items[1].jsonPrimitive.content)
        assertTrue(items[1].toString().contains("\""), "a retyped item becomes text: $items")
        assertEquals("true", items[2].toString(), "an untouched item keeps its own type")
    }

    @Test
    fun `staging a list row drops blank lines and can empty the list`() {
        val original = NotePropertyValue.Items(listOf(NotePropertyValue.Text("saas")))
        val saved = stagedPropertyValue(PropertyType.List, original, " tool \n\nsaas\n")
        val items = assertIs<JsonArray>(assertIs<NotePropertySave.Value>(saved).json)
        assertEquals(listOf("tool", "saas"), items.map { it.jsonPrimitive.content })

        val emptied = stagedPropertyValue(PropertyType.List, original, "  \n ")
        assertEquals(NotePropertySave.Value(buildJsonArray {}), emptied)
    }

    @Test
    fun `changing a row's type converts the value it shows`() {
        // Bool → text: the words YAML wrote.
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("true")),
            convertedPropertyValue(NotePropertyValue.Bool(true), PropertyType.Text),
        )
        // Text "true" → checkbox.
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(true)),
            convertedPropertyValue(NotePropertyValue.Text("true"), PropertyType.Checkbox),
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("2024-02-29")),
            convertedPropertyValue(NotePropertyValue.Text("2024-02-29"), PropertyType.Date),
        )
        assertEquals(
            NotePropertySave.Refused("A valid YYYY-MM-DD string is inferred as a Date property"),
            convertedPropertyValue(NotePropertyValue.Text("2024-02-29"), PropertyType.Text),
        )
        assertEquals(
            NotePropertySave.Refused("A date property needs a valid date in YYYY-MM-DD format"),
            convertedPropertyValue(NotePropertyValue.Text("2024-02-30"), PropertyType.Date),
        )
        // Text → number: parsed, never guessed.
        val number = assertIs<NotePropertySave.Value>(
            convertedPropertyValue(NotePropertyValue.Text("7"), PropertyType.Number),
        ).json
        assertEquals("7", number.jsonPrimitive.content)
        assertTrue(!number.toString().contains("\""), number.toString())
        // Text → list: split by newlines.
        assertEquals(
            NotePropertySave.Value(JsonArray(listOf(JsonPrimitive("saas"), JsonPrimitive("tool")))),
            convertedPropertyValue(NotePropertyValue.Text("saas\ntool"), PropertyType.List),
        )
        // List → text: joined by newlines.
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("saas\ntool")),
            convertedPropertyValue(
                NotePropertyValue.Items(listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Text("tool"))),
                PropertyType.Text,
            ),
        )
        // Number → text keeps the literal, so 7 never becomes 7.0.
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("7")),
            convertedPropertyValue(NotePropertyValue.Number("7"), PropertyType.Text),
        )
    }

    @Test
    fun `a conversion the row cannot make is refused with a sentence`() {
        assertEquals(
            NotePropertySave.Refused("A boolean property needs true or false"),
            convertedPropertyValue(NotePropertyValue.Text("active"), PropertyType.Checkbox),
        )
        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            convertedPropertyValue(NotePropertyValue.Text("seven"), PropertyType.Number),
        )
        // A date is a string, not a number, however much it looks like one.
        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            convertedPropertyValue(NotePropertyValue.Text("2024-01-02"), PropertyType.Number),
        )
        assertEquals(
            NotePropertySave.Refused("A list can only be made from text or another list"),
            convertedPropertyValue(NotePropertyValue.Bool(true), PropertyType.List),
        )
        assertEquals(
            NotePropertySave.Refused("A list can only be made from text or another list"),
            convertedPropertyValue(NotePropertyValue.Number("7"), PropertyType.List),
        )
        assertEquals(
            NotePropertySave.Refused("A boolean property needs true or false"),
            convertedPropertyValue(NotePropertyValue.Number("7"), PropertyType.Checkbox),
        )
        assertEquals(
            NotePropertySave.Refused("A nested mapping cannot be converted here"),
            convertedPropertyValue(NotePropertyValue.Fields(emptyList()), PropertyType.Text),
        )
    }

    @Test
    fun `the preview applies every staged row to the note it belongs to`() {
        val properties = rows(
            "id" to NotePropertyValue.Text("alpine"),
            "status" to NotePropertyValue.Text("active"),
            "weight" to NotePropertyValue.Number("7"),
        )
        val preview = applyPropertyDrafts(
            properties,
            listOf(
                PropertyRowDraft(originalKey = "status", key = "state", value = JsonPrimitive("done")),
                PropertyRowDraft(originalKey = null, key = "author", value = JsonPrimitive("")),
            ),
        )

        assertEquals(
            listOf(
                "id" to "alpine",
                "state" to "done",
                "weight" to "7",
                "author" to "",
            ),
            preview.map { it.key to it.value.compact },
        )
        assertEquals(NotePropertyValue.Number("7"), preview[2].value)
    }

    @Test
    fun `a set staged on a new key and then renamed collapses into one set`() {
        val ops = buildPropertyOps(
            rows("id" to NotePropertyValue.Text("alpine")),
            listOf(PropertyRowDraft(originalKey = null, key = "writer", value = JsonPrimitive(""))),
        )

        assertEquals(listOf(PropertyOperation.Set("writer", JsonPrimitive(""))), ops)
    }

    @Test
    fun `a row staged and then renamed keeps one value edit, at its new name`() {
        val ops = buildPropertyOps(
            rows("status" to NotePropertyValue.Text("active")),
            listOf(PropertyRowDraft(originalKey = "status", key = "state", value = JsonPrimitive("done"))),
        )

        // The rename comes first so the set lands under the name the note ends with.
        assertEquals(
            listOf(
                PropertyOperation.Rename("status", "state"),
                PropertyOperation.Set("state", JsonPrimitive("done")),
            ),
            ops,
        )
    }

    @Test
    fun `an unchanged row sends nothing and a changed one sends one set`() {
        assertEquals(
            emptyList(),
            buildPropertyOps(
                rows("status" to NotePropertyValue.Text("active")),
                listOf(PropertyRowDraft(originalKey = "status", key = "status", value = JsonPrimitive("active"))),
            ),
        )
        assertEquals(
            listOf(PropertyOperation.Set("status", JsonPrimitive("done"))),
            buildPropertyOps(
                rows("status" to NotePropertyValue.Text("active")),
                listOf(PropertyRowDraft(originalKey = "status", key = "status", value = JsonPrimitive("done"))),
            ),
        )
    }

    @Test
    fun `a batch is empty when every staged row already matches the note`() {
        val properties = rows("weight" to NotePropertyValue.Number("7"))
        assertEquals(
            emptyList<PropertyOperation>(),
            buildPropertyOps(
                properties,
                listOf(PropertyRowDraft(originalKey = "weight", key = "weight", value = JsonPrimitive(7))),
            ),
            "a number staged over the same number is nothing to write",
        )
    }

    @Test
    fun `a staged value of another type is still an edit`() {
        // A text "7" over a number 7 reads differently back, so it is written.
        val ops = buildPropertyOps(
            rows("weight" to NotePropertyValue.Number("7")),
            listOf(PropertyRowDraft(originalKey = "weight", key = "weight", value = JsonPrimitive("7"))),
        )
        assertEquals(1, ops.size)
        assertTrue(ops.single().toString().contains("\"7\""), ops.toString())
    }

    @Test
    fun `the preview's values read back as the types they were staged as`() {
        val preview = applyPropertyDrafts(
            rows("weight" to NotePropertyValue.Number("7")),
            listOf(PropertyRowDraft(originalKey = "weight", key = "weight", value = JsonPrimitive(8))),
        )
        assertEquals(NotePropertyValue.Number("8"), preview.single().value)
    }
}
