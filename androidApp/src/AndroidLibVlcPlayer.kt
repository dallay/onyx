package com.dallay.onyx

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

@Composable
internal fun AndroidLibVlcPlayer(path: Path, mediaClass: EmbedFileClass, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    var controller by remember(path) { mutableStateOf<AndroidLibVlcController?>(null) }
    var state by remember(path) {
        mutableStateOf<AndroidPlaybackState>(AndroidPlaybackState.Initializing)
    }

    LaunchedEffect(path) {
        state = AndroidPlaybackState.Initializing
        try {
            controller = AndroidLibVlcController.create(context, path) { state = it }
            state = AndroidPlaybackState.Ready
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            controller = null
            state = AndroidPlaybackState.Failed(exception.message ?: "LibVLC could not initialize.")
        }
    }

    val controllerToRelease = controller
    DisposableEffect(controllerToRelease) {
        onDispose { controllerToRelease?.release() }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (mediaClass == EmbedFileClass.Video) {
                controller?.let { AndroidLibVlcVideoSurface(it) }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    enabled = controller != null,
                    onClick = {
                        controller?.let { active ->
                            try {
                                active.togglePlayback()
                            } catch (exception: Exception) {
                                state = AndroidPlaybackState.Failed(
                                    exception.message ?: "LibVLC could not play this file.",
                                )
                            }
                        }
                    },
                ) {
                    val action = if (state == AndroidPlaybackState.Playing) "Pause" else "Play"
                    Text("$action ${mediaClass.name.lowercase()}")
                }
                Text(
                    text = path.fileName.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                )
            }
            (state as? AndroidPlaybackState.Failed)?.let { failure ->
                Text(
                    text = failure.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun AndroidLibVlcVideoSurface(controller: AndroidLibVlcController) {
    val context = LocalContext.current
    val videoLayout = remember(controller) { VLCVideoLayout(context) }

    DisposableEffect(controller, videoLayout) {
        controller.attach(videoLayout)
        onDispose { controller.detach() }
    }

    AndroidView(
        factory = { videoLayout },
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
    )
}

private sealed interface AndroidPlaybackState {
    data object Initializing : AndroidPlaybackState
    data object Ready : AndroidPlaybackState
    data object Playing : AndroidPlaybackState
    data object Paused : AndroidPlaybackState
    data object Ended : AndroidPlaybackState
    data class Failed(val message: String) : AndroidPlaybackState
}

private class AndroidLibVlcController private constructor(
    private val libVlc: LibVLC,
    private val mediaPlayer: MediaPlayer,
    private val path: Path,
    private val onState: (AndroidPlaybackState) -> Unit,
) {
    private var hasMedia = false
    private var viewsAttached = false

    init {
        mediaPlayer.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Playing -> onState(AndroidPlaybackState.Playing)
                MediaPlayer.Event.Paused -> onState(AndroidPlaybackState.Paused)
                MediaPlayer.Event.Stopped -> onState(AndroidPlaybackState.Ready)
                MediaPlayer.Event.EndReached -> onState(AndroidPlaybackState.Ended)
                MediaPlayer.Event.EncounteredError -> onState(
                    AndroidPlaybackState.Failed("LibVLC could not decode this file."),
                )
                else -> Unit
            }
        }
    }

    fun attach(videoLayout: VLCVideoLayout) {
        if (viewsAttached) return
        mediaPlayer.attachViews(videoLayout, null, false, false)
        viewsAttached = true
    }

    fun detach() {
        if (!viewsAttached) return
        mediaPlayer.detachViews()
        viewsAttached = false
    }

    fun togglePlayback() {
        if (mediaPlayer.isPlaying) {
            mediaPlayer.pause()
            return
        }

        if (!hasMedia) {
            val media = Media(libVlc, Uri.fromFile(path.toFile()))
            try {
                mediaPlayer.media = media
                hasMedia = true
            } finally {
                media.release()
            }
        }
        mediaPlayer.play()
    }

    fun release() {
        mediaPlayer.setEventListener(null)
        try {
            if (hasMedia) mediaPlayer.stop()
            detach()
        } finally {
            try {
                mediaPlayer.release()
            } finally {
                libVlc.release()
            }
        }
    }

    companion object {
        fun create(
            context: Context,
            path: Path,
            onState: (AndroidPlaybackState) -> Unit,
        ): AndroidLibVlcController {
            val libVlc = LibVLC(context)
            val mediaPlayer = try {
                MediaPlayer(libVlc)
            } catch (exception: Exception) {
                libVlc.release()
                throw exception
            }
            return try {
                AndroidLibVlcController(libVlc, mediaPlayer, path, onState)
            } catch (exception: Exception) {
                mediaPlayer.release()
                libVlc.release()
                throw exception
            }
        }
    }
}