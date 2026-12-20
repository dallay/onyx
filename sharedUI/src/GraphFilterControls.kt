package com.dallay.onyx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dallay.onyx.graphmodel.WholeVaultColorGroup
import com.dallay.onyx.graphmodel.WholeVaultFilters
import java.util.UUID

/** Shared filter controls for whole-vault and local graph pictures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GraphFilterControls(
    filters: WholeVaultFilters,
    queryErrors: Map<String, String> = emptyMap(),
    queryBusy: Boolean = false,
    scopeKey: Any?,
    searchDescription: String,
    groupDescription: String,
    onFiltersChanged: (WholeVaultFilters) -> Unit,
) {
    val colors = Onyx.colors
    val palette = remember(colors) { graphKindColors(colors) }
    var groupQuery by remember(scopeKey) { mutableStateOf("") }
    var groupColorIndex by remember(scopeKey) { mutableStateOf(0) }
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
    if (filters.colorGroups.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(Onyx.space.xs)) {
            filters.colorGroups.forEach { group ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Onyx.space.sm),
                ) {
                    Checkbox(
                        checked = group.visible,
                        onCheckedChange = { visible ->
                            onFiltersChanged(
                                filters.copy(
                                    colorGroups = filters.colorGroups.map { current ->
                                        if (current.id == group.id) current.copy(visible = visible) else current
                                    },
                                ),
                            )
                        },
                        modifier = Modifier.semantics { contentDescription = "Show group ${group.query}" },
                    )
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(graphFilterGroupColor(group.color, palette)),
                    )
                    Text(
                        text = group.query,
                        modifier = Modifier.weight(1f),
                        style = Onyx.type.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                    OnyxSecondaryButton(
                        label = "Remove group",
                        onClick = {
                            onFiltersChanged(
                                filters.copy(colorGroups = filters.colorGroups.filterNot { it.id == group.id }),
                            )
                        },
                    )
                }
                (queryErrors[group.query] ?: queryErrors[group.query.trim()])?.let { error ->
                    Text(text = error, style = Onyx.type.caption, color = colors.dangerText)
                }
            }
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Onyx.space.md),
        verticalArrangement = Arrangement.spacedBy(Onyx.space.xs),
    ) {
        GraphFilterTextField(
            value = groupQuery,
            accessibleName = groupDescription,
            placeholder = "Group query (path:, tag:, line:, /regex/)",
            width = 220.dp,
            onValueChange = { groupQuery = it },
        )
        palette.forEachIndexed { index, color ->
            val selected = index == groupColorIndex
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(color)
                    .clickable { groupColorIndex = index }
                    .semantics {
                        contentDescription = "Use color ${index + 1} for new group"
                        this.selected = selected
                    },
            )
        }
        OnyxSecondaryButton(
            label = "Add color group",
            onClick = {
                val query = groupQuery.trim()
                if (query.isNotEmpty()) {
                    onFiltersChanged(
                        filters.copy(
                            colorGroups = filters.colorGroups + WholeVaultColorGroup(
                                id = UUID.randomUUID().toString(),
                                query = query,
                                color = "palette-$groupColorIndex",
                            ),
                        ),
                    )
                    groupQuery = ""
                }
            },
            enabled = groupQuery.isNotBlank() && !queryBusy,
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

internal fun graphFilterGroupColor(color: String, palette: List<Color>): Color {
    if (palette.isEmpty()) return Color.Unspecified
    val selectedIndex = color.removePrefix("palette-").toIntOrNull()
    val fallbackIndex = color.hashCode().ushr(1) % palette.size
    return palette.getOrNull(selectedIndex ?: fallbackIndex) ?: palette[fallbackIndex]
}