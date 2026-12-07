package com.dallay.onyx

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The blocks of one note body, parsed off the thread that composes.
 *
 * `parseMarkdown` used to run inside a `remember(body)` in the note pane, which put the whole parse
 * of a long note inside the frame that opened it. Obsidian refuses to parse more than 32 KB on its
 * main thread and hands the rest to a worker (see `docs/obsidian-techniques.md`); this is the same
 * decision in the cheapest shape our architecture allows — no worker, no threshold, one coroutine
 * on [Dispatchers.Default].
 *
 * The two rules that make it safe to publish parsed blocks into the composition:
 *
 * - **Nothing is replaced out of order.** Every [load] takes a generation, and a parse whose
 *   generation is stale is dropped instead of published, so a slow parse of note A can never
 *   overwrite note B that the user asked for afterwards. The previous job is cancelled as well;
 *   the generation is what makes the answer irrelevant even when the parse had already started.
 * - **The pane is never emptied to wait.** [document] keeps answering the last parsed body while
 *   the next one is on its way, so switching notes shows the previous blocks for a frame or two
 *   rather than a blank pane. A caller with no previous document yet ([document] is `null`) draws
 *   its own quiet placeholder.
 *
 * [document] is snapshot state because the composition reads it; [load] does not touch it until
 * the parse has finished, so a `LaunchedEffect(body)` is the only thing a caller needs.
 *
 * There is deliberately no "parsing" flag on top of that: a pane that has something to say about
 * progress either says a written sentence or animates a spinner, and a spinner is a frame source
 * that never stops. The one thing the pane needs to know is whether it has a document to draw, and
 * `document == null` answers that.
 */
@Stable
class NoteBodyLoader(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val parse: (String) -> MarkdownDocument = ::parseMarkdown,
) {
    /**
     * The blocks of the body last published, or `null` until the first one lands.
     *
     * It is *not* cleared when a new body is asked for: the pane keeps drawing it until the newer
     * document arrives, which is what keeps a note switch from costing a blank frame.
     */
    var document: MarkdownDocument? by mutableStateOf(null)
        private set

    /** Which generation is the current one: any parse that answers an older one is dropped. */
    private var generation = 0

    /** The parse still running, cancelled by the next [load] so two bodies never race on screen. */
    private var job: Job? = null

    /**
     * Parses [body] on [dispatcher] and publishes the document as [document] when it is still the
     * latest body asked for.
     *
     * Returns the work rather than waiting for it, so a caller on the composition thread returns to
     * its frame immediately. The `Job` is mostly useful to a test: nothing in the app waits on it.
     */
    fun load(body: String): Job {
        generation += 1
        val mine = generation
        job?.cancel()
        val work = scope.launch {
            val parsed = withContext(dispatcher) { parse(body) }
            if (mine != generation) return@launch
            document = parsed
        }
        job = work
        return work
    }
}
