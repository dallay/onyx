package com.dallay.onyx

import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface DesktopPlaybackState {
    data object Ready : DesktopPlaybackState
    data object Starting : DesktopPlaybackState
    data object Playing : DesktopPlaybackState
    data object Pausing : DesktopPlaybackState
    data object Paused : DesktopPlaybackState
    data object Ended : DesktopPlaybackState
    data object Closed : DesktopPlaybackState
    data class Failed(val message: String) : DesktopPlaybackState
}

internal data class DesktopVideoFrameInfo(val width: Int, val height: Int, val sequence: Long)

internal data class DesktopVideoFrame(
    val width: Int,
    val height: Int,
    val sequence: Long,
    val pixels: ByteArray,
)

internal interface DesktopMediaApi {
    fun create(path: String, hasVideo: Boolean): Long
    fun play(player: Long)
    fun pause(player: Long)
    fun stop(player: Long)
    fun release(player: Long)
    fun state(player: Long): DesktopPlaybackState
    fun lastError(player: Long): String?
    fun videoFrameInfo(player: Long): DesktopVideoFrameInfo?
    fun copyVideoFrame(player: Long, destination: ByteArray): Boolean
}

internal class DesktopLibVlcController(
    private val path: Path,
    private val hasVideo: Boolean,
    private val api: DesktopMediaApi,
) {
    private var player: Long? = null
    private var lastFrameSequence = -1L
    private val operationMutex = Mutex()
    @Volatile
    private var closed = false

    @Volatile
    var busy: Boolean = false
        private set

    @Volatile
    var state: DesktopPlaybackState = DesktopPlaybackState.Ready
        private set

    suspend fun togglePlayback() {
        if (closed || busy) return
        busy = true

        try {
            withContext(Dispatchers.IO) {
                operationMutex.withLock {
                    if (closed) return@withLock
                    if (state == DesktopPlaybackState.Starting || state == DesktopPlaybackState.Pausing) {
                        return@withLock
                    }
                    try {
                        if (state == DesktopPlaybackState.Playing) {
                            state = DesktopPlaybackState.Pausing
                            api.pause(player ?: return@withLock)
                            state = DesktopPlaybackState.Paused
                        } else {
                            if (state == DesktopPlaybackState.Ended) lastFrameSequence = -1L
                            state = DesktopPlaybackState.Starting
                            api.play(player ?: createPlayer())
                            state = DesktopPlaybackState.Playing
                        }
                    } catch (exception: Exception) {
                        releasePlayer()
                        state = DesktopPlaybackState.Failed(
                            exception.message ?: "LibVLC could not play this file.",
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                operationMutex.withLock {
                    if (!closed) {
                        closed = true
                        releasePlayer()
                        state = DesktopPlaybackState.Closed
                    }
                }
            }
            throw cancellation
        } finally {
            busy = false
        }
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        operationMutex.withLock {
            if (closed) return@withLock
            closed = true
            releasePlayer()
            state = DesktopPlaybackState.Closed
        }
    }

    suspend fun refreshState() = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            if (closed || busy) return@withLock
            val active = player ?: return@withLock
            try {
                state = api.state(active)
                if (state is DesktopPlaybackState.Failed) releasePlayer()
            } catch (exception: Exception) {
                releasePlayer()
                state = DesktopPlaybackState.Failed(
                    exception.message ?: "LibVLC could not read playback state.",
                )
            }
        }
    }

    suspend fun latestVideoFrame(): DesktopVideoFrame? = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            if (closed || busy || !hasVideo) return@withLock null
            val active = player ?: return@withLock null
            try {
                val info = api.videoFrameInfo(active) ?: return@withLock null
                if (info.sequence == lastFrameSequence) return@withLock null
                if (info.width <= 0 || info.height <= 0) return@withLock null
                val byteCount = info.width.toLong() * info.height.toLong() * 4
                if (byteCount > MAX_VIDEO_FRAME_BYTES) {
                    releasePlayer()
                    state = DesktopPlaybackState.Failed("Video frame exceeds the supported memory limit.")
                    return@withLock null
                }
                val pixels = ByteArray(byteCount.toInt())
                if (!api.copyVideoFrame(active, pixels)) return@withLock null
                lastFrameSequence = info.sequence
                DesktopVideoFrame(info.width, info.height, info.sequence, pixels)
            } catch (exception: Exception) {
                releasePlayer()
                state = DesktopPlaybackState.Failed(
                    exception.message ?: "LibVLC could not read a video frame.",
                )
                null
            }
        }
    }

    suspend fun lastError(): String? = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val active = player ?: return@withLock null
            try {
                api.lastError(active)
            } catch (exception: Exception) {
                exception.message
            }
        }
    }

    private fun createPlayer(): Long {
        val created = api.create(path.toAbsolutePath().normalize().toString(), hasVideo)
        check(created != 0L) { "LibVLC could not create a media player." }
        player = created
        return created
    }

    private fun releasePlayer() {
        val active = player ?: return
        player = null
        lastFrameSequence = -1L
        try {
            api.stop(active)
        } catch (_: Exception) {
            // Still release the native player if stopping it fails.
        }
        try {
            api.release(active)
        } catch (_: Exception) {
            // A closing view must not keep native resources alive or fail its host composition.
        }
    }

    private companion object {
        const val MAX_VIDEO_FRAME_BYTES = 1280L * 720 * 4
    }
}