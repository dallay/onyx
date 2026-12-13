package com.dallay.onyx

import kotlin.test.Test
import kotlin.test.assertEquals

class WordCountJvmTest {
    @Test
    fun `empty and whitespace-only bodies have no words`() {
        assertEquals(0, countWords(""))
        assertEquals(0, countWords(" \t\n\r\u00a0\u2003"))
    }

    @Test
    fun `counts non-empty whitespace-delimited tokens without parsing punctuation or markdown`() {
        assertEquals(5, countWords("## title\n**bold word**\t[a](b)"))
    }

    @Test
    fun `recounts each current draft`() {
        assertEquals(1, countWords("first"))
        assertEquals(3, countWords("first\nsecond third"))
    }
}