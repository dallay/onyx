package com.dallay.onyx

import com.dallay.onyx.engine.LocalGraphOptions
import com.dallay.onyx.graphmodel.WholeVaultColorGroup
import com.dallay.onyx.graphmodel.WholeVaultFilters
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Base64
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** Graph options that are restored with one normalized vault path. */
data class GraphPreferences(
    val localGraphOptions: LocalGraphOptions = LocalGraphOptions(),
    val wholeVaultFilters: WholeVaultFilters = WholeVaultFilters(),
)

/** Loads and saves graph preferences independently for each vault. */
interface GraphPreferencesStore {
    fun load(vault: Path): GraphPreferences

    fun save(vault: Path, preferences: GraphPreferences)
}

/** Session-scoped preference storage for tests and stores that do not persist data. */
class InMemoryGraphPreferencesStore : GraphPreferencesStore {
    private val preferences = mutableMapOf<String, GraphPreferences>()

    @Synchronized
    override fun load(vault: Path): GraphPreferences = preferences[key(vault)] ?: GraphPreferences()

    @Synchronized
    override fun save(vault: Path, preferences: GraphPreferences) {
        this.preferences[key(vault)] = preferences
    }

    private fun key(vault: Path): String = vault.toAbsolutePath().normalize().toString()
}

/** Stores per-vault graph preferences beside the host's recent-vaults file. */
class PropertiesGraphPreferencesStore(file: Path) : GraphPreferencesStore {
    private val file = file.toAbsolutePath().normalize()
    private val lock = locks.computeIfAbsent(this.file) { Any() }

    override fun load(vault: Path): GraphPreferences = synchronized(lock) {
        try {
            val properties = readProperties()
            if (properties.getProperty(FORMAT_VERSION_KEY) != FORMAT_VERSION) {
                GraphPreferences()
            } else {
                properties.graphPreferences(prefixFor(vault))
            }
        } catch (_: IOException) {
            GraphPreferences()
        } catch (_: IllegalArgumentException) {
            GraphPreferences()
        } catch (_: SecurityException) {
            GraphPreferences()
        }
    }

    override fun save(vault: Path, preferences: GraphPreferences) = synchronized(lock) {
        val properties = try {
            readProperties()
        } catch (_: IOException) {
            Properties()
        } catch (_: IllegalArgumentException) {
            Properties()
        } catch (_: SecurityException) {
            Properties()
        }
        val prefix = prefixFor(vault)
        properties.stringPropertyNames()
            .filter { it.startsWith(prefix) }
            .forEach(properties::remove)
        properties.setProperty(FORMAT_VERSION_KEY, FORMAT_VERSION)
        properties.setProperty("${prefix}local.depth", preferences.localGraphOptions.depth.toString())
        properties.setProperty("${prefix}local.outgoing", preferences.localGraphOptions.outgoing.toString())
        properties.setProperty("${prefix}local.backlinks", preferences.localGraphOptions.backlinks.toString())
        properties.setProperty("${prefix}local.internalLinks", preferences.localGraphOptions.internalLinks.toString())

        val filters = preferences.wholeVaultFilters
        properties.setProperty("${prefix}whole.showAttachments", filters.showAttachments.toString())
        properties.setProperty("${prefix}whole.showTags", filters.showTags.toString())
        properties.setProperty("${prefix}whole.showOrphans", filters.showOrphans.toString())
        properties.setProperty("${prefix}whole.showUnresolved", filters.showUnresolved.toString())
        properties.setProperty("${prefix}whole.searchQuery", filters.searchQuery)
        properties.setProperty("${prefix}whole.colorGroups.count", filters.colorGroups.size.toString())
        filters.colorGroups.forEachIndexed { index, group ->
            val groupPrefix = "${prefix}whole.colorGroups.$index."
            properties.setProperty("${groupPrefix}id", group.id)
            properties.setProperty("${groupPrefix}query", group.query)
            properties.setProperty("${groupPrefix}color", group.color)
            properties.setProperty("${groupPrefix}visible", group.visible.toString())
        }
        writeProperties(properties)
    }

    private fun readProperties(): Properties = Properties().also { properties ->
        if (Files.isRegularFile(file)) {
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use(properties::load)
        }
    }

    private fun writeProperties(properties: Properties) {
        val parent = requireNotNull(file.parent) { "Graph preferences must be stored in a file, not a filesystem root." }
        Files.createDirectories(parent)
        val temporary = Files.createTempFile(parent, ".graph-preferences-", ".tmp")
        try {
            Files.newBufferedWriter(temporary, StandardCharsets.UTF_8).use { writer ->
                properties.store(writer, "Onyx graph preferences")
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

    private fun prefixFor(vault: Path): String {
        val normalized = vault.toAbsolutePath().normalize().toString()
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(normalized.toByteArray(StandardCharsets.UTF_8))
        return "vault.$encoded."
    }

    private fun Properties.graphPreferences(prefix: String): GraphPreferences {
        val defaults = GraphPreferences()
        if (getProperty("${prefix}local.depth") == null) return defaults

        val depth = getProperty("${prefix}local.depth")?.toIntOrNull()?.takeIf { it in 1..5 } ?: return defaults
        val outgoing = strictBoolean("${prefix}local.outgoing") ?: return defaults
        val backlinks = strictBoolean("${prefix}local.backlinks") ?: return defaults
        val internalLinks = strictBoolean("${prefix}local.internalLinks") ?: return defaults
        val showAttachments = strictBoolean("${prefix}whole.showAttachments") ?: return defaults
        val showTags = strictBoolean("${prefix}whole.showTags") ?: return defaults
        val showOrphans = strictBoolean("${prefix}whole.showOrphans") ?: return defaults
        val showUnresolved = strictBoolean("${prefix}whole.showUnresolved") ?: return defaults
        val searchQuery = getProperty("${prefix}whole.searchQuery") ?: return defaults
        val groupCount = getProperty("${prefix}whole.colorGroups.count")
            ?.toIntOrNull()
            ?.takeIf { it in 0..MAX_COLOR_GROUPS }
            ?: return defaults
        val groups = (0 until groupCount).map { index ->
            val groupPrefix = "${prefix}whole.colorGroups.$index."
            val id = getProperty("${groupPrefix}id") ?: return defaults
            val query = getProperty("${groupPrefix}query") ?: return defaults
            val color = getProperty("${groupPrefix}color") ?: return defaults
            val visible = strictBoolean("${groupPrefix}visible") ?: return defaults
            WholeVaultColorGroup(id = id, query = query, color = color, visible = visible)
        }

        return GraphPreferences(
            localGraphOptions = LocalGraphOptions(
                depth = depth,
                outgoing = outgoing,
                backlinks = backlinks,
                internalLinks = internalLinks,
            ),
            wholeVaultFilters = WholeVaultFilters(
                showAttachments = showAttachments,
                showTags = showTags,
                showOrphans = showOrphans,
                showUnresolved = showUnresolved,
                searchQuery = searchQuery,
                colorGroups = groups,
            ),
        )
    }

    private fun Properties.strictBoolean(key: String): Boolean? = when (getProperty(key)) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private companion object {
        const val FORMAT_VERSION = "1"
        const val FORMAT_VERSION_KEY = "format.version"
        const val MAX_COLOR_GROUPS = 10_000
        val locks = ConcurrentHashMap<Path, Any>()
    }
}