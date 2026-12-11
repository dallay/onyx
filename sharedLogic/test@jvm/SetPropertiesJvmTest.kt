package com.dallay.onyx.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The client's half of `set-properties`: the batch it builds from the panel's op draft, and the
 * answer it maps back.
 *
 * The engine applies the batch in one atomic write and refuses a mid-batch failure with nothing
 * written (see `engine/README.md`, "Editar varias propiedades a la vez"); what is pinned here is
 * the exact wire shape of every operation and that a refusal carries the engine's own words, so the
 * panel can surface it verbatim.
 */
class SetPropertiesJvmTest {
    @Test
    fun `set-properties sends every operation of the batch in order`() {
        val transport = BatchTransport(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"alpine.md",
             "tags":[],"source":"---\nstatus: done\n---\n\nBody.\n","links":[],
             "frontmatter":{"status":"done"},"warnings":[]}}
            """.trimIndent(),
        )

        OnyxClient(transport).use { client ->
            client.setProperties(
                "Alpine",
                listOf(
                    PropertyOperation.Set("status", JsonPrimitive("done")),
                    PropertyOperation.Set("weight", JsonPrimitive(7)),
                    PropertyOperation.Set("areas", JsonArray(listOf(JsonPrimitive("perfiles"), JsonPrimitive("saas")))),
                    PropertyOperation.Set("draft", JsonPrimitive(false)),
                    PropertyOperation.Rename("autor", "author"),
                ),
            )
        }

        val sent = Json.parseToJsonElement(transport.requests.single()).jsonObject
        assertTrue(transport.requests.single().startsWith("{\"id\":1,\"cmd\":\"set-properties\""), transport.requests.single())
        assertEquals("Alpine", sent.getValue("note").jsonPrimitive.content)
        val ops = sent.getValue("ops").jsonArray
        assertEquals(5, ops.size, transport.requests.single())

        val setStatus = ops[0].jsonObject
        assertEquals("status", setStatus.getValue("set").jsonPrimitive.content)
        assertEquals("done", setStatus.getValue("value").jsonPrimitive.content)
        assertTrue(setStatus.getValue("value").jsonPrimitive.isString, "a text value is sent as a JSON string")

        val setWeight = ops[1].jsonObject
        assertEquals("weight", setWeight.getValue("set").jsonPrimitive.content)
        assertFalse(setWeight.getValue("value").jsonPrimitive.isString, "a number stays a number on the wire")

        val setAreas = ops[2].jsonObject
        assertEquals("areas", setAreas.getValue("set").jsonPrimitive.content)
        assertEquals(listOf("perfiles", "saas"), setAreas.getValue("value").jsonArray.map { it.jsonPrimitive.content })

        val setDraft = ops[3].jsonObject
        assertEquals("draft", setDraft.getValue("set").jsonPrimitive.content)
        assertEquals(false, setDraft.getValue("value").jsonPrimitive.booleanOrNull)

        val rename = ops[4].jsonObject
        assertEquals("autor", rename.getValue("rename").jsonPrimitive.content)
        assertEquals("author", rename.getValue("to").jsonPrimitive.content)
        assertTrue(!rename.containsKey("value"), "a rename preserves the value bytes, so it carries none")
    }

    @Test
    fun `setTextProperty writes one string value and returns the written property`() {
        val transport = BatchTransport(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"alpine.md",
             "tags":[],"source":"---\npublished: 2024-02-29\n---\n","links":[],
             "frontmatter":{"published":"2024-02-29"},"warnings":[]}}
            """.trimIndent(),
        )

        val saved = OnyxClient(transport).use { client ->
            client.setTextProperty("Alpine", "published", "2024-02-29")
        }

        val request = Json.parseToJsonElement(transport.requests.single()).jsonObject
        assertEquals("set-properties", request.getValue("cmd").jsonPrimitive.content)
        val operation = request.getValue("ops").jsonArray.single().jsonObject
        assertEquals("published", operation.getValue("set").jsonPrimitive.content)
        assertEquals("2024-02-29", operation.getValue("value").jsonPrimitive.content)
        assertTrue(operation.getValue("value").jsonPrimitive.isString)
        assertEquals(
            NoteProperty("published", NotePropertyValue.Text("2024-02-29")),
            saved.properties.single(),
        )
    }

    @Test
    fun `the answered note is the one the engine wrote`() {
        val transport = BatchTransport(
            """
            {"id":1,"ok":true,"result":{"id":"a","title":"Alpine","kind":"Note","path":"alpine.md",
             "tags":[],"source":"---\nstatus: done\n---\n","links":[],
             "frontmatter":{"status":"done","title":"Alpine"},"warnings":[]}}
            """.trimIndent(),
        )

        OnyxClient(transport).use { client ->
            val saved = client.setProperties("Alpine", listOf(PropertyOperation.Set("status", JsonPrimitive("done"))))

            assertEquals(
                listOf(
                    NoteProperty("status", NotePropertyValue.Text("done")),
                    NoteProperty("title", NotePropertyValue.Text("Alpine")),
                ),
                saved.properties,
            )
        }
    }

    @Test
    fun `a refused batch surfaces the engine message and names the command`() {
        val transport = BatchTransport(
            "{\"id\":1,\"ok\":false,\"error\":\"Cannot rename \\\"x\\\" to \\\"y\\\": the note already has a \\\"y\\\" key\"}",
        )

        OnyxClient(transport).use { client ->
            val failure = assertFailsWith<EngineRequestException> {
                client.setProperties("Alpine", listOf(PropertyOperation.Rename("x", "y")))
            }

            assertEquals("set-properties", failure.command)
            assertEquals(
                "Cannot rename \"x\" to \"y\": the note already has a \"y\" key",
                failure.engineMessage,
            )
        }
    }
}

/** Replays scripted answer lines and keeps the request lines it was handed. */
private class BatchTransport(vararg replies: String) : EngineTransport {
    private val queued = replies.toMutableList()
    val requests = mutableListOf<String>()

    override fun exchange(requestLine: String): String {
        requests += requestLine
        check(queued.isNotEmpty()) { "no scripted answer for $requestLine" }
        return queued.removeAt(0)
    }

    override fun close() {}
}
