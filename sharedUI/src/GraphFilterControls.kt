package com.dallay.onyx

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.WholeVaultFilters

/** Shared filter controls for whole-vault and local graph pictures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GraphFilterControls(
    filters: WholeVaultFilters,
    queryErrors: Map<String, String> = emptyMap(),
    queryBusy: Boolean = false,
    searchDescription: String,
    onFiltersChanged: (WholeVaultFilters) -> Unit,
) {
    if (queryBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        GraphFilterTextField(
            value = filters.searchQuery,
            accessibleName = searchDescription,
            placeholder = "Search… (path:, tag:, line:, /regex/)",
            width = 240.dp,
            onValueChange = { query -> onFiltersChanged(filters.copy(searchQuery = query)) },
        )
        GraphFilterToggle("Attachments", filters.showAttachments) { checked ->
            onFiltersChanged(filters.copy(showAttachments = checked))
        }
        GraphFilterToggle("Tags", filters.showTags) { checked ->
            onFiltersChanged(filters.copy(showTags = checked))
        }
        GraphFilterToggle("Orphans", filters.showOrphans) { checked ->
            onFiltersChanged(filters.copy(showOrphans = checked))
        }
        GraphFilterToggle("Unresolved", filters.showUnresolved) { checked ->
            onFiltersChanged(filters.copy(showUnresolved = checked))
        }
        OnyxSecondaryButton(
            label = "Clear filters",
            onClick = { onFiltersChanged(WholeVaultFilters()) },
            enabled = filters != WholeVaultFilters(),
        )
    }
    (queryErrors[filters.searchQuery] ?: queryErrors[filters.searchQuery.trim()])?.let { error ->
        Text(
            text = error,
            modifier = Modifier.fillMaxWidth(),
            style = Onyx.type.caption,
            color = Onyx.colors.dangerText,
        )
    }
}

@Composable
private fun GraphFilterToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = "Show $label" },
        )
        Text(text = label, style = Onyx.type.caption, color = Onyx.colors.textSecondary)
    }
}

@Composable
private fun GraphFilterTextField(
    value: String,
    accessibleName: String,
    placeholder: String,
    width: Dp,
    onValueChange: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .width(width)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibleName
                editableText = AnnotatedString(value)
                setText { text ->
                    onValueChange(text.text)
                    true
                }
            },
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Onyx.colors.borderStrong, RoundedCornerShape(Onyx.radius.chip))
                .clip(RoundedCornerShape(Onyx.radius.chip))
                .padding(horizontal = Onyx.space.sm, vertical = Onyx.space.sm),
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Onyx.colors.textPrimary),
            cursorBrush = SolidColor(Onyx.colors.accent),
            singleLine = true,
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            modifier = Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodyMedium,
                            color = Onyx.colors.textTertiary,
                        )
                    }
                    inner()
                }
            },
        )
    }
}