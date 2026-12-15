package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopLibVlcStateTest {
    @Test
    fun nativeOpeningAndBufferingStatesMapToStarting() {
        assertEquals(DesktopPlaybackState.Starting, desktopPlaybackStateFromLibVlc(0))
        assertEquals(DesktopPlaybackState.Starting, desktopPlaybackStateFromLibVlc(1))
        assertEquals(DesktopPlaybackState.Starting, desktopPlaybackStateFromLibVlc(2))
    }

    @Test
    fun nativeStatesMapToUserVisiblePlaybackStates() {
        assertEquals(DesktopPlaybackState.Playing, desktopPlaybackStateFromLibVlc(3))
        assertEquals(DesktopPlaybackState.Paused, desktopPlaybackStateFromLibVlc(4))
        assertEquals(DesktopPlaybackState.Ended, desktopPlaybackStateFromLibVlc(6))
        assertEquals(
            DesktopPlaybackState.Failed("LibVLC reported a playback error."),
            desktopPlaybackStateFromLibVlc(7),
        )
    }

    @Test
    fun nativeErrorMessageIsPreservedForThePlayer() {
        assertEquals(
            DesktopPlaybackState.Failed("video output unavailable"),
            desktopPlaybackStateFromLibVlc(7, "video output unavailable"),
        )
    }
}