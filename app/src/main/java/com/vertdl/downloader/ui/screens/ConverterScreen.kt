package com.vertdl.downloader.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.db.DownloadTaskEntity
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.DownloadStatus
import com.vertdl.downloader.engine.StandaloneConversionState
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.ui.ConverterScreenState
import com.vertdl.downloader.ui.theme.LocalVertDlColors
import com.vertdl.downloader.util.MediaStoreHelper
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConverterScreen(
    converterState: ConverterScreenState,
    conversionProgress: StandaloneConversionState,
    downloadedTasks: List<DownloadTaskEntity>,
    onPickUri: (Uri) -> Unit,
    onPickExistingFile: (path: String, name: String, sourceUri: Uri?) -> Unit,
    onFormatChange: (AudioFormat) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onDeleteOriginalChange: (Boolean) -> Unit,
    onStartConversion: () -> Unit,
    onDeleteConfirmationResult: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val vertColors = LocalVertDlColors.current
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onPickUri(uri)
        }
    }
    val deleteConfirmLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        onDeleteConfirmationResult(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(conversionProgress.pendingDeleteIntentSender) {
        val sender = conversionProgress.pendingDeleteIntentSender ?: return@LaunchedEffect
        runCatching {
            deleteConfirmLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure {
            onDeleteConfirmationResult(false)
        }
    }

    val downloadedVideos = downloadedTasks.filter { task ->
        task.status == DownloadStatus.COMPLETED &&
            LinkResolver.isLikelyVideoFile(task.fileName, task.mimeType) &&
            ((task.outputFilePath.isNotBlank() && File(task.outputFilePath).exists()) ||
                MediaStoreHelper.parseExportedUris(task.exportedUrisJson).isNotEmpty())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Calm Header
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = "Audio Converter",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Turn videos into audio, no internet needed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(color = vertColors.cardBorder, thickness = 1.dp)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Source Picker Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, vertColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Choose a file",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("video/*", "audio/*")) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Browse files")
                    }

                    if (downloadedVideos.isNotEmpty()) {
                        Text(
                            text = "Recent videos",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.selectableGroup()) {
                            downloadedVideos.take(6).forEach { task ->
                                val hasDirectPath = task.outputFilePath.isNotBlank() && File(task.outputFilePath).exists()
                                val firstUri = MediaStoreHelper.parseExportedUris(task.exportedUrisJson).firstOrNull()
                                RecentVideoRow(
                                    fileName = task.fileName,
                                    sizeBytes = maxOf(task.downloadedBytes, task.totalBytes),
                                    selected = (hasDirectPath && converterState.selectedFilePath == task.outputFilePath) ||
                                        converterState.selectedFileName == task.fileName,
                                    onClick = {
                                        val parsedUri = firstUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                                        if (hasDirectPath) {
                                            onPickExistingFile(task.outputFilePath, task.fileName, parsedUri)
                                        } else if (parsedUri != null) {
                                            onPickUri(parsedUri)
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (converterState.isProbing) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = "Reading file…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (converterState.selectedFileName != null) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AudioFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = converterState.selectedFileName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                converterState.probeInfo?.let { info ->
                                    val durSec = info.durationMs / 1000L
                                    Text(
                                        text = "${durSec / 60}m ${durSec % 60}s • video: ${info.videoCodec ?: "none"} • audio: ${info.audioCodec ?: "none"} (${info.audioSampleRate ?: 0} Hz)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Format & Bitrate Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, vertColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Save as",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AudioFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = converterState.format == fmt,
                                onClick = { onFormatChange(fmt) },
                                label = { Text(fmt.name) }
                            )
                        }
                    }

                    if (converterState.format.supportsBitrate) {
                        Text("Quality (kbps)", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(96, 128, 192, 256, 320).forEach { kbps ->
                                FilterChip(
                                    selected = converterState.bitrateKbps == kbps,
                                    onClick = { onBitrateChange(kbps) },
                                    label = { Text("$kbps") }
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = vertColors.cardBorder, thickness = 1.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Delete source file after conversion",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = converterState.deleteOriginal,
                            onCheckedChange = onDeleteOriginalChange
                        )
                    }

                    Button(
                        onClick = onStartConversion,
                        enabled = converterState.selectedFilePath != null && !conversionProgress.isRunning,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (conversionProgress.isRunning) "Converting..." else "Convert to Audio")
                    }
                }
            }

            // Progress / Result Card
            if (conversionProgress.isRunning || conversionProgress.outputFilePath != null || conversionProgress.error != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, vertColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (conversionProgress.isRunning) {
                            LinearProgressIndicator(
                                progress = { conversionProgress.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                        }
                        Text(
                            text = conversionProgress.error ?: conversionProgress.statusText,
                            color = when {
                                conversionProgress.error != null -> MaterialTheme.colorScheme.error
                                conversionProgress.outputFilePath != null -> vertColors.success
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                        conversionProgress.outputFilePath?.let { outPath ->
                            val isContentUri = outPath.startsWith("content://", ignoreCase = true)
                            val outFile = if (isContentUri) null else File(outPath)
                            if (isContentUri || (outFile != null && outFile.exists())) {
                                OutlinedButton(
                                    onClick = {
                                        val mime = outFile?.name?.let { LinkResolver.guessMimeFromFileName(it) }
                                            ?: converterState.format.mimeType
                                        MediaStoreHelper.openPathOrUri(context, outPath, mime)
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Play Converted Audio")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun RecentVideoRow(
    fileName: String,
    sizeBytes: Long,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.VideoFile,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = fileName,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (sizeBytes > 0L) {
            Text(
                text = MediaStoreHelper.formatBytes(sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
