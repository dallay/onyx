package com.dallay.onyx.recents

/**
 * How many recent vaults a launcher keeps, newest first.
 *
 * It is a rule of the list rather than a preference of one host: the desktop window, the Android
 * activity and the iOS launcher must forget at the same point, or the same vaults they were opened
 * from stop lining up.
 */
const val MAX_RECENT_VAULTS: Int = 8

/**
 * One entry of a launcher's recent list: a folder that was opened as a vault before.
 *
 * [path] names the vault folder and is never rewritten; [displayName] is the optional label the user
 * gave it and is the only part a rename touches. Without one, [name] is the folder's own name, so a
 * vault is recognisable by the folder it lives in rather than by its full path.
 *
 * **Why here.** The desktop window keeps its launcher in `sharedUI`, which is a JVM-only Compose
 * module the iOS app does not link. This type and the rules below are the Compose-free part of that
 * launcher, so the iOS app applies the same ordering, deduplication, cap and labels instead of
 * transcribing them into Swift — and the two cannot drift apart.
 *
 * The path is the host's own text for the folder (`Documents/vault` on iOS, an absolute path on the
 * desktop) rather than a platform file object: a `java.nio.file.Path` cannot cross into
 * Kotlin/Native, and nothing in these rules needs the file itself.
 */
data class RecentVault(val path: String, val displayName: String? = null) {
    /** The last segment of [path]: what the vault is called on disk. */
    val folderName: String
        get() {
            val trimmed = path.trim()
            // A trailing separator names the folder too ("/vaults/notes/" is "notes"), so it is
            // dropped before the last segment is taken. Both separators are read because the same
            // list can hold a path written on Windows beside one written on macOS.
            val last = trimmed.trimEnd('/', '\\')
                .substringAfterLast('/')
                .substringAfterLast('\\')
            return last.ifEmpty { trimmed }
        }

    /** The label a row shows: the display name if the user set one, else [folderName]. */
    val name: String
        get() = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: folderName

    /** Whether [name] is a name the user chose rather than the folder's own. */
    val hasCustomName: Boolean get() = displayName?.isNotBlank() == true
}

/**
 * What a launcher can say about a remembered vault without opening it.
 *
 * [Available] is the only state a vault can be opened from; the other two are drawn differently so a
 * folder that moved or lost its permissions does not look like one that would open.
 */
enum class RecentVaultAvailability {
    /** The folder is there and can be listed. */
    Available,

    /** The folder is gone, or is no longer a folder. */
    Missing,

    /** The folder is there but this user may not read it. */
    Unreadable,
}

/**
 * The state of a vault folder from what the host observed about it.
 *
 * Looking is the host's job — `java.nio.file` on the JVM hosts, `FileManager` on iOS — but what the
 * observations *mean* is the same everywhere and lives here: a folder that is gone and a path that
 * is a file are both [RecentVaultAvailability.Missing], because neither is a vault to open, while a
 * folder that is present but cannot be listed is [RecentVaultAvailability.Unreadable], which is a
 * different sentence to show and one the user can act on.
 *
 * [isListable] is the answer to "can this user list the folder", not the read bit alone: an ACL can
 * refuse the listing the engine is about to do.
 */
fun recentVaultAvailability(
    exists: Boolean,
    isDirectory: Boolean,
    isListable: Boolean,
): RecentVaultAvailability = when {
    !exists || !isDirectory -> RecentVaultAvailability.Missing
    !isListable -> RecentVaultAvailability.Unreadable
    else -> RecentVaultAvailability.Available
}

/**
 * The identity two entries of a list share when they name the same folder.
 *
 * Two spellings of one folder — `/vaults/./notes/`, `/vaults/work/../notes`, `C:\vaults\notes` — must
 * not become two rows of the launcher, so entries are compared by this key rather than by their
 * text. It is a lexical normalisation, deliberately not a filesystem one: it does not resolve
 * symlinks, and it does not touch the disk, so it answers the same on every host and cannot fail.
 *
 * The key is only for comparison; [RecentVault.path] keeps the spelling the host stored, which is
 * what a row shows and what a vault is opened from.
 */
fun recentVaultKey(path: String): String {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return ""
    // A drive letter ("C:") is a root of its own: it is kept, and the segments follow it.
    val drive = trimmed.length >= 2 && trimmed[1] == ':' && trimmed[0].isLetter()
    val absolute = drive || trimmed.startsWith('/') || trimmed.startsWith('\\')
    val prefix = when {
        drive -> trimmed.substring(0, 2) + '/'
        absolute -> "/"
        else -> ""
    }
    val segments = ArrayDeque<String>()
    for (segment in (if (drive) trimmed.substring(2) else trimmed).split('/', '\\')) {
        when (segment) {
            "", "." -> Unit
            ".." -> when {
                // ".." from a root is the root: a path can never climb out of it.
                segments.isNotEmpty() && segments.last() != ".." -> segments.removeLast()
                absolute -> Unit
                else -> segments.addLast("..")
            }

            else -> segments.addLast(segment)
        }
    }
    return prefix + segments.joinToString("/")
}

