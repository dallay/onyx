package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dallay.onyx.engine.Backlink
import com.dallay.onyx.engine.NoteRef
import com.dallay.onyx.engine.ShowResult
import java.awt.Frame

private val NOTES_PANE_WIDTH = 340.dp
private val BACKLINKS_PANE_WIDTH = 300.dp
private val PROGRESS_HEIGHT = 4.dp

/**
 * The whole window, in one of its two states.
 *
 * With no vault open it is the launcher: the recent vaults and the two ways in. With a vault open
 * it is the three regions of the MVP — note list, note, backlinks — behind a vault bar that leads
 * back to the launcher. It reads and writes [OnyxDesktopState] only; no engine call happens here.
 *
 * The palette is put in place by whoever owns the window, so dialogs drawn outside this composable
 * speak the same colours; here only the surface is picked up from it.
 *
 * [owner] is the window a native dialog (the folder chooser) is parented to; no other state
 * depends on it.
 */
@Composable
fun OnyxDesktopScreen(state: OnyxDesktopState, owner: Frame? = null) {
    val chrome = rememberOnyxChrome()
    Surface(modifier = Modifier.fillMaxSize(), color = Onyx.colors.window) {
        if (state.isOpen) VaultScreen(state, chrome) else StartScreen(state, owner, chrome)
    }
}

/** The open-vault state: vault bar, error banner, and the three panes. */
@Composable
private fun VaultScreen(state: OnyxDesktopState, chrome: OnyxChrome) {
    // The same top inset as the launcher: the vault bar is drawn under the window's title bar too,
    // so without it the traffic lights would sit on top of the vault's name.
    Column(Modifier.fillMaxSize().padding(top = chrome.contentTopInset)) {
        VaultBar(state)
        Box(Modifier.fillMaxWidth().height(PROGRESS_HEIGHT)) {
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxSize())
        }
        state.error?.let { ErrorBanner(it) }
        HorizontalDivider()
        Row(Modifier.fillMaxSize()) {
            NotesPane(state, Modifier.width(NOTES_PANE_WIDTH).fillMaxHeight())
            VerticalDivider()
            NotePane(state, Modifier.weight(1f).fillMaxHeight())
            VerticalDivider()
            BacklinksPane(state, Modifier.width(BACKLINKS_PANE_WIDTH).fillMaxHeight())
        }
    }
}

