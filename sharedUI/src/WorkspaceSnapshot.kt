package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** One vault-local snapshot of the workspace state Onyx currently exposes. */
internal data class WorkspaceSnapshot(
    val version: Int = 1,
    val tabs: List<String>,
    val selectedPath: String?,
    val paneMode: String,
    val selectedTag: String?,
    val starredOnly: Boolean,
)

/** Discards stale paths and unsupported filters before a snapshot can change the visible state. */
internal fun normalizeWorkspace(snapshot: WorkspaceSnapshot, notes: List<NoteRef>): WorkspaceSnapshot {
    require(snapshot.version == 1) { "Unsupported workspace version ${snapshot.version}." }
    val paths = notes.mapTo(mutableSetOf()) { it.path }
    val tabs = snapshot.tabs.filter { it in paths }.distinct().toMutableList()
    val selected = snapshot.selectedPath?.takeIf { it in paths }
    if (selected != null && selected !in tabs) tabs += selected
    val active = selected ?: tabs.lastOrNull()
    val mode = when (snapshot.paneMode) {
        "Document", "Graph", "WholeVault" -> snapshot.paneMode
        else -> NotePaneMode.Document.name
    }
    val tag = snapshot.selectedTag?.takeIf { selectedTag -> notes.any { selectedTag in it.tags } }
    return snapshot.copy(
        tabs = tabs,
        selectedPath = active,
        paneMode = if (active == null) NotePaneMode.Document.name else mode,
        selectedTag = tag,
    )
}

/** Atomically stores one workspace snapshot beside the current vault. */
internal object WorkspaceStore {
    private const val FILE_NAME = "workspace.json"
    private const val MAX_BYTES = 64 * 1024L
    private val json = Json { encodeDefaults = true }

    fun load(vault: Path): WorkspaceSnapshot? {
        val directory = vault.resolve(".onyx")
        if (Files.isSymbolicLink(directory)) throw IOException("The workspace directory cannot be a symlink.")
        if (!Files.exists(directory)) return null
        if (!Files.isDirectory(directory)) throw IOException("The workspace parent is not a directory.")
        val file = directory.resolve(FILE_NAME)
        if (Files.isSymbolicLink(file)) throw IOException("The workspace file cannot be a symlink.")
        if (!Files.exists(file)) return null
        if (!Files.isRegularFile(file)) throw IOException("The workspace path is not a regular file.")
        if (Files.size(file) > MAX_BYTES) throw IOException("The workspace file exceeds the size limit.")
        val source = Files.newBufferedReader(file, StandardCharsets.UTF_8).use { it.readText() }
        return decode(source)
    }

    fun save(vault: Path, snapshot: WorkspaceSnapshot) {
        val directory = vault.resolve(".onyx")
        if (Files.isSymbolicLink(directory)) throw IOException("The workspace directory cannot be a symlink.")
        Files.createDirectories(directory)
        if (!Files.isDirectory(directory)) throw IOException("The workspace parent is not a directory.")
        val file = directory.resolve(FILE_NAME)
        if (Files.isSymbolicLink(file)) throw IOException("The workspace file cannot be a symlink.")
        if (Files.exists(file) && !Files.isRegularFile(file)) {
            throw IOException("The workspace path is not a regular file.")
        }
        val temporary = Files.createTempFile(directory, ".workspace-", ".tmp")
        try {
            Files.newBufferedWriter(temporary, StandardCharsets.UTF_8).use { writer ->
                writer.write(encode(snapshot))
                writer.newLine()
            }
            try {
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun encode(snapshot: WorkspaceSnapshot): String = buildJsonObject {
        put("version", snapshot.version)
        putJsonArray("tabs") { snapshot.tabs.forEach { add(it) } }
        put("selected_path", snapshot.selectedPath?.let(::JsonPrimitive) ?: JsonNull)
        put("pane_mode", snapshot.paneMode)
        put("selected_tag", snapshot.selectedTag?.let(::JsonPrimitive) ?: JsonNull)
        put("starred_only", snapshot.starredOnly)
    }.toString()

    private fun decode(source: String): WorkspaceSnapshot {
        val objectValue = json.parseToJsonElement(source).jsonObject
        val expected = setOf("version", "tabs", "selected_path", "pane_mode", "selected_tag", "starred_only")
        val unknown = objectValue.keys - expected
        require(unknown.isEmpty()) { "Unknown workspace fields: ${unknown.sorted().joinToString()}." }
        val version = requireNotNull(objectValue["version"]?.jsonPrimitive?.intOrNull) {
            "Workspace version is missing or invalid."
        }
        val tabs = requireNotNull(objectValue["tabs"]?.jsonArray) {
            "Workspace tabs are missing or invalid."
        }.map { value ->
            requireNotNull(value.jsonPrimitive.contentOrNull) { "Workspace tab paths must be strings." }
        }
        val selectedPath = objectValue["selected_path"]?.jsonPrimitive?.contentOrNull
        val paneMode = requireNotNull(objectValue["pane_mode"]?.jsonPrimitive?.contentOrNull) {
            "Workspace pane mode is missing or invalid."
        }
        val selectedTag = objectValue["selected_tag"]?.jsonPrimitive?.contentOrNull
        val starredOnly = requireNotNull(objectValue["starred_only"]?.jsonPrimitive?.booleanOrNull) {
            "Workspace starred filter is missing or invalid."
        }
        return WorkspaceSnapshot(version, tabs, selectedPath, paneMode, selectedTag, starredOnly)
    }
}