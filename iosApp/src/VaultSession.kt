package com.dallay.onyx

import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.OnyxClient
import com.dallay.onyx.engine.ShowResult

/**
 * One engine session for the iOS host, with every failure turned into a value.
 *
 * **Why this exists.** Kotlin/Native does not carry exceptions into Swift: a Kotlin `throw` that
 * reaches the Objective-C boundary terminates the process, because a Kotlin protocol method has no
 * `throws` on the Swift side. The shared [OnyxClient] reports a rejected request by throwing
 * [EngineException], and a vault the engine cannot read answers `ok: false` on every query, so a
 * host that called the client directly would die instead of showing the engine's message. Each
 * method below answers with the payload **or** that message, which the SwiftUI screen renders as
 * text.
 *
 * **Threading.** The host runs these calls on one serial queue, off the main thread, and shares the
 * single session between them; the shared client serializes them a second time, so a request and
 * its answer stay together.
 */
class VaultSession(transport: EngineTransport) : AutoCloseable {
    private val client = OnyxClient(transport)

    /** The notes of the vault, sorted the way the desktop pane sorts them, or the message why not. */
    fun notes(): NotesAnswer = answer({ NotesAnswer(error = it) }) {
        NotesAnswer(
            notes = client.list().notes
                .sortedWith(compareBy({ it.title.lowercase() }, { it.path })),
        )
    }

    /** The note [target] names, or the message why the engine could not show it. */
    fun show(target: String): NoteAnswer = answer({ NoteAnswer(error = it) }) {
        NoteAnswer(note = client.show(target))
    }

    /** The notes whose relationships point at [target], or the message why they could not be read. */
    fun backlinks(target: String): BacklinksAnswer = answer({ BacklinksAnswer(error = it) }) {
        BacklinksAnswer(backlinks = client.backlinks(target).backlinks)
    }

    /**
     * Replaces the body of [target] with [body] and answers the note as it now reads, or the
     * engine's own message. A rejected edit leaves the file untouched.
     */
    fun save(target: String, body: String): NoteAnswer = answer({ NoteAnswer(error = it) }) {
        NoteAnswer(note = client.setBody(target, body))
    }

    /** Closes the session. Harmless when called twice, which the host may do. */
    override fun close() {
        try {
            client.close()
        } catch (failure: Throwable) {
            // Nothing is left to report to: the session is going away either way.
        }
    }

    /** Runs [block] and turns any failure into the text [onFailure] builds from it. */
    private inline fun <T> answer(onFailure: (String) -> T, block: () -> T): T = try {
        block()
    } catch (failure: EngineException) {
        onFailure(failure.message ?: "the engine reported a failure without a message")
    } catch (failure: Throwable) {
        onFailure("unexpected failure: ${failure.message}")
    }
}

/** The notes of the vault, or the message explaining why they could not be listed. */
class NotesAnswer(val notes: List<NoteRef> = emptyList(), val error: String? = null)

/** One note as the engine shows it, or the message explaining why it could not be shown. */
class NoteAnswer(val note: ShowResult? = null, val error: String? = null)

/** The notes whose relationships point at the selected note, or the message explaining why not. */
class BacklinksAnswer(val backlinks: List<Backlink> = emptyList(), val error: String? = null)