/**
 * [entries] in the order a launcher shows them after [opened] was opened: newest first, one row per
 * folder, and no more than [cap] rows.
 *
 * A vault that is already on the list moves to the front instead of being added twice, and it keeps
 * the label the user gave it: a rename is not undone by opening the vault again. When it is not on
 * the list yet, the entry that was passed in is used as it came, so an opener may hand in a label
 * with the path and have it recorded.
 */
fun recentVaultsAfterOpening(
    entries: List<RecentVault>,
    opened: RecentVault,
    cap: Int = MAX_RECENT_VAULTS,
): List<RecentVault> {
    val key = recentVaultKey(opened.path)
    val known = entries.firstOrNull { recentVaultKey(it.path) == key }
    val entry = when {
        known == null -> opened
        known.displayName != null -> known
        else -> RecentVault(path = known.path, displayName = opened.displayName)
    }
    val rest = entries.filterNot { recentVaultKey(it.path) == key }
    return normaliseRecentVaults(listOf(entry) + rest, cap)
}

/** [entries] without the vault at [path]; a path no entry names leaves the list as it was. */
fun recentVaultsAfterRemoving(entries: List<RecentVault>, path: String): List<RecentVault> {
    val key = recentVaultKey(path)
    return entries.filterNot { recentVaultKey(it.path) == key }
}

/**
 * [entries] with the label of the vault at [path] replaced by [displayName].
 *
 * Only the label changes: the path a vault is opened from is never rewritten. A blank name clears the
 * override so the row falls back to the folder's own name, which is how a rename is undone. The
 * order is kept, because a rename is not an open.
 */
fun recentVaultsAfterRenaming(
    entries: List<RecentVault>,
    path: String,
    displayName: String?,
): List<RecentVault> {
    val key = recentVaultKey(path)
    val index = entries.indexOfFirst { recentVaultKey(it.path) == key }
    if (index < 0) return entries.toList()
    val trimmed = displayName?.trim()?.takeIf { it.isNotEmpty() }
    if (entries[index].displayName == trimmed) return entries.toList()
    return entries.toMutableList().also { it[index] = entries[index].copy(displayName = trimmed) }
}

/**
 * [entries] as a launcher may show them once: one row per folder, first spelling wins, at most
 * [cap] rows.
 *
 * It is applied to every list that is loaded as well as to every one that changes, so a file
 * somebody edited by hand cannot make the launcher draw a vault twice or grow without bound.
 */
fun normaliseRecentVaults(
    entries: List<RecentVault>,
    cap: Int = MAX_RECENT_VAULTS,
): List<RecentVault> {
    val seen = HashSet<String>()
    val kept = ArrayList<RecentVault>(minOf(entries.size, maxOf(cap, 0)))
    for (entry in entries) {
        if (kept.size >= cap) break
        if (seen.add(recentVaultKey(entry.path))) kept.add(entry)
    }
    return kept
}

// MARK: - The file the list is stored in

/** The key a stored vault's path is written under, `vault.1` for the newest entry. */
private const val VAULT_KEY_PREFIX = "vault."

/** The key a stored vault's display name is written under, beside its `vault.N` path. */
private const val NAME_KEY_PREFIX = "name."

/**
 * The recent list as the text of a `recent-vaults.properties` file: one `vault.N` path per entry,
 * with an optional `name.N` display name beside it, most recent first.
 *
 * The format is the one the desktop window and the Android activity already write with
 * `java.util.Properties`, and this encoder reproduces it rather than inventing a second one: the
 * same `key=value` lines, `#` comments, `\` escapes and `\uXXXX` for anything outside ASCII. An
 * existing file therefore loads unchanged on every host, and a file this writes is one the desktop
 * reads.
 *
 * Only a name the user chose is written, so a folder renamed on disk keeps showing through until
 * the user overrides it.
 */
fun encodeRecentVaults(entries: List<RecentVault>): String {
    val out = StringBuilder()
    out.append("#Onyx recent vaults, most recent first.\n")
    entries.forEachIndexed { index, vault ->
        val number = index + 1
        out.append(VAULT_KEY_PREFIX).append(number).append('=')
            .append(escapePropertyValue(vault.path)).append('\n')
        vault.displayName?.takeIf { it.isNotBlank() }?.let { name ->
            out.append(NAME_KEY_PREFIX).append(number).append('=')
                .append(escapePropertyValue(name.trim())).append('\n')
        }
    }
    return out.toString()
}

/**
 * The recent list a `recent-vaults.properties` file holds, most recent first.
 *
 * Keys are read in order rather than counted, so a gap a user left while editing the file skips one
 * entry instead of hiding the rest — the same tolerance the desktop's reader has. An absent or
 * garbled file is an empty list: a launcher with no history beats a window that will not open. The
 * answer is normalised, so a hand-written duplicate or a list longer than [MAX_RECENT_VAULTS] is
 * shown as one row per folder, newest first.
 */
