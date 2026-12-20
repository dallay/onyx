package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.LocalGraphOptions
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.graphmodel.WholeVaultColorGroup
import com.dallay.onyx.graphmodel.WholeVaultFilters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class GraphPreferencesStoreTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val scratch = mutableListOf<Path>()

    @AfterTest
    fun tearDown() {
        scope.cancel()
        scratch.forEach(::deleteRecursively)
    }

    @Test
    fun `desktop state restores graph preferences for the same vault`() {
        val root = Files.createTempDirectory("onyx-graph-preferences").also(scratch::add)
        val vault = Files.createDirectory(root.resolve("vault"))
        val recent = PropertiesRecentVaultsStore(root.resolve("recent-vaults.properties"))
        val expected = GraphPreferences(
            localGraphOptions = LocalGraphOptions(depth = 4, outgoing = false, backlinks = true, internalLinks = true),
            wholeVaultFilters = WholeVaultFilters(
                showAttachments = true,
                showTags = true,
                showOrphans = false,
                showUnresolved = true,
                searchQuery = "line:needle",
                colorGroups = listOf(WholeVaultColorGroup("focus", "tag:focus", "coral", visible = false)),
            ),
            localGraphFilters = WholeVaultFilters(
                showAttachments = false,
                showTags = true,
                showOrphans = true,
                showUnresolved = false,
                searchQuery = "path:local",
                colorGroups = listOf(WholeVaultColorGroup("local", "tag:local", "palette-3")),
            ),
        )

        val first = state(recent, vault)
        first.openVault()
        awaitTrue("the first vault to open") { first.openedVault == vault }
        first.updateLocalGraphOptions(expected.localGraphOptions)
        first.updateWholeVaultFilters(expected.wholeVaultFilters)
        first.updateLocalGraphFilters(expected.localGraphFilters)
        runBlocking { first.awaitGraphPreferencesPersisted() }
        assertEquals(expected, recent.graphPreferencesStore.load(vault), first.graphPreferencesError)

        val reopened = state(recent, vault)
        reopened.openVault()
        awaitTrue("the reopened vault to load its graph preferences") {
            reopened.openedVault == vault &&
                reopened.localGraphOptions == expected.localGraphOptions &&
                reopened.wholeVaultFilters == expected.wholeVaultFilters &&
                reopened.localGraphFilters == expected.localGraphFilters
        }

        assertEquals(expected.localGraphOptions, reopened.localGraphOptions)
        assertEquals(expected.wholeVaultFilters, reopened.wholeVaultFilters)
        assertEquals(expected.localGraphFilters, reopened.localGraphFilters)
    }

    @Test
    fun `properties preferences are scoped to normalized vault paths`() {
        val root = Files.createTempDirectory("onyx-graph-preferences-paths").also(scratch::add)
        val file = root.resolve("graph-preferences.properties")
        val vault = root.resolve("vault")
        val otherVault = root.resolve("other-vault")
        val preferences = GraphPreferences(
            localGraphOptions = LocalGraphOptions(depth = 3),
            wholeVaultFilters = WholeVaultFilters(searchQuery = "path:alpha"),
        )
        val store = PropertiesGraphPreferencesStore(file)

        store.save(vault, preferences)

        assertEquals(preferences, store.load(vault.parent.resolve(".").resolve(vault.fileName)))
        assertEquals(GraphPreferences(), store.load(otherVault))
    }

    @Test
    fun `properties store writes an independent local filter namespace`() {
        val root = Files.createTempDirectory("onyx-graph-local-filters").also(scratch::add)
        val file = root.resolve("graph-preferences.properties")
        val vault = Files.createDirectory(root.resolve("vault"))

        PropertiesGraphPreferencesStore(file).save(vault, GraphPreferences())

        val properties = Properties().also { stored ->
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use(stored::load)
        }
        val localPrefix = properties.stringPropertyNames()
            .single { it.endsWith(".local.showAttachments") }
            .removeSuffix("local.showAttachments")
        assertEquals("false", properties.getProperty("${localPrefix}local.showTags"))
        assertEquals("true", properties.getProperty("${localPrefix}local.showOrphans"))
        assertEquals("false", properties.getProperty("${localPrefix}local.showUnresolved"))
        assertEquals("", properties.getProperty("${localPrefix}local.searchQuery"))
        assertEquals("0", properties.getProperty("${localPrefix}local.colorGroups.count"))
        assertEquals("false", properties.getProperty("${localPrefix}whole.showAttachments"))
    }

    @Test
    fun `properties preferences round trip local filters independently from whole vault filters`() {
        val root = Files.createTempDirectory("onyx-local-graph-preferences").also(scratch::add)
        val file = root.resolve("graph-preferences.properties")
        val vault = Files.createDirectory(root.resolve("vault"))
        val expected = GraphPreferences(
            localGraphOptions = LocalGraphOptions(depth = 3, outgoing = false, backlinks = true, internalLinks = true),
            wholeVaultFilters = WholeVaultFilters(searchQuery = "path:global", showTags = true),
            localGraphFilters = WholeVaultFilters(
                showAttachments = true,
                showTags = false,
                showOrphans = false,
                showUnresolved = true,
                searchQuery = "tag:local",
                colorGroups = listOf(WholeVaultColorGroup("local", "line:local", "palette-2", visible = false)),
            ),
        )
        val store = PropertiesGraphPreferencesStore(file)

        store.save(vault, expected)

        assertEquals(expected, store.load(vault))
    }

    @Test
    fun `version one preferences without local filters keep existing settings and default local filters`() {
        val root = Files.createTempDirectory("onyx-old-graph-preferences").also(scratch::add)
        val file = root.resolve("graph-preferences.properties")
        val vault = Files.createDirectory(root.resolve("vault"))
        val expectedOptions = LocalGraphOptions(depth = 4, outgoing = false, backlinks = true, internalLinks = true)
        val expectedWholeFilters = WholeVaultFilters(
            showAttachments = true,
            showTags = true,
            showOrphans = false,
            showUnresolved = true,
            searchQuery = "path:global",
            colorGroups = listOf(WholeVaultColorGroup("global", "tag:global", "palette-1", visible = true)),
        )
        val store = PropertiesGraphPreferencesStore(file)
        store.save(
            vault,
            GraphPreferences(
                localGraphOptions = expectedOptions,
                wholeVaultFilters = expectedWholeFilters,
                localGraphFilters = WholeVaultFilters(searchQuery = "tag:old-local"),
            ),
        )

        val properties = Properties().also { stored ->
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use(stored::load)
        }
        val localPrefix = properties.stringPropertyNames()
            .single { it.endsWith(".local.depth") }
            .removeSuffix("local.depth")
        val preservedOptionKeys = setOf(
            "${localPrefix}local.depth",
            "${localPrefix}local.outgoing",
            "${localPrefix}local.backlinks",
            "${localPrefix}local.internalLinks",
        )
        properties.stringPropertyNames()
            .filter { it.startsWith("${localPrefix}local.") && it !in preservedOptionKeys }
            .forEach(properties::remove)
        Files.newBufferedWriter(file, StandardCharsets.UTF_8).use { writer ->
            properties.store(writer, "legacy v1 graph preferences")
        }

        val restored = store.load(vault)

        assertEquals(expectedOptions, restored.localGraphOptions)
        assertEquals(expectedWholeFilters, restored.wholeVaultFilters)
        assertEquals(WholeVaultFilters(), restored.localGraphFilters)
    }

    @Test
    fun `a corrupt properties file returns default graph preferences`() {
        val root = Files.createTempDirectory("onyx-graph-preferences-corrupt").also(scratch::add)
        val file = root.resolve("graph-preferences.properties")
        Files.writeString(file, "broken=\\uZZZZ\n")

        val loaded = PropertiesGraphPreferencesStore(file).load(root.resolve("vault"))

        assertEquals(GraphPreferences(), loaded)
    }

    private fun state(recent: RecentVaultsStore, vault: Path): OnyxDesktopState = OnyxDesktopState(
        scope = scope,
        engine = object : EngineSessionFactory {
            override fun open(vault: Path): OnyxClient = OnyxClient(PreferencesTransport())
        },
        recent = recent,
    ).also { it.vaultPath = vault.toString() }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("$what did not happen within $AWAIT_TIMEOUT_MS ms")
            Thread.sleep(2L)
        }
    }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        val paths = Files.walk(root)
        try {
            paths.sorted(Comparator.reverseOrder()).forEach { File(it.toString()).delete() }
        } finally {
            paths.close()
        }
    }

    private companion object {
        const val AWAIT_TIMEOUT_MS = 10_000L
    }
}

private class PreferencesTransport : EngineTransport {
    override fun exchange(requestLine: String): String {
        val request = Json.parseToJsonElement(requestLine).jsonObject
        val command = request.getValue("cmd").jsonPrimitive.content
        val result = when (command) {
            "list" -> buildJsonObject {
                putJsonArray("notes") {}
                putJsonArray("warnings") {}
            }

            "tree" -> buildJsonObject {
                putJsonArray("entries") {}
                putJsonArray("warnings") {}
            }

            else -> error("unexpected command $command")
        }
        return buildJsonObject {
            put("id", request.getValue("id"))
            put("ok", true)
            put("result", result)
        }.toString()
    }

    override fun close() = Unit
}