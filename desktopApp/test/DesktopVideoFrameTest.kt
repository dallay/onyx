package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertContentEquals

class DesktopVideoFrameTest {
    @Test
    fun rv32BytesConvertToOpaqueArgbPixels() {
        val frame = DesktopVideoFrame(
            width = 1,
            height = 1,
            sequence = 1,
            pixels = byteArrayOf(1, 2, 3, 4),
        )

        assertContentEquals(intArrayOf(0xFF030201.toInt()), frame.toArgbPixels())
    }
}