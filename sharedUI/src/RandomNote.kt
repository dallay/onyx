package com.dallay.onyx

import com.dallay.onyx.engine.NoteRef

internal fun chooseRandomNote(notes: List<NoteRef>, nextIndex: (Int) -> Int): NoteRef? {
    if (notes.isEmpty()) return null
    return notes.getOrNull(nextIndex(notes.size))
}