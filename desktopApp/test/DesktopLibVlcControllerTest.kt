package com.dallay.onyx

import java.nio.file.Paths
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLibVlcControllerTest {
    @Test
    fun playbackStartsOnlyOnRequestAndCanBePaused() = runBlocking {
        val api = RecordingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Audio/voice.wav"),
            hasVideo = false,
            api = api,
        )

        assertEquals(DesktopPlaybackState.Ready, controller.state)
        assertTrue(api.calls.isEmpty())

        controller.togglePlayback()
        assertEquals(
            listOf("create:/vault/Audio/voice.wav:false", "play:41"),
            api.calls,
        )
        assertEquals(DesktopPlaybackState.Playing, controller.state)

        controller.togglePlayback()
        assertEquals(
            listOf("create:/vault/Audio/voice.wav:false", "play:41", "pause:41"),
            api.calls,
        )
        assertEquals(DesktopPlaybackState.Paused, controller.state)
    }

    @Test
    fun playbackFailureIsVisibleAndReleasesTheNativePlayer() = runBlocking {
        val api = RecordingDesktopMediaApi().apply {
            playFailure = IllegalStateException("decoder failed")
        }
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Clips/demo.mp4"),
            hasVideo = true,
            api = api,
        )
        controller.togglePlayback()

        assertEquals(DesktopPlaybackState.Failed("decoder failed"), controller.state)
        assertEquals(
            listOf(
                "create:/vault/Clips/demo.mp4:true",
                "play:41",
                "stop:41",
                "release:41",
            ),
            api.calls,
        )
    }

    @Test
    fun closingStopsAndReleasesThePlayerOnlyOnce() = runBlocking {
        val api = RecordingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Audio/voice.wav"),
            hasVideo = false,
            api = api,
        )
        controller.togglePlayback()

        controller.close()
        controller.close()

        assertEquals(DesktopPlaybackState.Closed, controller.state)
        assertEquals(
            listOf("create:/vault/Audio/voice.wav:false", "play:41", "stop:41", "release:41"),
            api.calls,
        )
    }

    @Test
    fun nativeVideoFrameCanBeReadAfterPlaybackStarts() = runBlocking {
        val api = RecordingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Clips/demo.mp4"),
            hasVideo = true,
            api = api,
        )

        assertNull(controller.latestVideoFrame())

        controller.togglePlayback()
        api.frameInfo = DesktopVideoFrameInfo(width = 2, height = 1, sequence = 1)
        api.framePixels = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        api.frameAvailable = true

        val frame = assertNotNull(controller.latestVideoFrame())
        assertEquals(2, frame.width)
        assertEquals(1, frame.height)
        assertEquals(1, frame.sequence)
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), frame.pixels)
        assertNull(controller.latestVideoFrame())
    }

    @Test
    fun repeatedPlaybackRequestDuringOpeningDoesNotRestartThePlayer() = runBlocking {
        val api = RecordingDesktopMediaApi().apply {
            stateAfterPlay = DesktopPlaybackState.Starting
        }
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Audio/voice.wav"),
            hasVideo = false,
            api = api,
        )

        controller.togglePlayback()
        controller.refreshState()
        controller.togglePlayback()

        assertEquals(DesktopPlaybackState.Starting, controller.state)
        assertEquals(listOf("create:/vault/Audio/voice.wav:false", "play:41"), api.calls)
    }

    @Test
    fun oversizedVideoFrameFailsAndReleasesTheNativePlayer() = runBlocking {
        val api = RecordingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Clips/demo.mp4"),
            hasVideo = true,
            api = api,
        )
        controller.togglePlayback()
        api.frameInfo = DesktopVideoFrameInfo(width = 1281, height = 720, sequence = 1)

        assertNull(controller.latestVideoFrame())

        assertEquals(
            DesktopPlaybackState.Failed("Video frame exceeds the supported memory limit."),
            controller.state,
        )
        assertEquals(
            listOf("create:/vault/Clips/demo.mp4:true", "play:41", "stop:41", "release:41"),
            api.calls,
        )
    }

    @Test
    fun refreshReflectsWhenNativePlaybackEnds() = runBlocking {
        val api = RecordingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Audio/voice.wav"),
            hasVideo = false,
            api = api,
        )
        controller.togglePlayback()
        api.playbackState = DesktopPlaybackState.Ended

        controller.refreshState()

        assertEquals(DesktopPlaybackState.Ended, controller.state)
    }

    @Test
    fun closeWaitsForNativeStartToFinish() = runBlocking {
        val api = BlockingDesktopMediaApi()
        val controller = DesktopLibVlcController(
            path = Paths.get("/vault/Audio/voice.wav"),
            hasVideo = false,
            api = api,
        )
        val starting = async { controller.togglePlayback() }
        api.playStarted.await()
        val closing = launch { controller.close() }
        yield()

        assertFalse(api.releaseCompleted.isCompleted)
        api.allowPlay.complete(Unit)
        starting.await()
        closing.join()

        assertTrue(api.releaseCompleted.isCompleted)
        assertEquals(DesktopPlaybackState.Closed, controller.state)
    }

}

private class RecordingDesktopMediaApi : DesktopMediaApi {
    val calls = mutableListOf<String>()
    var playFailure: Exception? = null
    var playbackState: DesktopPlaybackState = DesktopPlaybackState.Ready
    var stateAfterPlay: DesktopPlaybackState = DesktopPlaybackState.Playing
    var errorMessage: String? = null
    var frameInfo: DesktopVideoFrameInfo? = null
    var framePixels: ByteArray = byteArrayOf()
    var frameAvailable: Boolean = false

    override fun create(path: String, hasVideo: Boolean): Long {
        calls += "create:$path:$hasVideo"
        return 41L
    }

    override fun play(player: Long) {
        calls += "play:$player"
        playFailure?.let { throw it }
        playbackState = stateAfterPlay
    }

    override fun pause(player: Long) {
        calls += "pause:$player"
        playbackState = DesktopPlaybackState.Paused
    }

    override fun stop(player: Long) {
        calls += "stop:$player"
    }

    override fun release(player: Long) {
        calls += "release:$player"
    }

    override fun state(player: Long): DesktopPlaybackState = playbackState

    override fun lastError(player: Long): String? = errorMessage

    override fun videoFrameInfo(player: Long): DesktopVideoFrameInfo? = frameInfo

    override fun copyVideoFrame(player: Long, destination: ByteArray): Boolean {
        if (!frameAvailable) return false
        framePixels.copyInto(destination)
        return true
    }
}

private class BlockingDesktopMediaApi : DesktopMediaApi {
    val playStarted = CompletableDeferred<Unit>()
    val allowPlay = CompletableDeferred<Unit>()
    val releaseCompleted = CompletableDeferred<Unit>()

    override fun create(path: String, hasVideo: Boolean): Long = 41L

    override fun play(player: Long) {
        runBlocking {
            playStarted.complete(Unit)
            allowPlay.await()
        }
    }

    override fun pause(player: Long) = Unit

    override fun stop(player: Long) = Unit

    override fun release(player: Long) {
        releaseCompleted.complete(Unit)
    }

    override fun state(player: Long): DesktopPlaybackState = DesktopPlaybackState.Playing

    override fun lastError(player: Long): String? = null

    override fun videoFrameInfo(player: Long): DesktopVideoFrameInfo? = null

    override fun copyVideoFrame(player: Long, destination: ByteArray): Boolean = false
}