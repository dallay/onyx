package com.dallay.onyx

import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.ProcessEngineTransport
import com.dallay.onyx.engine.locateOnyxBinary
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * The engine binary this window will run, and how it relates to the sources it was built from.
 *
 * [locateOnyxBinary] prefers `engine/target/release/onyx`, which only `cargo build --release` ever
 * rewrites. Editing the engine without rebuilding therefore leaves a binary that answers with the
 * protocol of an older commit, and the window then looks broken while the source is right: a
 * missing protocol field shows up as a missing panel, not as an error.
 *
 * The check here is deliberately cheap — modification times of the binary and of the engine's own
 * sources, nothing hashed and nothing spawned — because it runs once, at launch, on the UI thread.
 */
internal data class EngineBinary(
    /** The binary the session factory will start. */
    val path: Path,
    /** The newest engine source that is newer than [path], or `null` when the binary is current. */
    val staleSource: Path?,
) {
    /**
     * The one sentence the window shows when there is something to say, or `null` when [staleSource]
     * is `null` and the binary is current.
     *
     * It names the binary — the fact the user cannot otherwise see — and both ways to replace it.
     * It never blocks anything: the app keeps running the binary it found, so a stale engine costs
     * the missing feature and the notice, not the session.
     */
    val notice: String?
        get() {
            val source = staleSource ?: return null
            return "The engine this window runs is out of date: $path is older than $source. " +
                "Rebuild it with `cargo build --release --manifest-path engine/Cargo.toml`, or run " +
                "`bash tools/build-engine.sh` to rebuild the desktop binary and the mobile libraries " +
                "together."
        }
}

/**
 * Resolves the engine binary the way [locateOnyxBinary] does and measures it against the sources
 * under the `engine/` directory it was built in.
 *
 * A binary that lives outside an `engine/` checkout — an installed one, or one named by [ONYX_BIN]
 * from somewhere else — has no sources to be wrong about, so it is never reported as stale.
 */
internal fun resolveEngineBinary(
    env: Map<String, String> = System.getenv(),
    startDir: Path = Paths.get("").toAbsolutePath(),
): EngineBinary {
    val binary = locateOnyxBinary(env, startDir)
    return EngineBinary(path = binary, staleSource = newestSourceNewerThan(binary))
}

/**
 * The freshness notice for the binary this window will run, or `null` when there is none.
 *
 * Resolving a binary is best-effort here, because nothing in the window depends on it: a binary
 * that cannot be found, or an [ONYX_BIN] that is not a path, is reported by the vault open — which
 * is where the user asked for an engine — in the window's own banner. Two sentences about one
 * missing file would only be one sentence too many.
 */
internal fun engineBinaryNotice(
    env: Map<String, String> = System.getenv(),
    startDir: Path = Paths.get("").toAbsolutePath(),
): String? = try {
    resolveEngineBinary(env, startDir).notice
} catch (_: Exception) {
    null
}

/** How deep a source tree is walked; `engine/src` is flat, and this bounds a surprise. */
private const val SOURCE_DEPTH: Int = 8

/** The directory name of the engine crate, and of its sources inside it. */
private const val ENGINE_DIRECTORY: String = "engine"
private const val SOURCE_DIRECTORY: String = "src"

