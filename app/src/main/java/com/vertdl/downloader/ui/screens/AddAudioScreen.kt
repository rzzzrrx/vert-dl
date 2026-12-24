package com.vertdl.downloader.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.MediaProbeInfo
import com.vertdl.downloader.engine.StandaloneConversionState
import com.vertdl.downloader.ui.AddAudioMedia
import com.vertdl.downloader.ui.AddAudioScreenState
import com.vertdl.downloader.ui.components.ConverterHeader
import com.vertdl.downloader.ui.components.ConverterTool
import com.vertdl.downloader.ui.theme.LocalVertDlColors
import com.vertdl.downloader.util.MediaStoreHelper
import kotlin.math.roundToInt

private const val EXPORT_MIME_TYPE = "video/mp4"
private const val VOLUME_STEP = 5

@Composable
fun AddAudioScreen(
    state: AddAudioScreenState,
    export: StandaloneConversionState,
    onToolChange: (ConverterTool) -> Unit,
    onPickVideo: (Uri) -> Unit,
    onPickAudio: (Uri) -> Unit,
    onModeChange: (AddAudioMode) -> Unit,
    onOriginalVolumeChange: (Int) -> Unit,
    onNewVolumeChange: (Int) -> Unit,
    onOffsetChange: (String) -> Unit,
    onDeleteOriginalChange: (Boolean) -> Unit,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    onFinish: () -> Unit,
    onDeleteConfirmationResult: (Boolean) -> Unit
) {
    val deleteConfirmLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        onDeleteConfirmationResult(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(export.pendingDeleteIntentSender) {
        val sender = export.pendingDeleteIntentSender ?: return@LaunchedEffect
        runCatching {
            deleteConfirmLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure {
            onDeleteConfirmationResult(false)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        ConverterHeader(
            title = "Add Audio",
            subtitle = "Put music or a voice-over on a video, without quality loss",
            selectedTool = ConverterTool.ADD_AUDIO,
            onToolChange = onToolChange
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val outputPath = export.outputFilePath
            when {
                export.isRunning -> ProgressCard(export, onCancel)
                outputPath != null -> DoneCard(outputPath, export.statusText, onFinish)
                else -> {
                    FilesCard(state, onPickVideo, onPickAudio)
                    SoundCard(state, onModeChange, onOriginalVolumeChange, onNewVolumeChange, onOffsetChange)
                    ExportCard(state, export, onDeleteOriginalChange, onExport)
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun FilesCard(
    state: AddAudioScreenState,
    onPickVideo: (Uri) -> Unit,
    onPickAudio: (Uri) -> Unit
) {
    val context = LocalContext.current
    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            // Write access is needed later if the user wants the original deleted
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onPickVideo(uri)
        }
    }
    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickAudio(uri)
    }

    ToolCard(title = "Choose files") {
        PickButton(
            text = if (state.video == null) "Choose video" else "Change video",
            enabled = !state.isReadingVideo,
            onClick = { videoPicker.launch(arrayOf("video/*")) }
        )
        if (state.isReadingVideo) ReadingRow()
        state.videoError?.let { ErrorText(it) }
        state.video?.let { video ->
            PickedFile(
                media = video,
                icon = Icons.Default.VideoFile,
                details = listOfNotNull(
                    formatDuration(video.probe.durationMs),
                    formatResolution(video.probe),
                    "no sound".takeIf { video.probe.audioCodec == null }
                ).joinToString(" • ")
            )
        }

        PickButton(
            text = if (state.audio == null) "Choose audio" else "Change audio",
            enabled = !state.isReadingAudio,
            onClick = { audioPicker.launch(arrayOf("audio/*")) }
        )
        if (state.isReadingAudio) ReadingRow()
        state.audioError?.let { ErrorText(it) }
        state.audio?.let { audio ->
            PickedFile(
                media = audio,
                icon = Icons.Default.AudioFile,
                details = formatDuration(audio.probe.durationMs)
            )
        }
    }
}

@Composable
private fun SoundCard(
    state: AddAudioScreenState,
    onModeChange: (AddAudioMode) -> Unit,
    onOriginalVolumeChange: (Int) -> Unit,
    onNewVolumeChange: (Int) -> Unit,
    onOffsetChange: (String) -> Unit
) {
    ToolCard(title = "Sound") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AddAudioMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.mode == mode,
                    enabled = mode != AddAudioMode.MIX || state.canMix,
                    onClick = { onModeChange(mode) },
                    label = { Text(mode.label) }
                )
            }
        }
        Text(
            text = when {
                !state.canMix -> "This video has no sound, so there is nothing to mix with"
                state.mode == AddAudioMode.MIX -> "Keeps the original sound and plays the new audio with it"
                else -> "Removes the original sound and uses only the new audio"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (state.mode == AddAudioMode.MIX) {
            VolumeSlider("Original volume", state.originalVolumePercent, onOriginalVolumeChange)
        }
        VolumeSlider("New audio volume", state.newVolumePercent, onNewVolumeChange)

        OutlinedTextField(
            value = state.offsetText,
            onValueChange = onOffsetChange,
            label = { Text("Start new audio after (seconds)") },
            singleLine = true,
            isError = state.offsetError != null,
            supportingText = state.offsetError?.let { error -> { Text(error) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ExportCard(
    state: AddAudioScreenState,
    export: StandaloneConversionState,
    onDeleteOriginalChange: (Boolean) -> Unit,
    onExport: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    val canChooseDelete = state.video != null
    val onDeleteToggle: () -> Unit = {
        if (state.deleteOriginal) {
            onDeleteOriginalChange(false)
        } else {
            confirmDelete = true
        }
    }

    ToolCard(title = "Save") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = canChooseDelete, onClick = onDeleteToggle)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(
                checked = state.deleteOriginal,
                enabled = canChooseDelete,
                onCheckedChange = { onDeleteToggle() }
            )
            Text(
                text = "Delete original video after export",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Button(
            onClick = onExport,
            enabled = state.canExport,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Export video")
        }

        val error = export.error
        if (error != null) {
            ErrorText(error)
        } else if (export.statusText.isNotBlank()) {
            Text(
                text = export.statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Delete original video?") },
            text = {
                Text(
                    text = "\"${state.video?.name.orEmpty()}\" will be deleted once the new video is saved and " +
                        "checked. If the export fails or is cancelled, the original stays.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDeleteOriginalChange(true)
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete after export")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Keep original")
                }
            }
        )
    }
}

@Composable
private fun ProgressCard(export: StandaloneConversionState, onCancel: () -> Unit) {
    var isCancelling by remember { mutableStateOf(false) }
    ToolCard(title = "Exporting") {
        export.inputFileName?.let { name ->
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        LinearProgressIndicator(
            progress = { export.progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
        )
        Text(
            text = if (isCancelling) "Cancelling..." else export.statusText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(
            onClick = {
                isCancelling = true
                onCancel()
            },
            enabled = !isCancelling,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Cancel")
        }
    }
}

@Composable
private fun DoneCard(outputPath: String, statusText: String, onFinish: () -> Unit) {
    val context = LocalContext.current
    ToolCard(title = "Done") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = LocalVertDlColors.current.success,
                modifier = Modifier.size(24.dp)
            )
            Column {
                Text(text = statusText, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (outputPath.startsWith("content://", ignoreCase = true)) {
                        "In ${MediaStoreHelper.DEFAULT_DOWNLOAD_RELATIVE_PATH}"
                    } else {
                        outputPath
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { MediaStoreHelper.openPathOrUri(context, outputPath, EXPORT_MIME_TYPE) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Open")
            }
            OutlinedButton(
                onClick = { MediaStoreHelper.sharePathOrUri(context, outputPath, EXPORT_MIME_TYPE) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share")
            }
        }
        TextButton(onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
            Text("Edit another video")
        }
    }
}

@Composable
private fun ToolCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalVertDlColors.current.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun PickButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}

@Composable
private fun PickedFile(media: AddAudioMedia, icon: ImageVector, details: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val thumbnail = media.thumbnail
            if (thumbnail != null) {
                Image(
                    bitmap = remember(thumbnail) { thumbnail.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 96.dp, height = 64.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = media.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = details,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun VolumeSlider(label: String, percent: Int, onChange: (Int) -> Unit) {
    Column {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = percent.toFloat(),
            onValueChange = { onChange((it / VOLUME_STEP).roundToInt() * VOLUME_STEP) },
            valueRange = 0f..200f
        )
    }
}

@Composable
private fun ReadingRow() {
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

@Composable
private fun ErrorText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error
    )
}

private fun formatDuration(durationMs: Long): String {
    val seconds = durationMs / 1000L
    return "${seconds / 60}m ${seconds % 60}s"
}

private fun formatResolution(probe: MediaProbeInfo): String? {
    val width = probe.videoWidth ?: return null
    val height = probe.videoHeight ?: return null
    return "$width × $height"
}
