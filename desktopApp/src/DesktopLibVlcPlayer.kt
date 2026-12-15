package com.dallay.onyx

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DesktopLibVlcPlayer(
    path: Path,
    mediaClass: EmbedFileClass,
    runtime: DesktopLibVlcRuntime,
    modifier: Modifier = Modifier,
) {
    val hasVideo = mediaClass == EmbedFileClass.Video
    val api = remember(runtime) { JniDesktopMediaApi(runtime) }
    val controller = remember(path, hasVideo, runtime) {
        DesktopLibVlcController(path, hasVideo, api)
    }
    var playbackState by remember(controller) { mutableStateOf(controller.state) }
    var videoFrame by remember(controller) { mutableStateOf<ImageBitmap?>(null) }
    var videoOutputError by remember(controller) { mutableStateOf<String?>(null) }
    var mediaCommandBusy by remember(controller) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(controller) {
        try {
            while (isActive) {
                delay(66)
                controller.refreshState()
                playbackState = controller.state
                val nextFrame = controller.latestVideoFrame()
                if (nextFrame != null) {
                    videoFrame = withContext(Dispatchers.Default) { nextFrame.toImageBitmap() }
                    videoOutputError = null
                } else if (hasVideo && playbackState == DesktopPlaybackState.Playing && videoFrame == null) {
                    videoOutputError = controller.lastError()
                } else {
                    videoOutputError = null
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { controller.close() }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
    ) {
        if (hasVideo) {
            Box(
                modifier = Modifier.fillMaxWidth().height(240.dp).background(Color.Black).semantics {
                    contentDescription = when {
                        playbackState == DesktopPlaybackState.Ended -> "Video playback ended"
                        playbackState is DesktopPlaybackState.Failed -> "Video output failed"
                        videoFrame != null -> "Video frame available"
                        else -> "Video output waiting"
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                videoFrame?.let { image ->
                    Image(
                        bitmap = image,
                        contentDescription = "Embedded video",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    if (!mediaCommandBusy) {
                        mediaCommandBusy = true
                        playbackState = if (playbackState == DesktopPlaybackState.Playing) {
                            DesktopPlaybackState.Pausing
                        } else {
                            DesktopPlaybackState.Starting
                        }
                        scope.launch {
                            try {
                                controller.togglePlayback()
                            } finally {
                                playbackState = controller.state
                                videoOutputError = null
                                mediaCommandBusy = false
                            }
                        }
                    }
                },
                enabled = !mediaCommandBusy &&
                        playbackState != DesktopPlaybackState.Starting &&
                        playbackState != DesktopPlaybackState.Pausing,
            ) {
                Text(
                    when (playbackState) {
                        DesktopPlaybackState.Starting -> "Starting…"
                        DesktopPlaybackState.Pausing -> "Pausing…"
                        DesktopPlaybackState.Playing -> "Pause"
                        else -> "Play"
                    },
                )
            }
            val errorMessage = (playbackState as? DesktopPlaybackState.Failed)?.message ?: videoOutputError
            errorMessage?.let { message ->
                Text(message, color = Onyx.colors.dangerText)
            }
        }
    }
}