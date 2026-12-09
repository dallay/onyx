package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The outgoing links panel's pure half: what the show payload's raw `[[...]]` destinations become
 * as rows — one row per distinct destination, in the order the note wrote them.
 */
class NoteLinksJvmTest {
    @Test
    fun `a note that links twice to the same target lists the target once`() {
        assertEquals(
            listOf("Boreal", "Cortex"),
            distinctLinks(listOf("Boreal", "Cortex", "Boreal")),
        )
    }

    @Test
    fun `the rows keep the order the note wrote the links in`() {
        assertEquals(
            listOf("Cortex", "Boreal", "Cortex#Uso"),
            distinctLinks(listOf("Cortex", "Boreal", "Cortex", "Cortex#Uso")),
        )
    }

    @Test
    fun `a note that links nowhere lists nothing`() {
        assertEquals(emptyList(), distinctLinks(emptyList()))
    }
}
