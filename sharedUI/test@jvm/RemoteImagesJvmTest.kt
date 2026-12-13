package com.dallay.onyx

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteImagesJvmTest {
    @Test
    fun `remote image allowlist accepts only HTTP image URLs`() {
        assertTrue(isRemoteImageAddress("https://images.example.test/photo.png?width=1200"))
        assertTrue(isRemoteImageAddress("http://images.example.test/photo.webp"))
        assertFalse(isRemoteImageAddress("file:///tmp/photo.png"))
        assertFalse(isRemoteImageAddress("https://images.example.test/audio.wav"))
        assertFalse(isRemoteImageAddress("https://images.example.test/path-without-extension"))
    }

    @Test
    fun `remote loader passes bounded image bytes to the host decoder`() = runBlocking {
        val payload = byteArrayOf(1, 2, 3, 4)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/image.png") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        val decoded = AtomicReference<ByteArray?>()
        try {
            val result = loadRemoteImage("http://127.0.0.1:${server.address.port}/image.png", 800) { bytes, width ->
                assertEquals(800, width)
                decoded.set(bytes)
                null
            }
            assertNull(result)
            assertContentEquals(payload, decoded.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `remote loader refuses declared responses above its byte limit before decoding`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/large.png") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, MAX_REMOTE_IMAGE_BYTES.toLong() + 1)
            exchange.close()
        }
        server.start()
        var decoded = false
        try {
            assertNull(loadRemoteImage("http://127.0.0.1:${server.address.port}/large.png", 800) { _, _ ->
                decoded = true
                null
            })
            assertFalse(decoded)
        } finally {
            server.stop(0)
        }
    }
}