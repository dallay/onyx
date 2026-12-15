package com.dallay.onyx

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

internal fun DesktopVideoFrame.toArgbPixels(): IntArray {
    val argb = IntArray(width * height)
    for (index in argb.indices) {
        val offset = index * 4
        val blue = pixels[offset].toInt() and 0xFF
        val green = pixels[offset + 1].toInt() and 0xFF
        val red = pixels[offset + 2].toInt() and 0xFF
        argb[index] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    }
    return argb
}

internal fun DesktopVideoFrame.toImageBitmap(): ImageBitmap {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    toArgbPixels().copyInto((image.raster.dataBuffer as DataBufferInt).data)
    return image.toComposeImageBitmap()
}