fun decodeRecentVaults(text: String): List<RecentVault> {
    if (text.isBlank()) return emptyList()
    val properties = propertyEntries(text)
    val vaults = mutableListOf<RecentVault>()
    var index = 1
    while (true) {
        val path = properties["$VAULT_KEY_PREFIX$index"]?.trim()
        if (path == null) break
        if (path.isNotEmpty()) {
            vaults.add(
                RecentVault(
                    path = path,
                    displayName = properties["$NAME_KEY_PREFIX$index"]?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        index += 1
    }
    return normaliseRecentVaults(vaults)
}

/** Escapes [value] the way `java.util.Properties.store` writes one. */
private fun escapePropertyValue(value: String): String {
    val out = StringBuilder(value.length)
    value.forEachIndexed { index, char ->
        when {
            char == '\\' -> out.append("\\\\")
            char == '\t' -> out.append("\\t")
            char == '\n' -> out.append("\\n")
            char == '\r' -> out.append("\\r")
            char == '\u000C' -> out.append("\\f")
            // A leading space is the one space a reader would otherwise swallow.
            char == ' ' && index == 0 -> out.append("\\ ")
            // Outside printable ASCII the file is written as escapes, because a properties file is
            // read as Latin-1: anything else would be a different path after a round trip.
            char < ' ' || char > '~' -> out
                .append("\\u")
                .append(char.code.toString(16).padStart(4, '0'))

            else -> out.append(char)
        }
    }
    return out.toString()
}

/**
 * The `key=value` lines of [text], unescaped, as a properties reader sees them.
 *
 * It reads the subset `java.util.Properties` writes and a person hand-editing the file produces:
 * `#`/`!` comments, blank lines, `=`/`:`/whitespace between a key and its value, a trailing `\` that
 * continues a long line, and the `\t`, `\n`, `\r`, `\f`, `\ ` and `\uXXXX` escapes. The first line
 * that names a key wins, as it does in a properties file.
 */
private fun propertyEntries(text: String): Map<String, String> {
    val entries = LinkedHashMap<String, String>()
    val lines = text.lines()
    var index = 0
    while (index < lines.size) {
        var line = lines[index].trimStart()
        index += 1
        // An odd number of trailing backslashes ends the natural line here and the next one
        // continues it; an even number is an escaped backslash and the line is complete.
        while (trailingBackslashes(line) % 2 == 1 && index < lines.size) {
            line = line.dropLast(1) + lines[index].trimStart()
            index += 1
        }
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
        val (key, value) = splitProperty(line) ?: continue
        if (key.isNotEmpty()) entries[key] = value
    }
    return entries
}

private fun trailingBackslashes(line: String): Int {
    var count = 0
    while (count < line.length && line[line.length - 1 - count] == '\\') count += 1
    return count
}

/** One logical line as its unescaped key and value, or `null` when the line names no key. */
private fun splitProperty(line: String): Pair<String, String>? {
    val key = StringBuilder()
    var at = 0
    var separated = false
    while (at < line.length) {
        val char = line[at]
        if (char == '\\') {
            val escaped = unescapeProperty(line, at + 1)
            if (escaped == null) {
                at += 1
                continue
            }
            key.append(escaped.first)
            at = escaped.second
            continue
        }
        if (char == '=' || char == ':' || char.isPropertySpace()) {
            separated = true
            break
        }
        key.append(char)
        at += 1
    }
    if (!separated) return if (key.isEmpty()) null else key.toString() to ""
    while (at < line.length && line[at].isPropertySpace()) at += 1
    if (at < line.length && (line[at] == '=' || line[at] == ':')) {
        at += 1
        while (at < line.length && line[at].isPropertySpace()) at += 1
    }
    val value = StringBuilder()
    while (at < line.length) {
        val char = line[at]
        if (char == '\\') {
            val escaped = unescapeProperty(line, at + 1)
            if (escaped == null) {
                at += 1
                continue
            }
            value.append(escaped.first)
            at = escaped.second
            continue
        }
        value.append(char)
        at += 1
    }
    return key.toString() to value.toString()
}

/**
 * The character the escape at [start] stands for, with the index just past it, or `null` when the
 * escape is cut off by the end of the line.
 *
 * An escape a properties file does not define is the character itself, which is what
 * `java.util.Properties` does with it: a hand-edited `C:\notes` keeps its `n` rather than losing it.
 */
private fun unescapeProperty(text: String, start: Int): Pair<Char, Int>? {
    if (start >= text.length) return null
    return when (val char = text[start]) {
        't' -> '\t' to start + 1
        'n' -> '\n' to start + 1
        'r' -> '\r' to start + 1
        'f' -> '\u000C' to start + 1
        'u' -> {
            val hex = text.substring(start + 1, minOf(start + 5, text.length))
            val code = if (hex.length == 4) hex.toIntOrNull(16) else null
            if (code != null) code.toChar() to start + 5 else char to start + 1
        }

        else -> char to start + 1
    }
}

private fun Char.isPropertySpace(): Boolean = this == ' ' || this == '\t' || this == '\u000C'
