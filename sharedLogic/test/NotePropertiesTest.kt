package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotePropertiesTest {
    @Test
    fun `canonical ISO dates must be real Gregorian calendar days`() {
        assertTrue(isCanonicalIsoDate("2024-02-29"))
        assertTrue(isCanonicalIsoDate("2000-02-29"))
        assertFalse(isCanonicalIsoDate("1900-02-29"))
        assertFalse(isCanonicalIsoDate("2023-02-29"))
        assertFalse(isCanonicalIsoDate("2024-02-30"))
        assertFalse(isCanonicalIsoDate("2024-13-01"))
        assertFalse(isCanonicalIsoDate("2024-2-9"))
    }

    @Test
    fun `only canonical date strings expose a Date property value`() {
        assertEquals(
            "2024-02-29",
            NoteProperty("published", NotePropertyValue.Text("2024-02-29")).dateValue,
        )
        assertNull(NoteProperty("published", NotePropertyValue.Text("2024-02-30")).dateValue)
        assertNull(NoteProperty("published", NotePropertyValue.Number("2024")).dateValue)
    }
}
