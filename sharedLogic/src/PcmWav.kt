package com.dallay.onyx

/** Builds a 44-byte little-endian RIFF/WAVE header for integer PCM audio. */
fun pcmWavHeader(dataSize: Int, sampleRate: Int = 44_100, channels: Int = 1, bitsPerSample: Int = 16): ByteArray {
    require(dataSize >= 0) { "WAV data size cannot be negative." }
    require(sampleRate > 0) { "WAV sample rate must be positive." }
    require(channels in 1..8) { "WAV channel count must be between 1 and 8." }
    require(bitsPerSample in setOf(8, 16, 24, 32)) { "WAV samples must use 8, 16, 24 or 32 bits." }
    val blockAlign = channels * (bitsPerSample / 8)
    val byteRate = sampleRate.toLong() * blockAlign
    require(byteRate <= Int.MAX_VALUE && dataSize <= Int.MAX_VALUE - 36) {
        "WAV data is too large for a RIFF file."
    }

    val header = ByteArray(44)
    fun text(offset: Int, value: String) {
        value.encodeToByteArray().copyInto(header, offset)
    }
    fun short(offset: Int, value: Int) {
        header[offset] = value.toByte()
        header[offset + 1] = (value ushr 8).toByte()
    }
    fun int(offset: Int, value: Int) {
        for (byte in 0..3) header[offset + byte] = (value ushr (8 * byte)).toByte()
    }

    text(0, "RIFF")
    int(4, 36 + dataSize)
    text(8, "WAVEfmt ")
    int(16, 16)
    short(20, 1)
    short(22, channels)
    int(24, sampleRate)
    int(28, byteRate.toInt())
    short(32, blockAlign)
    short(34, bitsPerSample)
    text(36, "data")
    int(40, dataSize)
    return header
}