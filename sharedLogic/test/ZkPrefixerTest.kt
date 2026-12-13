package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

private class ZkFixedClock(private val instant: Instant) : Clock {
    override fun now(): Instant = instant
}

class ZkPrefixerTest {
    @Test
    fun `prefix and optional template use one captured instant`() {
        val processor = ZkPrefixerProcessor(
            clock = ZkFixedClock(Instant.parse("2026-01-01T00:15:09Z")),
            timeZone = TimeZone.of("America/Los_Angeles"),
        )
        val templatesConfig = TemplatesConfig()
        val prefix = processor.prefix(ZkPrefixerConfig(), templatesConfig)
        val expanded = processor.expandTemplate(
            template = "{{date:YYYYMMDDHHmm}}|{{title}}",
            title = prefix,
            config = templatesConfig,
        )

        assertEquals("202512311615", prefix)
        assertEquals("202512311615|202512311615", expanded)
    }

    @Test
    fun `used prefix paths receive the first free numeric suffix`() {
        assertEquals(
            "202512311615-2",
            uniqueZkPrefix(
                prefix = "202512311615",
                existingPaths = setOf("202512311615.md", "202512311615-1.md"),
            ),
        )
    }
}