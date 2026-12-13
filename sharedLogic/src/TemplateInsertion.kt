package com.dallay.onyx.engine

data class TemplateInsertionResult(val text: String, val cursorUtf16: Int)

/** Replaces the selected UTF-16 range, or inserts at the cursor when both offsets are equal. */
fun insertTemplateText(
    draft: String,
    insertedText: String,
    selectionStartUtf16: Int,
    selectionEndUtf16: Int,
): TemplateInsertionResult {
    require(selectionStartUtf16 in 0..draft.length && selectionEndUtf16 in 0..draft.length) {
        "Selection offsets must be within the draft's UTF-16 length"
    }
    val start = minOf(selectionStartUtf16, selectionEndUtf16)
    val end = maxOf(selectionStartUtf16, selectionEndUtf16)
    return TemplateInsertionResult(
        text = draft.replaceRange(start, end, insertedText),
        cursorUtf16 = start + insertedText.length,
    )
}