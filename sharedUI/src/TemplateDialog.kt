package com.dallay.onyx

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The selector for Markdown templates and the configuration form it opens. */
@Composable
internal fun TemplatesDialog(state: OnyxDesktopState) {
    val colors = Onyx.colors
    val settingsOpen = state.templateSettingsOpen
    AlertDialog(
        onDismissRequest = {
            if (!state.templateSaving) {
                if (settingsOpen) state.closeTemplateSettings() else state.closeTemplateSelector()
            }
        },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Text(
                if (settingsOpen) "Template settings" else "Insert template",
                style = Onyx.type.title,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (settingsOpen) {
                    TemplateSettingsFields(state)
                } else {
                    when {
                        state.templateBusy -> Row(
                            horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Loading templates…", style = Onyx.type.caption)
                        }

                        state.templatePaths.isEmpty() && state.templateError == null -> Text(
                            "No Markdown templates found in ${state.templatesConfig.folder}.",
                            style = Onyx.type.body,
                            color = colors.textSecondary,
                        )

                        state.templatePaths.isNotEmpty() -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(state.templatePaths, key = { it }) { path ->
                                TextButton(
                                    onClick = { state.insertTemplate(path) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !state.templateBusy,
                                ) {
                                    Text(
                                        path,
                                        modifier = Modifier.fillMaxWidth(),
                                        style = Onyx.type.body,
                                        color = colors.textPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
                state.templateError?.let { message ->
                    Spacer(Modifier.height(Onyx.space.md))
                    Text(message, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        },
        confirmButton = {
            if (settingsOpen) {
                OnyxPrimaryButton(
                    label = if (state.templateSaving) "Saving…" else "Save settings",
                    onClick = state::saveTemplatesConfig,
                    enabled = !state.templateSaving,
                )
            } else {
                OnyxPrimaryButton(
                    label = "Settings",
                    onClick = state::openTemplateSettings,
                    enabled = !state.templateBusy,
                )
            }
        },
        dismissButton = {
            OnyxSecondaryButton(
                label = if (settingsOpen) "Back" else "Close",
                onClick = if (settingsOpen) state::closeTemplateSettings else state::closeTemplateSelector,
                enabled = !state.templateSaving,
            )
        },
    )
}

@Composable
private fun TemplateSettingsFields(state: OnyxDesktopState) {
    val config = state.templatesConfig
    OutlinedTextField(
        value = config.folder,
        onValueChange = { state.updateTemplatesConfig(config.copy(folder = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Template folder") },
        singleLine = true,
    )
    Spacer(Modifier.height(Onyx.space.sm))
    OutlinedTextField(
        value = config.dateFormat,
        onValueChange = { state.updateTemplatesConfig(config.copy(dateFormat = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Date format") },
        singleLine = true,
    )
    Spacer(Modifier.height(Onyx.space.sm))
    OutlinedTextField(
        value = config.timeFormat,
        onValueChange = { state.updateTemplatesConfig(config.copy(timeFormat = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Time format") },
        singleLine = true,
    )
    Text(
        "Use Moment-style tokens; put literal text in [brackets].",
        modifier = Modifier.padding(top = Onyx.space.sm),
        style = Onyx.type.caption,
        color = Onyx.colors.textSecondary,
    )
}