package com.vertdl.downloader.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.MediaProbeInfo
import com.vertdl.downloader.engine.StandaloneConversionState
import com.vertdl.downloader.ui.AddAudioScreenState
import com.vertdl.downloader.ui.components.ConverterHeader
import com.vertdl.downloader.ui.components.ConverterTool
import com.vertdl.downloader.ui.components.ErrorText
import com.vertdl.downloader.ui.components.PickButton
import com.vertdl.downloader.ui.components.PickedFile
import com.vertdl.downloader.ui.components.ReadingRow
import com.vertdl.downloader.ui.components.ToolCard
import com.vertdl.downloader.ui.components.ToolDoneCard
import com.vertdl.downloader.ui.components.ToolProgressCard
import com.vertdl.downloader.ui.components.VolumeSlider
import com.vertdl.downloader.ui.components.formatDuration
import com.vertdl.downloader.util.MediaStoreHelper

private const val EXPORT_MIME_TYPE = "video/mp4"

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
                export.isRunning -> ToolProgressCard("Exporting", export, onCancel)
                outputPath != null -> ToolDoneCard(
                    outputPath = outputPath,
                    statusText = export.statusText,
                    folder = MediaStoreHelper.DEFAULT_DOWNLOAD_RELATIVE_PATH,
                    mimeType = EXPORT_MIME_TYPE,
                    againLabel = "Edit another video",
                    onFinish = onFinish
                )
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

private fun formatResolution(probe: MediaProbeInfo): String? {
    val width = probe.videoWidth ?: return null
    val height = probe.videoHeight ?: return null
    return "$width × $height"
}
