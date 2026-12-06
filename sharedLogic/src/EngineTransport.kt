package com.dallay.onyx.engine

/**
 * The single operation [OnyxClient] needs from whatever carries the protocol.
 *
 * The protocol is JSON by lines: one request line in, exactly one response line out, in order. A
 * transport owns the connection to the engine, so it also owns closing it; implementations must be
 * safe to close more than once.
 *
 * **`@Throws` is part of the contract.** A host written in Swift implements this interface, and
 * Kotlin/Native terminates the process for an exception that crosses into Objective-C from a
 * function that does not declare it. Annotating [exchange] is what turns a failed request into a
 * Swift error the host can catch, instead of a dead app.
 */
interface EngineTransport : AutoCloseable {
    /**
     * Writes [requestLine] as one line and returns the one response line.
     *
     * [requestLine] must be a single-line JSON object. Implementations must not return `null` or a
     * partial line: when no answer can be read, they throw [EngineTransportException].
     *
     * @throws EngineTransportException when no answer can be read.
     */
    @Throws(EngineTransportException::class)
    fun exchange(requestLine: String): String

    /** Releases whatever backs this transport. Calling it twice must be harmless. */
    override fun close() {}
}

/**
 * Base type for every failure a client of the local engine reports.
 *
 * The two subtypes let a caller tell a rejected query (`ok: false`, the process is still usable)
 * from a broken connection (a new transport is needed) without inspecting raw protocol data.
 */
sealed class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The engine answered with `ok: false`.
 *
 * [engineMessage] is the engine's `error` text verbatim, e.g. `Note not found: "Missing"`. The
 * connection stays open, so the caller can ask again.
 */
class EngineRequestException(
    val requestId: Long,
    val command: String,
    val engineMessage: String,
) : EngineException("onyx $command failed: $engineMessage")

/** No usable answer arrived: the engine is missing, dead, already closed, or off protocol. */
class EngineTransportException(
    message: String,
    cause: Throwable? = null,
) : EngineException(message, cause)
