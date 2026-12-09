package com.dallay.onyx

/**
 * The pure footnote rules the renderer draws with.
 *
 * The parser leaves a `[^name]: text` definition where it was written; Obsidian shows definitions
 * collected at the end of the document under a "Footnotes" heading, so the body draws everything
 * else and the section draws the definitions. These three functions are the whole of that rule,
 * tested on the JVM without a composition.
 */

/** The footnote definitions of [document], in document order: what the Footnotes section draws. */
internal fun footnoteDefinitions(document: MarkdownDocument): List<MarkdownBlock.FootnoteDefinition> =
    document.blocks.mapNotNull { block -> block as? MarkdownBlock.FootnoteDefinition }

/** The blocks the note body draws: every block but the definitions, which move to the section. */
internal fun bodyBlocks(document: MarkdownDocument): List<MarkdownBlock> =
    document.blocks.filterNot { it is MarkdownBlock.FootnoteDefinition }

/** The names [document] defines, which decides whether a reference links or stays plain text. */
internal fun definedFootnoteNames(document: MarkdownDocument): Set<String> =
    footnoteDefinitions(document).map { it.name }.toSet()
