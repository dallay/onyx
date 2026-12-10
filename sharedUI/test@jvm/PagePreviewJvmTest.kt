package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The page preview's state machine, driven by a fake clock so every delay is a fact the test
 * controls: a hover becomes a preview after its debounce, a mouse-out keeps the preview alive for
 * a grace delay, and Escape or a click elsewhere dismiss it at once.
 *
 * This is the pure half of the `page-preview` capability; the popover that draws the target's
 * rendered body is the renderer's and is verified live against the running app.
 */
class PagePreviewJvmTest {
    private var now = 0L

    private fun machine(): PagePreviewMachine = PagePreviewMachine(clock = { now })

    // -- Hover debounce -----------------------------------------------------------------------

    @Test
    fun `a hover shows nothing before the debounce has passed`() {
        val machine = machine()
        machine.hoverStarted("Boreal")

        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS - 1
        machine.advance()

        assertNull(machine.previewTarget)
    }

    @Test
    fun `a hover that lasts through the debounce shows the target`() {
        val machine = machine()
        machine.hoverStarted("Boreal")

        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        assertEquals("Boreal", machine.previewTarget)
    }

    @Test
    fun `a pointer moving within one link does not restart its debounce`() {
        val machine = machine()
        machine.hoverStarted("Boreal")

        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS / 2
        machine.hoverStarted("Boreal")
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS / 2
        machine.advance()

        assertEquals("Boreal", machine.previewTarget)
    }

    @Test
    fun `hovering the target already shown keeps it showing`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        now += 1_000
        machine.hoverStarted("Boreal")
        machine.advance()

        assertEquals("Boreal", machine.previewTarget)
    }

    // -- Mouse-out and grace ------------------------------------------------------------------

    @Test
    fun `a mouse-out keeps the preview through the grace delay and hides it after`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        machine.hoverEnded()
        now += PAGE_PREVIEW_DISMISS_GRACE_MS - 1
        machine.advance()
        assertEquals("Boreal", machine.previewTarget, "the grace delay is still running")

        now += 1
        machine.advance()
        assertNull(machine.previewTarget)
    }

    @Test
    fun `a mouse-out with nothing shown schedules nothing`() {
        val machine = machine()
        machine.hoverEnded()
        machine.advance()

        assertNull(machine.previewTarget)
        assertNull(machine.nextDueAt())
    }

    // -- Quick travel between links -----------------------------------------------------------

    @Test
    fun `moving from one link to another cancels the grace and shows the new target after its debounce`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()
        assertEquals("Boreal", machine.previewTarget)

        machine.hoverEnded()
        machine.hoverStarted("Cortex")

        // The grace for Boreal is cancelled at once; Cortex owes its own debounce.
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()
        assertEquals("Cortex", machine.previewTarget)
    }

    @Test
    fun `the target the pointer settles on after quick travel is the one that shows`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        machine.hoverStarted("Cortex")
        machine.hoverStarted("Boreal")

        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        assertEquals("Boreal", machine.previewTarget, "the last link the pointer entered wins")
    }

    // -- Dismissal ----------------------------------------------------------------------------

    @Test
    fun `escape dismisses the preview at once, with no grace`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        machine.dismissNow()
        machine.advance()

        assertNull(machine.previewTarget)
    }

    @Test
    fun `a click elsewhere dismisses the preview and a hover on the way`() {
        val machine = machine()
        machine.hoverStarted("Boreal")
        machine.dismissNow()
        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()

        assertNull(machine.previewTarget)
    }

    // -- The context menu's route -------------------------------------------------------------

    @Test
    fun `a preview opened from the context menu shows at once`() {
        val machine = machine()

        machine.showNow("Cortex")

        assertEquals("Cortex", machine.previewTarget)
    }

    @Test
    fun `the machine tells the composition when its next transition is due`() {
        val machine = machine()
        machine.hoverStarted("Boreal")

        assertEquals(now + PAGE_PREVIEW_HOVER_DEBOUNCE_MS, machine.nextDueAt())

        now += PAGE_PREVIEW_HOVER_DEBOUNCE_MS
        machine.advance()
        machine.hoverEnded()

        assertEquals(now + PAGE_PREVIEW_DISMISS_GRACE_MS, machine.nextDueAt())
    }
}
