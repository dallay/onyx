package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.dallay.onyx.engine.GlobalSearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The persistent search surface shared by the desktop sidebar and Android's compact pane. */
@Composable
internal fun GlobalSearchPane(state: OnyxDesktopState, modifier: Modifier = Modifier) {
    val hostServices = host
    val scope = rememberCoroutineScope()
    var attachmentOpenError by remember(state.openedVault) { mutableStateOf<String?>(null) }
    Column(modifier) {
        Text(
            text = "Search",
            modifier = Modifier.padding(horizontal = Onyx.space.md, vertical = Onyx.space.sm),
            style = Onyx.type.title,
            color = Onyx.colors.textPrimary,
        )
        OutlinedTextField(
            value = state.globalSearchQuery,
            onValueChange = state::updateGlobalSearchQuery,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Onyx.space.md, vertical = Onyx.space.sm)
                .semantics { contentDescription = "Search the vault" },
            singleLine = true,
            label = { Text("Search the vault", style = Onyx.type.caption) },
            placeholder = {
                Text("Text, file:, path:, tag:, line:", style = Onyx.type.body)
            },
        )
        if (state.globalSearchBusy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.globalSearchWarnings.forEach { warning ->
            Text(
                text = warning,
                modifier = Modifier.padding(horizontal = Onyx.space.md, vertical = Onyx.space.xs),
                style = Onyx.type.caption,
                color = Onyx.colors.textSecondary,
            )
        }
        attachmentOpenError?.let { message ->
            Text(
                text = message,
                modifier = Modifier.padding(horizontal = Onyx.space.md, vertical = Onyx.space.xs),
                style = Onyx.type.caption,
                color = Onyx.colors.textSecondary,
            )
        }
        when {
            state.globalSearchError != null -> PaneMessage(state.globalSearchError.orEmpty())
            state.globalSearchQuery.isBlank() -> PaneMessage(
                "Search note titles, paths and Markdown text. Try file:, path:, tag: or line:."
            )
            state.globalSearchResults.isEmpty() && state.globalSearchBusy -> PaneMessage("Searching…")
            state.globalSearchResults.isEmpty() -> PaneMessage(
                "No matches for “${state.globalSearchQuery.trim()}”."
            )
            else -> LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
            ) {
                items(state.globalSearchResults, key = GlobalSearchHit::path) { result ->
                    GlobalSearchResultRow(result) {
                        if (result.type == "note") {
                            state.openGlobalSearchResult(result)
                        } else {
                            val vault = state.openedVault
                            scope.launch {
                                attachmentOpenError = null
                                val file = vault?.let {
                                    withContext(Dispatchers.IO) { resolveVaultMediaPath(it, result.path) }
                                }
                                if (state.openedVault != vault) return@launch
                                attachmentOpenError = when {
                                    file == null -> "This file is no longer available inside the vault."
                                    else -> hostServices.openExternally(file)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalSearchResultRow(result: GlobalSearchHit, onClick: () -> Unit) {
    val colors = Onyx.colors
    val interaction = remember(result.path) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) colors.hover else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = "${if (result.type == "note") "Open note" else "Open attachment"} ${result.title} at ${result.path}"
            }
            .padding(horizontal = Onyx.space.md, vertical = Onyx.space.sm),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xxs),
    ) {
        Text(
            text = result.title,
            style = Onyx.type.title,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = result.path,
            style = Onyx.type.caption,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        result.snippets.forEach { snippet ->
            Text(
                text = "${snippet.line}: ${snippet.text}",
                style = Onyx.type.caption,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}