package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

private class FixedClock(private val instant: Instant) : Clock {
    override fun now(): Instant = instant
}

class TemplateProcessorTest {
    @Test
    fun expandsTemplateWithLocalDateTimeAndPreservesUnknownPlaceholders() {
        val processor = TemplateProcessor(
            clock = FixedClock(Instant.parse("2026-01-01T00:15:09Z")),
            timeZone = TimeZone.of("America/Los_Angeles"),
        )

        val expanded = processor.expand(
            template = "{{title}}|{{date}}|{{time}}|{{date:YY/M/DD/D}}|{{time:h:mm:ss A a}}|{{unknown}}|{{date:Q}}",
            title = "Ada",
            config = TemplatesConfig(),
        )

        assertEquals("Ada|2025-12-31|16:15|25/12/31/31|4:15:09 PM pm|{{unknown}}|Q", expanded)
    }

    @Test
    fun insertionReplacesUtf16SelectionOrInsertsAtCursor() {
        val replaced = insertTemplateText(
            draft = "A😀BC",
            insertedText = "é🧩",
            selectionStartUtf16 = 3,
            selectionEndUtf16 = 1,
        )
        assertEquals("Aé🧩BC", replaced.text)
        assertEquals(4, replaced.cursorUtf16)

        val inserted = insertTemplateText(
            draft = "A😀BC",
            insertedText = "XYZ",
            selectionStartUtf16 = 3,
            selectionEndUtf16 = 3,
        )
        assertEquals("A😀XYZBC", inserted.text)
        assertEquals(6, inserted.cursorUtf16)
    }

    @Test
    fun formatsAllDocumentedNumericDateAndTimeTokensLongestFirst() {
        val processor = TemplateProcessor(
            clock = FixedClock(Instant.parse("2026-01-01T00:05:06Z")),
            timeZone = TimeZone.of("UTC"),
        )

        val expanded = processor.expand(
            template = "{{date:YYYY YY MM M DD D}}|{{time:HH H hh h mm m ss s A a}}",
            title = "",
            config = TemplatesConfig(),
        )

        assertEquals("2026 26 01 1 01 1|00 0 12 12 05 5 06 6 AM am", expanded)
    }

    @Test
    fun bracketedTextIsPreservedAsLiteralInDateAndTimeFormats() {
        val processor = TemplateProcessor(
            clock = FixedClock(Instant.parse("2026-01-01T00:15:09Z")),
            timeZone = TimeZone.of("UTC"),
        )

        val expanded = processor.expand(
            template = "{{date:YYYY [Saturday]}}|{{time:[at] HH:mm}}",
            title = "",
            config = TemplatesConfig(),
        )

        assertEquals("2026 Saturday|at 00:15", expanded)
    }
}