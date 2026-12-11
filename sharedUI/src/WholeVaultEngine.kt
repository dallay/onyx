package com.dallay.onyx

import com.dallay.onyx.engine.EngineRequestException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.EngineTransportException
import com.dallay.onyx.graphmodel.VaultEdge
import com.dallay.onyx.graphmodel.VaultGraph
import com.dallay.onyx.graphmodel.VaultNote
import com.dallay.onyx.graphmodel.VaultNodeType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The whole vault as `graph-all` publishes it: graph nodes once, relationships as index triples.
 *
 * `edges` arrives as `[source, target, predicate]` with the predicate a slot in [predicates], which
 * is what keeps a vault of thirteen thousand notes to a fraction of the payload the filtered
 * `graph` answers with.
 */
internal data class VaultGraphAnswer(
    val nodes: List<VaultNodeAnswer> = emptyList(),
    val predicates: List<String> = emptyList(),
    val edges: List<List<Int>> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val noteCount: Int get() = nodes.count { it.nodeType == VaultNodeType.Note }
}

/** One node of `graph-all`: its slot, path, title, note kind, tags and filterable type. */
internal data class VaultNodeAnswer(
    val index: Int,
    val id: String,
    val path: String,
    val title: String,
    val kind: String,
    val tags: List<String>,
    val nodeType: VaultNodeType,
    val createdAt: Long? = null,
    val modifiedAt: Long? = null,
)

/**
 * One call of `layout`: where every note ended up and whether the simulation settled.
 *
 * `offset` is the total number of iterations that have run, including earlier chunks, and `points`
 * is `x, y` per note in the order [VaultGraphAnswer.nodes] publishes. The layout is resumable, so a
 * caller can run it in chunks and draw the picture as it comes to rest instead of waiting in one
 * block.
 */
internal data class VaultLayoutAnswer(
    val points: List<Float> = emptyList(),
    val nodes: Int = 0,
    val offset: Int = 0,
    val converged: Boolean = false,
    val tolerance: Float = 0f,
    val movement: Float = 0f,
    val seed: Long = 0,
    val millis: Long = 0,
)

/**
 * The two whole-vault queries the engine answers and the shared client does not carry yet.
 *
 * `OnyxClient` in `sharedLogic` declares its payload types one by one, and this repository's
 * boundary keeps that module closed for this change, so the two commands are spoken here over the
 * very same [EngineTransport] a desktop client already owns. The envelope rules are the client's,
 * restated for these two commands only and enforced the same way: one id echoed, `ok` false reported
 * as [EngineRequestException] with the engine's own words, and a payload that does not decode
 * reported as a broken transport rather than a crash.
 *
 * It is not a second client: it knows nothing but `graph-all`, `layout`, and how to close the
 * transport it was handed.
 */
internal class WholeVaultEngine(private val transport: EngineTransport) : AutoCloseable {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private var lastRequestId = 0L

    /** The whole vault: every note once, every relationship as three numbers. */
    fun graph(): VaultGraphAnswer = call("graph-all") { result -> readVaultGraph(result) }

    /**
     * One call of the force layout.
     *
     * [points] resumes a run that has already done [offset] iterations: passing the answer's own
     * points and offset back continues the cooling schedule where it left off, so the picture is the
     * same one a single long run would have produced.
     */
    fun layout(
        seed: Long,
        iterations: Int,
        budget: Int,
        offset: Int,
        points: FloatArray,
    ): VaultLayoutAnswer = call("layout", buildJsonObject {
        put("seed", seed)
        put("iterations", iterations)
        put("budget", budget)
        put("offset", offset)
        if (points.isNotEmpty()) {
            putJsonArray("points") { points.forEach { value -> add(JsonPrimitive(value)) } }
        }
    }) { result -> readLayout(result) }

    /** Closes the transport this was handed; the caller owns nothing else to release. */
    override fun close() {
        transport.close()
    }

    private fun <T> call(
        command: String,
        params: JsonObject = JsonObject(emptyMap()),
        decode: (JsonElement) -> T,
    ): T {
        val id = ++lastRequestId
        val request = buildJsonObject {
            put("id", id)
            put("cmd", command)
            params.forEach { (key, value) -> put(key, value) }
        }
        val line = transport.exchange(json.encodeToString(JsonObject.serializer(), request))
        val response = try {
            json.parseToJsonElement(line).jsonObject
        } catch (failure: IllegalArgumentException) {
            throw EngineTransportException(
                "onyx $command answered with a line that is not a JSON object: $line",
                failure,
            )
        }
        val ok = (response["ok"] as? JsonPrimitive)?.booleanOrNull
            ?: throw EngineTransportException("onyx $command answered without a boolean \"ok\": $line")
        if (!ok) {
            val message = (response["error"] as? JsonPrimitive)?.jsonPrimitive?.content
                ?: "the engine reported a failure without a message"
            throw EngineRequestException(requestId = id, command = command, engineMessage = message)
        }
        if (response["id"] != JsonPrimitive(id)) {
            throw EngineTransportException(
                "onyx $command answered request $id with id ${response["id"]}: the response belongs to another request",
            )
        }
        val result = response["result"]
            ?: throw EngineTransportException("onyx $command answered ok without a \"result\": $line")
        return try {
            decode(result)
        } catch (failure: IllegalArgumentException) {
            throw EngineTransportException(
                "onyx $command answered with a result that does not match the protocol: ${failure.message}",
                failure,
            )
        }
    }
}

