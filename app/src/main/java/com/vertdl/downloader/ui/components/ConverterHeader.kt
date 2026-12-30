package com.vertdl.downloader.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.ui.theme.LocalVertDlColors

enum class ConverterTool(val label: String) {
    VIDEO_TO_AUDIO("Video to audio"),
    ADD_AUDIO("Add audio"),
    COMBINE_AUDIO("Combine audio")
}

/** Title of a tool in the Converter tab, with the switch between the tools. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConverterHeader(
    title: String,
    subtitle: String,
    selectedTool: ConverterTool,
    onToolChange: (ConverterTool) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConverterTool.entries.forEach { tool ->
                        FilterChip(
                            selected = tool == selectedTool,
                            onClick = { onToolChange(tool) },
                            label = { Text(tool.label) }
                        )
                    }
                }
            }
            HorizontalDivider(color = LocalVertDlColors.current.cardBorder, thickness = 1.dp)
        }
    }
}
