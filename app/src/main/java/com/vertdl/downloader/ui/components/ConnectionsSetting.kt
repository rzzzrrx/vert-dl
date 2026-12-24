package com.vertdl.downloader.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import kotlin.math.roundToInt

private const val DEFAULT_MANUAL_CONNECTIONS = 8

/**
 * Connections per file. The slider only appears once the user turns automatic off,
 * so it never suggests a number that isn't in use. Zero means automatic.
 */
@Composable
fun ConnectionsSetting(
    threads: Int,
    onThreadsChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isAutomatic = threads <= 0
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = isAutomatic, role = Role.Switch) { automatic ->
                    onThreadsChange(if (automatic) 0 else DEFAULT_MANUAL_CONNECTIONS)
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Automatic connections",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (isAutomatic) "Adjusts to the server's speed" else "$threads per file",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = isAutomatic, onCheckedChange = null)
        }
        if (!isAutomatic) {
            Slider(
                value = threads.toFloat(),
                onValueChange = { onThreadsChange(it.roundToInt().coerceIn(1, 16)) },
                valueRange = 1f..16f,
                steps = 14
            )
        }
    }
}
