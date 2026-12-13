package com.dallay.onyx

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

internal const val MAX_REMOTE_IMAGE_BYTES: Int = 5 * 1024 * 1024
private const val REMOTE_IMAGE_CONNECT_TIMEOUT_MS = 5_000
private const val REMOTE_IMAGE_READ_TIMEOUT_MS = 10_000

internal fun isRemoteImageAddress(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    val extension = uri.path.substringAfterLast('.', "").lowercase()
    return scheme in setOf("http", "https") && uri.host.isNullOrBlank().not() &&
        extension in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
}

internal suspend fun HostServices.loadRemoteImage(address: String, targetWidthPx: Int): ImageBitmap? =
    loadRemoteImage(address, targetWidthPx, ::decodeImageBytes)

/** Downloads a remote image only when called by an explicit user action, then decodes it bounded. */
internal suspend fun loadRemoteImage(
    address: String,
    targetWidthPx: Int,
    decode: (ByteArray, Int) -> ImageBitmap?,
): ImageBitmap? = withContext(Dispatchers.IO) {
    if (targetWidthPx <= 0) return@withContext null
    val uri = runCatching { URI(address) }.getOrNull() ?: return@withContext null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
        return@withContext null
    }
    val connection = runCatching { uri.toURL().openConnection() as? HttpURLConnection }.getOrNull()
        ?: return@withContext null
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = REMOTE_IMAGE_CONNECT_TIMEOUT_MS
        connection.readTimeout = REMOTE_IMAGE_READ_TIMEOUT_MS
        if (connection.responseCode !in 200..299) return@withContext null
        val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase()
        if (contentType?.startsWith("image/") != true) return@withContext null
        if (connection.contentLengthLong > MAX_REMOTE_IMAGE_BYTES) return@withContext null
        val bytes = connection.inputStream.use(::readRemoteImageBytes) ?: return@withContext null
        decode(bytes, targetWidthPx)
    } catch (failure: CancellationException) {
        throw failure
    } catch (_: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

private fun readRemoteImageBytes(input: InputStream): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8_192)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > MAX_REMOTE_IMAGE_BYTES) return null
        output.write(buffer, 0, read)
    }
    return output.toByteArray().takeIf { it.isNotEmpty() }
}