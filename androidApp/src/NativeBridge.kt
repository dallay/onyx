package com.dallay.onyx.engine

/**
 * The JNI end of the engine.
 *
 * The library is the same Rust code the desktop build compiles, packaged under
 * `jniLibs/arm64-v8a`, and it speaks exactly the protocol `onyx serve` speaks, so a native host
 * reuses [OnyxClient] and every payload type without a second definition.
 */
object NativeBridge {
    init {
        System.loadLibrary("onyx_cli")
    }

    @JvmStatic
    external fun open(workspace: String, notesRoot: String): Long

    @JvmStatic
    external fun exchange(handle: Long, line: String): String

    @JvmStatic
    external fun close(handle: Long)
}

/**
 * An [EngineTransport] backed by the in-process engine, for hosts that cannot spawn a child
 * process such as Android or iOS.
 *
 * [notesRoot] is relative to [workspace], matching the engine's `--notes-root`.
 */
class NativeEngineTransport(workspace: String, notesRoot: String) : EngineTransport {
    private val handle = NativeBridge.open(workspace, notesRoot)
    private var closed = false

    override fun exchange(requestLine: String): String {
        if (closed) {
            throw EngineTransportException("the transport is already closed")
        }
        val answer = try {
            NativeBridge.exchange(handle, requestLine)
        } catch (error: Throwable) {
            throw EngineTransportException("the engine could not answer: ${error.message}", error)
        }
        if (answer.isEmpty()) {
            throw EngineTransportException("the engine returned an empty answer")
        }
        return answer
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeBridge.close(handle)
    }
}
