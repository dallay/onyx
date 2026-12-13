package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PcmWavTest {
    @Test
    fun `header describes mono 16 bit PCM and exact sample bytes`() {
        val header = pcmWavHeader(dataSize = 4, sampleRate = 48_000, channels = 1, bitsPerSample = 16)

        assertEquals("RIFF", header.copyOfRange(0, 4).decodeToString())
        assertEquals(40, intAt(header, 4))
        assertEquals("WAVEfmt ", header.copyOfRange(8, 16).decodeToString())
        assertEquals(1, shortAt(header, 20))
        assertEquals(1, shortAt(header, 22))
        assertEquals(48_000, intAt(header, 24))
        assertEquals(96_000, intAt(header, 28))
        assertEquals(2, shortAt(header, 32))
        assertEquals(16, shortAt(header, 34))
        assertEquals("data", header.copyOfRange(36, 40).decodeToString())
        assertEquals(4, intAt(header, 40))
    }

    @Test
    fun `header rejects invalid audio formats`() {
        assertFailsWith<IllegalArgumentException> { pcmWavHeader(-1) }
        assertFailsWith<IllegalArgumentException> { pcmWavHeader(0, channels = 0) }
        assertFailsWith<IllegalArgumentException> { pcmWavHeader(0, bitsPerSample = 12) }
    }

    private fun intAt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun shortAt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}