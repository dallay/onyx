package com.dallay.onyx

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.max

/**
 * The page preview's decisions, apart from anything that draws: when a hover becomes a preview,
 * when a mouse-out finally dismisses one, and what Escape or a click elsewhere does.
 *
 * Obsidian calls the capability `page-preview`: hovering a wikilink opens a small preview of the
 * target's rendered body. The timing is the whole point — a pointer that crosses a note's body
 * must not open and close previews the whole way — so the machine owns three timings the tests
 * pin:
 *
 * - **Debounce.** A hover shows nothing until the pointer has stayed on one link for
 *   [PAGE_PREVIEW_HOVER_DEBOUNCE_MS]. Moving within the same link does not restart the wait, so a
 *   jittering pointer still gets its preview; entering another link replaces the wait.
 * - **Grace.** A mouse-out does not hide the preview at once: the pointer may be travelling to
 *   another link, and entering one within [PAGE_PREVIEW_DISMISS_GRACE_MS] cancels the dismissal
 *   (the new link then owes its own debounce, after which the preview is replaced).
 * - **Dismiss now.** Escape and a click elsewhere hide the preview at once, with no grace.
 *
 * The composition drives the machine with its own clock — [clock] answers the time, and
 * [advance] applies whatever is due by then, which is what [nextDueAt] tells the composition to
 * wait for. A test hands in a fake clock instead of sleeping.
 */
class PagePreviewMachine(private val clock: () -> Long = System::currentTimeMillis) {

    /** The target whose preview is on screen, or `null` while none is. */
    var previewTarget: String?
        get() = shownTarget
        private set(value) {
            shownTarget = value
        }

    /** The link the pointer last entered and is waiting out the debounce on, if any. */
    private var pendingTarget by mutableStateOf<String?>(null)

    /** When [pendingTarget] becomes the preview, in [clock]'s time. */
    private var pendingAt: Long = 0

    /** When a shown preview's grace runs out, or `0` while no dismissal is scheduled. */
    private var graceUntil by mutableStateOf(0L)

    /** Who is hosting the shown preview — the text block the pointer entered last. */
    internal var host: Any? by mutableStateOf(null)
        private set

    private var shownTarget: String? by mutableStateOf(null)

    /** The pointer entered [target], hosted by the text block [host]. */
    fun hoverStarted(target: String, host: Any? = null) {
        graceUntil = 0
        if (target == shownTarget) {
            // The same link again — or a second span of it — keeps the preview exactly as it is.
            if (host != null) this.host = host
            return
        }
        if (target == pendingTarget) return
        pendingTarget = target
        pendingAt = clock() + PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        if (host != null) this.host = host
    }

    /** The pointer left the link it was on. */
    fun hoverEnded() {
        pendingTarget = null
        if (shownTarget != null && graceUntil == 0L) {
            graceUntil = clock() + PAGE_PREVIEW_DISMISS_GRACE_MS
        }
    }

    /** Applies whatever the clock says is due: a hover that waited long enough, a grace that ran out. */
    fun advance() {
        val now = clock()
        val pending = pendingTarget
        if (pending != null && now >= pendingAt) {
            shownTarget = pending
            pendingTarget = null
            graceUntil = 0
        }
        if (shownTarget != null && graceUntil > 0 && graceUntil <= now) {
            shownTarget = null
            host = null
            graceUntil = 0
        }
    }

    /** Hides the preview at once and cancels everything on the way — Escape and a click elsewhere. */
    fun dismissNow() {
        shownTarget = null
        pendingTarget = null
        graceUntil = 0
    }

    /** Shows [target]'s preview at once, without waiting out a debounce — the context menu's route. */
    fun showNow(target: String, host: Any? = null) {
        pendingTarget = null
        graceUntil = 0
        shownTarget = target
        if (host != null) this.host = host
    }

    /** When the machine's next transition is due, or `null` while nothing is scheduled. */
    fun nextDueAt(): Long? {
        val due = buildList {
            pendingTarget?.let { add(max(pendingAt, 0L)) }
            if (graceUntil > 0) add(graceUntil)
        }
        return due.minOrNull()
    }
}

/** How long a hover waits before it opens the preview, so quick pointer travel never flickers one open. */
const val PAGE_PREVIEW_HOVER_DEBOUNCE_MS: Long = 400L

/** How long a preview survives a mouse-out, so the pointer can travel to another link without one. */
const val PAGE_PREVIEW_DISMISS_GRACE_MS: Long = 300L

/**
 * Everything the note body's renderer needs to host the preview popover over a hovered wikilink.
 *
 * The renderer reports hovers; the pane decides what a preview shows. [content] draws the popover
 * for the target the machine is showing, positioned where the pointer entered the link, and is
 * composed only by the text block the machine says is hosting it — so one preview is on the page,
 * anchored where the hover happened, however many blocks the note has.
 */
internal class LinkPreview(
    val machine: PagePreviewMachine,
    val content: @Composable (target: String, position: Offset) -> Unit,
)
