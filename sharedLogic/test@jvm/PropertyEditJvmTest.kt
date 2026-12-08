package com.dallay.onyx.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The client's half of `set-property`: the request it builds, the payload it maps back, and the one
 * rule that decides which values the panel may edit.
 *
 * The transport is scripted, so what is pinned here is exactly the line `OnyxClient` writes. The
 * draft rules are pinned separately: they are the panel's promise that a value it does not flatten
 * arrives at the engine as the same type it was read from.
 */
class PropertyEditJvmTest {
    @Test
    fun `set-property sends the key and the value and maps the answered note`() {
        val transport = PropertyTransport(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"alpine.md",
             "tags":[],"source":"---\ntitle: Alpine\nstatus: done\n---\n\nBody.\n","links":[],
             "frontmatter":{"status":"done","title":"Alpine"},"warnings":[]}}
            """.trimIndent(),
        )

        OnyxClient(transport).use { client ->
            val saved = client.setProperty("Alpine", "status", JsonPrimitive("done"))

            assertEquals(
                listOf(
                    NoteProperty("status", NotePropertyValue.Text("done")),
                    NoteProperty("title", NotePropertyValue.Text("Alpine")),
                ),
                saved.properties,
            )
        }

        val request = transport.requests.single()
        assertTrue(request.startsWith("{\"id\":1,\"cmd\":\"set-property\""), request)
        assertTrue(request.contains("\"note\":\"Alpine\""), request)
        assertTrue(request.contains("\"key\":\"status\""), request)
        assertTrue(request.contains("\"value\":\"done\""), request)
        assertTrue(!request.contains("\"remove\""), request)
    }

    @Test
    fun `a number value is sent as a number, not as text`() {
        val transport = PropertyTransport(
            """
            {"id":1,"ok":true,"result":{"title":"Alpine","kind":"Note","path":"alpine.md","tags":[],
             "source":"","links":[],"frontmatter":{"weight":7},"warnings":[]}}
            """.trimIndent(),
        )

        OnyxClient(transport).use { client ->
            client.setProperty("Alpine", "weight", JsonPrimitive(7))
        }

        val sent = Json.parseToJsonElement(transport.requests.single()).jsonObject
        val value = sent.getValue("value").jsonPrimitive
        assertEquals("7", value.content)
        // The wire carries a JSON number, which is what makes the frontmatter hold one.
        assertFalse(value.isString)
    }

    @Test
    fun `removeProperty sends the remove flag and no value`() {
        val transport = PropertyTransport(
            """
            {"id":1,"ok":true,"result":{"title":"Alpine","kind":"Note","path":"alpine.md","tags":[],
             "source":"","links":[],"frontmatter":{},"warnings":[]}}
            """.trimIndent(),
        )

        OnyxClient(transport).use { client ->
            assertEquals(emptyList(), client.removeProperty("Alpine", "status").properties)
        }

        val request = transport.requests.single()
        assertTrue(request.contains("\"cmd\":\"set-property\""), request)
        assertTrue(request.contains("\"key\":\"status\""), request)
        assertTrue(request.contains("\"remove\":true"), request)
        assertTrue(!request.contains("\"value\""), request)
    }

    @Test
    fun `a refused property edit surfaces the engine message`() {
        val transport = PropertyTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"A property needs a key\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.setProperty("Alpine", "", JsonPrimitive("x"))
            }

            assertEquals("set-property", failure.command)
            assertEquals("A property needs a key", failure.engineMessage)
        }
    }

    @Test
    fun `a value the panel can edit starts from the text that reads back as itself`() {
        assertEquals("Alguien", NotePropertyValue.Text("Alguien").editableText)
        assertEquals("", NotePropertyValue.Text("").editableText)
        // A number starts from the literal YAML wrote, so 7 never becomes 7.0 on the way through.
        assertEquals("7", NotePropertyValue.Number("7").editableText)
        assertEquals("1.5", NotePropertyValue.Number("1.5").editableText)
        assertEquals("true", NotePropertyValue.Bool(true).editableText)
        assertEquals("false", NotePropertyValue.Bool(false).editableText)
        assertEquals(
            "saas, tool",
            NotePropertyValue.Items(
                listOf(NotePropertyValue.Text("saas"), NotePropertyValue.Text("tool")),
            ).editableText,
        )
        // An empty list has an empty line to type into and is still a list.
        assertEquals("", NotePropertyValue.Items(emptyList()).editableText)
    }

    @Test
    fun `a value the panel cannot carry faithfully offers no editor`() {
        assertNull(NotePropertyValue.Fields(listOf(NoteProperty("rank", NotePropertyValue.Number("2")))).editableText)
        assertNull(NotePropertyValue.Empty.editableText)
        // A list of numbers would come back as a list of strings, so it is not offered at all.
        assertNull(
            NotePropertyValue.Items(
                listOf(NotePropertyValue.Number("1"), NotePropertyValue.Number("2")),
            ).editableText,
        )
        // Neither is a list whose text a comma could not survive.
        assertNull(NotePropertyValue.Items(listOf(NotePropertyValue.Text("a, b"))).editableText)
        assertNull(NotePropertyValue.Items(listOf(NotePropertyValue.Text(" padded"))).editableText)
        assertNull(NotePropertyValue.Items(listOf(NotePropertyValue.Text(""))).editableText)
    }

    @Test
    fun `saving a draft keeps the type the row had`() {
        assertEquals(
            NotePropertySave.Value(JsonPrimitive("7")),
            NotePropertyValue.Text("x").savedFrom("7"),
            "a text row keeps text even when the draft looks like a number",
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(7)),
            NotePropertyValue.Number("1").savedFrom("7"),
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(1.5)),
            NotePropertyValue.Number("1").savedFrom(" 1.5 "),
        )
        assertEquals(
            NotePropertySave.Value(JsonPrimitive(true)),
            NotePropertyValue.Bool(false).savedFrom("true"),
        )
        assertEquals(
            NotePropertySave.Value(
                JsonArray(listOf(JsonPrimitive("saas"), JsonPrimitive("tool"))),
            ),
            NotePropertyValue.Items(listOf(NotePropertyValue.Text("saas"))).savedFrom(" saas , tool ,"),
        )
        assertEquals(
            NotePropertySave.Value(JsonArray(emptyList())),
            NotePropertyValue.Items(emptyList()).savedFrom("  "),
        )
    }

    @Test
    fun `a draft that does not fit its row's type is refused with a sentence`() {
        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            NotePropertyValue.Number("7").savedFrom("seven"),
        )
        assertEquals(
            NotePropertySave.Refused("A number property needs a number, like 7 or 1.5"),
            NotePropertyValue.Number("7").savedFrom(""),
        )
        assertEquals(
            NotePropertySave.Refused("A boolean property needs true or false"),
            NotePropertyValue.Bool(true).savedFrom("yes"),
        )
            assertEquals("A boolean property needs true or false", (NotePropertyValue.Bool(true).savedFrom("yes") as NotePropertySave.Refused).message)
        for (value in listOf(NotePropertyValue.Fields(emptyList()), NotePropertyValue.Empty)) {
            assertTrue(value.savedFrom("anything") is NotePropertySave.Refused, "$value")
        }
    }
}
/** Replays scripted answer lines and keeps the request lines it was handed. */
private class PropertyTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }

    override fun close() {}
}
