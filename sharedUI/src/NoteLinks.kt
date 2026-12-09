package com.dallay.onyx

/**
 * The outgoing links panel's pure half: what the show payload's raw `[[...]]` destinations become
 * as rows.
 */

/**
 * The links of one note as rows, one per distinct destination, in the order the note wrote them.
 *
 * The engine reports every occurrence in document order, and a note that links three times to the
 * same target still points at one note — the panel lists destinations, like Obsidian's outgoing
 * links pane does. A repeated destination keeps its first position, so the panel's order is the
 * note's own reading order.
 */
fun distinctLinks(links: List<String>): List<String> {
    val seen = LinkedHashSet<String>()
    links.forEach { link -> if (link.isNotBlank()) seen.add(link) }
    return seen.toList()
}
