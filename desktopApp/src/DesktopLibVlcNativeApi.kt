package com.dallay.onyx

internal class JniDesktopMediaApi(
    private val runtime: DesktopLibVlcRuntime,
) : DesktopMediaApi {
    private var loaded = false

    override fun create(path: String, hasVideo: Boolean): Long = withNativeBridge {
        DesktopLibVlcNative.create(path, runtime.root.toString(), hasVideo).also { player ->
            check(player != 0L) { "LibVLC could not create a media player." }
        }
    }

    override fun play(player: Long) = withNativeBridge {
        check(DesktopLibVlcNative.play(player)) { "LibVLC could not play this file." }
    }

    override fun pause(player: Long) = withNativeBridge {
        DesktopLibVlcNative.pause(player)
    }

    override fun stop(player: Long) = withNativeBridge {
        DesktopLibVlcNative.stop(player)
    }

    override fun release(player: Long) = withNativeBridge {
        DesktopLibVlcNative.release(player)
    }

    override fun state(player: Long): DesktopPlaybackState = withNativeBridge {
        val state = DesktopLibVlcNative.state(player)
        val error = if (state == 7) DesktopLibVlcNative.lastError(player) else null
        desktopPlaybackStateFromLibVlc(state, error)
    }

    override fun videoFrameInfo(player: Long): DesktopVideoFrameInfo? = withNativeBridge {
        val dimensions = DesktopLibVlcNative.videoFrameSize(player) ?: return@withNativeBridge null
        if (dimensions.size < 3) return@withNativeBridge null
        DesktopVideoFrameInfo(dimensions[0], dimensions[1], dimensions[2].toLong())
    }

    override fun copyVideoFrame(player: Long, destination: ByteArray): Boolean = withNativeBridge {
        DesktopLibVlcNative.copyVideoFrame(player, destination)
    }

    override fun lastError(player: Long): String? = withNativeBridge {
        DesktopLibVlcNative.lastError(player)
    }

    private inline fun <T> withNativeBridge(block: () -> T): T {
        loadNativeBridge()
        return try {
            block()
        } catch (error: LinkageError) {
            throw IllegalStateException("The LibVLC native bridge failed: ${error.message}", error)
        }
    }

    @Synchronized
    private fun loadNativeBridge() {
        if (loaded) return
        try {
            System.load(runtime.bridgeLibrary.toString())
            loaded = true
        } catch (error: LinkageError) {
            throw IllegalStateException("The LibVLC native bridge could not be loaded: ${error.message}", error)
        }
    }
}

internal fun desktopPlaybackStateFromLibVlc(
    state: Int,
    errorMessage: String? = null,
): DesktopPlaybackState = when (state) {
    0, 1, 2 -> DesktopPlaybackState.Starting
    3 -> DesktopPlaybackState.Playing
    4 -> DesktopPlaybackState.Paused
    5 -> DesktopPlaybackState.Ready
    6 -> DesktopPlaybackState.Ended
    7 -> DesktopPlaybackState.Failed(
        errorMessage?.takeIf(String::isNotBlank) ?: "LibVLC reported a playback error.",
    )
    else -> DesktopPlaybackState.Ready
}

private object DesktopLibVlcNative {
    @JvmStatic
    external fun create(path: String, runtimeRoot: String, hasVideo: Boolean): Long

    @JvmStatic
    external fun play(player: Long): Boolean

    @JvmStatic
    external fun pause(player: Long)

    @JvmStatic
    external fun stop(player: Long)

    @JvmStatic
    external fun release(player: Long)

    @JvmStatic
    external fun state(player: Long): Int

    @JvmStatic
    external fun videoFrameSize(player: Long): IntArray?

    @JvmStatic
    external fun lastError(player: Long): String?

    @JvmStatic
    external fun copyVideoFrame(player: Long, destination: ByteArray): Boolean
}