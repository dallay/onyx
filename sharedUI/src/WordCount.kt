package com.dallay.onyx

internal fun countWords(body: String): Int {
    var count = 0
    var insideWord = false

    for (character in body) {
        if (character.isWhitespace()) {
            insideWord = false
        } else if (!insideWord) {
            count++
            insideWord = true
        }
    }

    return count
}