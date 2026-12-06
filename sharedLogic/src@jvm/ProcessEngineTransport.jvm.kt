package com.dallay.onyx.engine

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/**
 * An [EngineTransport] backed by an `onyx serve` child process, so the graph stays warm between
 * queries.
 *
 * The process lives for as long as this transport does: [close] closes its standard input, which the
 * engine treats as the signal to finish, and waits for it. A process that does not exit in time is
 * terminated. Closing twice is harmless and a request after [close] fails with
 * [EngineTransportException] instead of blocking.
 *
 * The engine writes its diagnostics to standard error and its responses to standard output. This
 * transport discards standard error so a chatty engine can never fill a pipe and stall a request;
 * failures therefore report the process exit code rather than its log.
 *
 * Not thread safe on its own; [OnyxClient] serializes the calls of one transport.
 */
class ProcessEngineTransport private constructor(
    private val process: Process,
    private val command: List<String>,
) : EngineTransport {
    private val requests: BufferedWriter =
        BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))
    private val responses: BufferedReader =
        BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))

    private var closed = false

    /** Whether the child process is still alive. */
    val running: Boolean get() = process.isAlive

    override fun exchange(requestLine: String): String {
        require(!requestLine.contains('\n')) { "a request must be a single line" }
        if (closed) {
            throw EngineTransportException("this transport is closed; create a new one to query $origin")
        }
        try {
            requests.write(requestLine)
            requests.newLine()
            requests.flush()
        } catch (error: IOException) {
            throw EngineTransportException(
                "could not send a request to $origin: ${error.message}${exitDetail()}",
                error,
            )
        }
        val response = try {
            responses.readLine()
        } catch (error: IOException) {
            throw EngineTransportException(
                "could not read a response from $origin: ${error.message}${exitDetail()}",
                error,
            )
        } ?: run {
            // A process that just died may need a moment before its exit code is readable.
            try {
                process.waitFor(EOF_EXIT_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            throw EngineTransportException(
                "$origin closed its output without answering${exitDetail()}",
            )
        }
        return response
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            requests.close()
        } catch (_: IOException) {
            // The engine already went away; there is nothing left to signal.
        }
        try {
            if (!process.waitFor(CLOSE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroy()
                if (!process.waitFor(CLOSE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                }
            }
        } catch (_: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
        }
        try {
            responses.close()
        } catch (_: IOException) {
            // Nothing left to release.
        }
    }

    private fun exitDetail(): String = if (process.isAlive) "" else ", exit code ${process.exitValue()}"

    private val origin: String get() = command.joinToString(" ")

    companion object {
        /** How long [close] waits for the engine to finish on its own. */
        const val CLOSE_TIMEOUT_MS: Long = 5_000L

        /** How long a closed output waits for the exit code before reporting the failure. */
        const val EOF_EXIT_WAIT_MS: Long = 2_000L

        /** Starts `onyx -w <vault> serve` for [vault]. */
        fun launch(binary: Path, vault: Path): ProcessEngineTransport {
            require(Files.isRegularFile(binary)) {
                "no onyx binary at ${binary.toAbsolutePath()}"
            }
            return start(listOf(binary.toString(), "-w", vault.toString(), "serve"))
        }

        /**
         * Starts an arbitrary [command] and speaks the line protocol to it.
         *
         * This is what [launch] uses; it is exposed so a test can drive a process that dies, and so
         * a wrapper script can stand in for the engine binary.
         */
        fun start(command: List<String>): ProcessEngineTransport {
            require(command.isNotEmpty()) { "a command is needed" }
            val builder = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
            val process = try {
                builder.start()
            } catch (error: IOException) {
                throw EngineTransportException(
                    "could not start ${command.first()}: ${error.message}" +
                        " (build the engine with `cd engine && cargo build --release --locked`)",
                    error,
                )
            }
            return ProcessEngineTransport(process, command)
        }
    }
}

/**
 * Finds the `onyx` binary: `ONYX_BIN` first, then a release and a debug build under `engine/`.
 *
 * The search walks up from [startDir] so it works from the repository root, from a module directory
 * and from a test working directory alike. It throws [EngineTransportException] with everything it
 * tried rather than guessing, because a silently absent engine would only surface as a hang later.
 */
fun locateOnyxBinary(
    env: Map<String, String> = System.getenv(),
    startDir: Path = Paths.get("").toAbsolutePath(),
): Path {
    val name = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "onyx.exe" else "onyx"
    val fallbacks = listOf("engine/target/release/$name", "engine/target/debug/$name")
    val tried = mutableListOf<String>()

    val fromEnv = env[ONYX_BIN].orEmpty().trim()
    if (fromEnv.isNotEmpty()) {
        val candidate = Paths.get(fromEnv).toAbsolutePath().normalize()
        tried += "$ONYX_BIN=$fromEnv"
        if (isExecutable(candidate)) return candidate
    }

    var directory: Path? = startDir.toAbsolutePath().normalize()
    while (directory != null) {
        for (fallback in fallbacks) {
            val candidate = directory.resolve(fallback)
            tried += candidate.toString()
            if (isExecutable(candidate)) return candidate
        }
        directory = directory.parent
    }

    throw EngineTransportException(
        "no onyx binary found. Tried $ONYX_BIN and the build directories under engine/:\n" +
            tried.joinToString("\n") { "  $it" } +
            "\nBuild it with `cd engine && cargo build --release --locked`," +
            " or point $ONYX_BIN at an existing binary.",
    )
}

/** The environment variable that overrides [locateOnyxBinary]'s search. */
const val ONYX_BIN: String = "ONYX_BIN"

private fun isExecutable(path: Path): Boolean =
    Files.isRegularFile(path) && (Files.isExecutable(path) || path.fileName.toString().endsWith(".exe"))