@Composable
private fun VaultBar(state: OnyxDesktopState) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Onyx", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = state.vaultPath,
                onValueChange = { state.vaultPath = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Vault path") },
                placeholder = { Text("Path to the vault, or set $ONYX_VAULT") },
            )
            Button(onClick = state::openVault, enabled = !state.busy && !state.editing) {
                Text(if (state.isOpen) "Reopen vault" else "Open vault")
            }
            // The way back to the picker. A draft in the editor refuses the move in the state, with
            // a message, rather than being dropped silently; that is why this stays enabled.
            TextButton(onClick = state::closeVault) { Text("All vaults") }
        }
        state.openedVault?.let { vault ->
            Text(
                text = "${state.notes.size} notes in $vault",
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The one error surface: the vault screen's banner and the start screen's inline message. */
@Composable
internal fun ErrorBanner(message: String) {
    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.errorContainer) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun NotesPane(state: OnyxDesktopState, modifier: Modifier) {
    Column(modifier) {
        // The only explicit refresh: it re-lists the vault and re-reads the open note, so a file
        // edited outside the app reaches the window without reopening the vault.
        PaneHeader("Notes") {
            if (state.isOpen) {
                TextButton(onClick = state::refresh, enabled = !state.busy) {
                    Text("Refresh")
                }
            }
        }
        when {
            !state.isOpen -> PaneMessage("Open a vault to list its notes.")
            state.notes.isEmpty() -> PaneMessage("This vault has no notes.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(state.notes, key = { it.path }) { note ->
                    NoteRow(
                        note = note,
                        selected = state.selected?.path == note.path,
                        // The editor keeps the pane until it is saved or cancelled, so a click that
                        // would leave it cannot discard the draft. Disabling it says so up front.
                        enabled = !state.editing,
                        onClick = { state.select(note) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NoteRow(note: NoteRef, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(
            text = note.title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${note.kind} · ${note.path}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun NotePane(state: OnyxDesktopState, modifier: Modifier) {
    val shown = state.note
    val target = state.selected
    Column(modifier) {
        PaneHeader("Note") {
            if (shown != null && target != null) {
                if (state.editing) {
                    TextButton(onClick = state::cancelEdit, enabled = !state.busy) {
                        Text("Cancel")
                    }
                    Button(onClick = state::save, enabled = !state.busy) {
                        Text("Save")
                    }
                } else {
                    TextButton(onClick = state::startEdit) {
                        Text("Edit body")
                    }
                }
            }
        }
        when {
            shown == null || target == null -> PaneMessage(
                when {
                    target == null -> "Select a note to read it."
                    state.busy -> "Loading ${target.title}…"
                    else -> "Could not show ${target.title}. The message above explains why."
                },
            )

            state.editing -> NoteEditor(shown, state, Modifier.weight(1f))

            // Remounting per note resets the scroll offset, so a new note always starts at the top.
            else -> key(shown.path) {
                NoteContent(shown, state, Modifier.weight(1f))
            }
        }
    }
}

/**
 * The raw body of the note, in a multiline field bound to [OnyxDesktopState.draft].
 *
 * The draft never contains the frontmatter, so this pane cannot show, edit or duplicate it: the
 * engine keeps that block byte for byte and only replaces what follows it.
 */
@Composable
private fun NoteEditor(shown: ShowResult, state: OnyxDesktopState, modifier: Modifier) {
    Column(modifier.padding(horizontal = 32.dp, vertical = 24.dp)) {
        Text(text = shown.title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Editing the body of ${shown.path}. The frontmatter stays as it is and is not " +
                "editable here; Save or Cancel to leave the editor.",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = state.draft,
            onValueChange = { state.draft = it },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = { Text("Body") },
            placeholder = { Text("Write the note body as Markdown.") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

@Composable
private fun NoteContent(shown: ShowResult, state: OnyxDesktopState, modifier: Modifier) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        SelectionContainer {
            Text(text = shown.title, style = MaterialTheme.typography.headlineMedium)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = listOf(shown.kind, shown.path).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.tags.isNotEmpty()) {
            Text(
                text = shown.tags.joinToString(" ") { "#$it" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(20.dp))
        HorizontalDivider()
        Spacer(Modifier.height(20.dp))
        val body = noteBody(shown.source).trim()
        if (body.isEmpty()) {
            SelectionContainer {
                Text(
                    text = "This note has no body.",
                    style = MaterialTheme.typography.bodyLarge,
                    lineHeight = 26.sp,
                )
            }
        } else {
            // The body is Markdown, so it is parsed once per note and drawn block by block. The
            // selection container keeps every span selectable, links included.
            val document = remember(body) { parseMarkdown(body) }
            SelectionContainer {
                MarkdownBody(
                    document = document,
                    exists = { target -> state.resolve(target) != null },
                    onWikilink = { target -> state.resolve(target)?.let { state.select(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        SectionLabel("Links")
        if (shown.links.isEmpty()) {
            Hint("This note links nowhere.")
        } else {
            shown.links.forEach { link -> LinkRow(link = link, state = state) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun LinkRow(link: String, state: OnyxDesktopState) {
    val target = state.resolve(link)
    if (target == null) {
        Text(
            text = "→ $link (no such note)",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    TextButton(onClick = { state.select(target) }) {
        Text(link)
    }
}

@Composable
private fun BacklinksPane(state: OnyxDesktopState, modifier: Modifier) {
    val selected = state.selected
    Column(modifier) {
        PaneHeader("Backlinks")
        selected?.let {
            Text(
                text = it.title,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val failure = state.backlinksError
        when {
            selected == null -> PaneMessage("Select a note to see what links to it.")
            failure != null -> PaneMessage("Backlinks are unavailable: $failure")
            state.busy -> PaneMessage("Looking for notes that link here…")
            state.backlinks.isEmpty() -> PaneMessage("No notes link to this one.")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(state.backlinks) { backlink ->
                    BacklinkRow(backlink = backlink, onClick = { state.select(backlink.source) })
                }
            }
        }
    }
}

@Composable
private fun BacklinkRow(backlink: Backlink, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(
            text = backlink.source.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${backlink.source.kind} · ${backlink.predicate}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The header of one pane, with an optional action on the right. */
@Composable
private fun PaneHeader(title: String, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(vertical = 14.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        action?.invoke()
    }
    HorizontalDivider()
}

@Composable
private fun PaneMessage(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionLabel(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun Hint(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
