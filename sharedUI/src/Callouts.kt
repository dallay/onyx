package com.dallay.onyx

import androidx.compose.ui.graphics.Color

/**
 * How one callout type draws: the label its chip shows and the color of its bar and tint.
 *
 * The parser keeps the type exactly as it was written; this table is where a type becomes a look.
 * It is pinned as data by `CalloutsJvmTest`, so an alias that stopped resolving to its family or a
 * color that changed by accident fails a test instead of drifting on screen.
 */
data class CalloutLook(
    /** The text the chip shows: the family's own name, or the raw type when it is unknown. */
    val label: String,

    /** The color of the left bar and of the faint background the body is tinted with. */
    val color: Color,
)

/**
 * Obsidian's core callout families and their aliases, each with the color it draws as.
 *
 * The color values follow the hues Obsidian paints its core callouts in; the chip replaces
 * Obsidian's icon (no icon dependency), so the label is the family name.
 */
private val CALLOUT_FAMILIES: Map<String, CalloutLook> = mapOf(
    "note" to CalloutLook("note", Color(0xFF4E90E0)),
    "abstract" to CalloutLook("abstract", Color(0xFF00BFBC)),
    "info" to CalloutLook("info", Color(0xFF5B8DEF)),
    "todo" to CalloutLook("todo", Color(0xFF4E90E0)),
    "tip" to CalloutLook("tip", Color(0xFF00C6A7)),
    "success" to CalloutLook("success", Color(0xFF22B05E)),
    "question" to CalloutLook("question", Color(0xFFD6A213)),
    "warning" to CalloutLook("warning", Color(0xFFE0A23C)),
    "failure" to CalloutLook("failure", Color(0xFFE05656)),
    "danger" to CalloutLook("danger", Color(0xFFE14A4A)),
    "bug" to CalloutLook("bug", Color(0xFFE14A4A)),
    "example" to CalloutLook("example", Color(0xFF9A6FF0)),
    "quote" to CalloutLook("quote", Color(0xFF9E9E9E)),
)

/** The aliases Obsidian resolves to a family, so `[!tldr]` draws as an abstract callout. */
private val CALLOUT_ALIASES: Map<String, String> = mapOf(
    "summary" to "abstract",
    "tldr" to "abstract",
    "hint" to "tip",
    "important" to "tip",
    "check" to "success",
    "done" to "success",
    "help" to "question",
    "faq" to "question",
    "caution" to "warning",
    "attention" to "warning",
    "fail" to "failure",
    "missing" to "failure",
    "error" to "danger",
    "cite" to "quote",
)

/**
 * The look [type] draws as, matched without case.
 *
 * A type the table does not know keeps the note's look and shows its name exactly as it was
 * written — Obsidian's own fallback for an unknown callout type.
 */
fun calloutLook(type: String): CalloutLook {
    val lowered = type.lowercase()
    val family = CALLOUT_ALIASES[lowered] ?: lowered
    return CALLOUT_FAMILIES[family] ?: CalloutLook(label = type, color = CALLOUT_FAMILIES.getValue("note").color)
}

/** Whether a callout with [fold]'s marker shows its body before the user has said anything. */
fun calloutStartsExpanded(fold: CalloutFold): Boolean = fold != CalloutFold.CollapsedByDefault

/** The title a callout without one shows: the type it was written with, capitalized. */
fun calloutFallbackTitle(type: String): String = type.replaceFirstChar { it.uppercaseChar() }