/**
 * The newest file under the `engine/` checkout that holds [binary] and is newer than it, or `null`.
 *
 * Only the crate's own sources count: `src/**/*.rs`, `Cargo.toml`, `Cargo.lock` and an optional
 * `build.rs`. Walking `engine/` itself would drag `target/` in — hundreds of megabytes that say
 * nothing about whether the binary is current — so the walk starts at `src` and never leaves it.
 */
private fun newestSourceNewerThan(binary: Path): Path? {
    val built = modificationTime(binary) ?: return null
    val engine = engineRootOf(binary) ?: return null

    var newest: Path? = null
    var newestTime = built
    fun consider(candidate: Path) {
        val time = modificationTime(candidate) ?: return
        if (time > newestTime) {
            newestTime = time
            newest = candidate
        }
    }

    consider(engine.resolve("Cargo.toml"))
    consider(engine.resolve("Cargo.lock"))
    consider(engine.resolve("build.rs"))

    val sources = engine.resolve(SOURCE_DIRECTORY)
    if (Files.isDirectory(sources)) {
        walkSources(sources) { candidate -> consider(candidate) }
    }
    return newest
}

/** Hands every Rust source under [root] to [consider], stopping at [SOURCE_DEPTH]. */
private fun walkSources(root: Path, consider: (Path) -> Unit) {
    try {
        Files.walkFileTree(
            root,
            emptySet(),
            SOURCE_DEPTH,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                    if (attributes.isRegularFile && file.fileName.toString().endsWith(".rs")) {
                        consider(file)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE
            },
        )
    } catch (_: IOException) {
        // An unreadable source tree is not a staleness verdict; the binary is used as it is.
    } catch (_: SecurityException) {
        // Same: the check may look, but it must never stop the window from opening.
    }
}

/** The `engine/` directory [binary] was built in, or `null` when it was built outside one. */
private fun engineRootOf(binary: Path): Path? {
    var directory = binary.toAbsolutePath().normalize().parent
    while (directory != null) {
        val name = directory.fileName?.toString()
        if (name == ENGINE_DIRECTORY && Files.isRegularFile(directory.resolve("Cargo.toml"))) {
            return directory
        }
        directory = directory.parent
    }
    return null
}

private fun modificationTime(path: Path): Long? = try {
    Files.getLastModifiedTime(path).toMillis()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/** The environment variable that pre-fills the vault field when the window opens. */
const val ONYX_VAULT: String = "ONYX_VAULT"

/** The environment variable that points the recent-vaults file at another path. */
const val ONYX_RECENT_VAULTS: String = "ONYX_RECENT_VAULTS"

/**
 * The file this window keeps its recent vaults in: `recent-vaults.properties` inside the per-user
 * application-data directory of the platform.
 *
 * [ONYX_RECENT_VAULTS] points it at another file, which is how a launch keeps its history in a
 * scratch directory instead of the user's home — the same override convention as [ONYX_VAULT] and
 * the engine's own `ONYX_BIN`. Android has no such directory and hands the shared store a file under
 * its own `filesDir` instead, which is the only part of this that is the host's business.
 */
fun defaultRecentVaultsFile(): Path {
    val override = System.getenv(ONYX_RECENT_VAULTS).orEmpty().trim()
    if (override.isNotEmpty()) return Paths.get(override).toAbsolutePath().normalize()

    val home = Paths.get(System.getProperty("user.home").orEmpty())
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val directory = when {
        os.startsWith("windows") ->
            Paths.get(System.getenv("APPDATA") ?: home.resolve("AppData/Roaming").toString())
                .resolve("Onyx")

        os.startsWith("mac") -> home.resolve("Library/Application Support/Onyx")

        else -> Paths.get(System.getenv("XDG_DATA_HOME") ?: home.resolve(".local/share").toString())
            .resolve("onyx")
    }
    return directory.resolve("recent-vaults.properties")
}

/**
 * The factory this window uses: one `onyx serve` child process per opened vault.
 *
 * The transport is the desktop's own because starting a process is: Android cannot spawn an
 * executable from its sandbox and answers over JNI instead, with the same client on top.
 */
fun serveEngineSessions(): EngineSessionFactory = object : EngineSessionFactory {
    override fun open(vault: Path): OnyxClient =
        OnyxClient(ProcessEngineTransport.launch(locateOnyxBinary(), vault))

    /**
     * A second child process of the same binary, for the whole-vault queries.
     *
     * `graph-all` and `layout` are newer than the payload types the shared client declares, so the
     * window speaks them over a transport of its own (see `WholeVaultEngine`). Spawning a process is
     * the desktop's own capability — Android answers over JNI and has none of this — and the window
     * closes the transport when the run ends, so a whole-vault visit is one session and not a second
     * engine kept alive beside the first.
     */
    override fun openWholeVault(vault: Path): EngineTransport =
        ProcessEngineTransport.launch(locateOnyxBinary(), vault)
}

/** The vault the window's field starts with, as `ONYX_VAULT` named it, or empty. */
fun initialVaultPathFromEnvironment(): String = System.getenv(ONYX_VAULT).orEmpty().trim()
