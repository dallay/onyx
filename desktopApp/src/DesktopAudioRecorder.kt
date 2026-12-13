package com.dallay.onyx

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

private const val RECORDING_SAMPLE_RATE = 44_100

internal fun startDesktopWavRecording(destination: Path): AudioCaptureResult {
    val parent = destination.parent
        ?: return AudioCaptureResult.Failure("The audio attachment has no parent directory.")
    var line: TargetDataLine? = null
    return try {
        if (Files.isSymbolicLink(parent) || (Files.exists(parent) && !Files.isDirectory(parent))) {
            return AudioCaptureResult.Failure("The Audio folder is not a regular directory.")
        }
        Files.createDirectories(parent)
        if (Files.isSymbolicLink(parent) || !Files.isDirectory(parent)) {
            return AudioCaptureResult.Failure("The Audio folder is not a regular directory.")
        }
        if (Files.exists(destination)) {
            return AudioCaptureResult.Failure("The audio attachment already exists: $destination")
        }
        val format = AudioFormat(RECORDING_SAMPLE_RATE.toFloat(), 16, 1, true, false)
        val info = DataLine.Info(TargetDataLine::class.java, format)
        val opened = AudioSystem.getLine(info) as TargetDataLine
        line = opened
        opened.open(format)
        opened.start()
        val temporary = Files.createTempFile(parent, ".onyx-recording-", ".pcm")
        AudioCaptureResult.Started(DesktopWavRecordingSession(destination, temporary, opened))
    } catch (failure: Exception) {
        line?.close()
        AudioCaptureResult.Failure(failure.message ?: "The microphone could not start recording.")
    }
}

private class DesktopWavRecordingSession(
    override val destination: Path,
    private val temporaryPcm: Path,
    private val line: TargetDataLine,
) : AudioRecordingSession {
    private val capturing = AtomicBoolean(true)
    private val failure = AtomicReference<Exception?>(null)
    private val worker = Thread({ copyPcm() }, "onyx-audio-capture").apply {
        isDaemon = true
        start()
    }

    override fun stop(): Path {
        stopCapture()
        worker.join()
        failure.get()?.let { problem ->
            discardTemporaryFiles()
            throw IOException("Audio capture failed: ${problem.message}", problem)
        }
        val bytes = Files.size(temporaryPcm)
        if (bytes == 0L) {
            discardTemporaryFiles()
            throw IOException("No audio data was recorded.")
        }
        if (bytes > Int.MAX_VALUE - 36) {
            discardTemporaryFiles()
            throw IOException("The WAV recording exceeds the supported file size.")
        }
        val stagedWav = Files.createTempFile(destination.parent, ".onyx-audio-", ".wav")
        try {
            Files.newOutputStream(stagedWav).use { output ->
                output.write(pcmWavHeader(bytes.toInt(), sampleRate = RECORDING_SAMPLE_RATE))
                Files.newInputStream(temporaryPcm).use { input -> input.copyTo(output) }
            }
            Files.move(stagedWav, destination)
            return destination
        } finally {
            Files.deleteIfExists(stagedWav)
            Files.deleteIfExists(temporaryPcm)
        }
    }

    override fun cancel() {
        stopCapture()
        worker.join()
        discardTemporaryFiles()
    }

    private fun copyPcm() {
        try {
            Files.newOutputStream(temporaryPcm).use { output ->
                val buffer = ByteArray(8_192)
                while (capturing.get()) {
                    val read = line.read(buffer, 0, buffer.size)
                    if (read < 0) break
                    if (read > 0) output.write(buffer, 0, read)
                }
            }
        } catch (problem: Exception) {
            if (capturing.get()) failure.set(problem)
        }
    }

    private fun stopCapture() {
        if (!capturing.getAndSet(false)) return
        runCatching { line.stop() }
        runCatching { line.close() }
    }

    private fun discardTemporaryFiles() {
        Files.deleteIfExists(temporaryPcm)
    }
}