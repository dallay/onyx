package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudioRecordingTest {
    @Test
    fun `audio embed link replaces the selected draft range and returns its caret`() {
        assertEquals(
            AudioAttachmentEdit("Before ![[Audio/Recording.wav]]after", 31),
            audioAttachmentEdit("Before after", selectionStart = 7, selectionLength = 0, path = "Audio/Recording.wav"),
        )
        assertNull(audioAttachmentEdit("Draft", 0, 0, "../outside.wav"))
        assertNull(audioAttachmentEdit("Draft", 0, 0, "Audio/Recording.mp3"))
    }
}