/**
 * Reads a `graph-all` answer.
 *
 * The payload is read field by field rather than through a generated serializer: `sharedUI` does not
 * carry the serialization compiler plugin, and the shape is small enough that naming what it requires
 * is cheaper than adding one for two commands. A field that is missing or of the wrong shape is
 * reported as a protocol failure by the caller, with the command's own name in the message.
 */
private fun readVaultGraph(result: JsonElement): VaultGraphAnswer {
    val answer = result.jsonObject
    val nodes = answer["nodes"]?.jsonArray?.map { element ->
        val node = element.jsonObject
        val path = node.getValue("path").jsonPrimitive.content
        VaultNodeAnswer(
            index = node.getValue("index").jsonPrimitive.int,
            id = node["id"]?.jsonPrimitive?.content ?: path,
            path = path,
            title = node.getValue("title").jsonPrimitive.content,
            kind = node.getValue("kind").jsonPrimitive.content,
            tags = node["tags"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
            createdAt = node["createdAt"]?.jsonPrimitive?.longOrNull,
            modifiedAt = node["modifiedAt"]?.jsonPrimitive?.longOrNull,
            nodeType = when (node["node_type"]?.jsonPrimitive?.content) {
                null, "note" -> VaultNodeType.Note
                "attachment" -> VaultNodeType.Attachment
                "tag" -> VaultNodeType.Tag
                "unresolved" -> VaultNodeType.Unresolved
                else -> throw IllegalArgumentException("a graph node has an unknown \"node_type\"")
            },
        )
    } ?: throw IllegalArgumentException("a graph-all answer needs a \"nodes\" array")
    val predicates = answer["predicates"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
    val edges = answer["edges"]?.jsonArray?.map { element ->
        element.jsonArray.map { it.jsonPrimitive.int }
    } ?: throw IllegalArgumentException("a graph-all answer needs an \"edges\" array")
    val warnings = answer["warnings"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
    return VaultGraphAnswer(nodes = nodes, predicates = predicates, edges = edges, warnings = warnings)
}

/** Reads a `layout` answer: the positions, and how far the simulation got. */
private fun readLayout(result: JsonElement): VaultLayoutAnswer {
    val answer = result.jsonObject
    val points = answer["points"]?.jsonArray?.map { it.jsonPrimitive.float } ?: emptyList()
    return VaultLayoutAnswer(
        points = points,
        nodes = answer["nodes"]?.jsonPrimitive?.int ?: 0,
        offset = answer["offset"]?.jsonPrimitive?.int ?: 0,
        converged = answer["converged"]?.jsonPrimitive?.boolean ?: false,
        tolerance = answer["tolerance"]?.jsonPrimitive?.float ?: 0f,
        movement = answer["movement"]?.jsonPrimitive?.float ?: 0f,
        seed = answer["seed"]?.jsonPrimitive?.long ?: 0L,
        millis = answer["millis"]?.jsonPrimitive?.long ?: 0L,
    )
}

/** The edges of a `graph-all` answer as the model's own, resolving each predicate slot once. */
internal fun VaultGraphAnswer.toVaultGraph(): VaultGraph {
    val notes = nodes.map { note ->
        VaultNote(
            index = note.index,
            id = note.id,
            path = note.path,
            title = note.title,
            kind = note.kind,
            tags = note.tags,
            type = note.nodeType,
            createdAt = note.createdAt,
            modifiedAt = note.modifiedAt,
        )
    }
    val relationships = edges.mapNotNull { triple ->
        if (triple.size != 3) return@mapNotNull null
        val predicate = predicates.getOrNull(triple[2]) ?: return@mapNotNull null
        VaultEdge(triple[0], triple[1], predicate)
    }
    return VaultGraph(notes, relationships)
}

/**
 * Where a loading whole-vault picture is, so the pane can say what it is doing and how far it is.
 *
 * The layout runs in chunks, so the second phase reports real progress: how many iterations have
 * run out of the ones the cooling schedule allows. Nothing here is a timer.
 */
internal data class WholeVaultProgress(
    /** Whether the vault is still being read, as opposed to being laid out. */
    val reading: Boolean,
    /** How many notes the vault holds, once the reading answered; `0` before that. */
    val notes: Int,
    /** How many relationships it holds, once the reading answered. */
    val edges: Int,
    /** How many layout iterations have run. */
    val done: Int,
    /** How many the cooling schedule allows. */
    val total: Int,
) {
    /** How far the layout is, `0..1`; `0` while the vault is still being read. */
    val fraction: Float
        get() = if (reading || total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}
