package com.vertdl.downloader.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.CombineAudioMode
import com.vertdl.downloader.engine.StandaloneConversionState
import com.vertdl.downloader.ui.CombineAudioScreenState
import com.vertdl.downloader.ui.CombineAudioSlot
import com.vertdl.downloader.ui.components.AudioFormatPicker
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

@Composable
fun CombineAudioScreen(
    state: CombineAudioScreenState,
    export: StandaloneConversionState,
    onToolChange: (ConverterTool) -> Unit,
    onPick: (isFirst: Boolean, uri: Uri) -> Unit,
    onSwap: () -> Unit,
    onModeChange: (CombineAudioMode) -> Unit,
    onVolumeChange: (isFirst: Boolean, percent: Int) -> Unit,
    onFormatChange: (AudioFormat) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onCombine: () -> Unit,
    onCancel: () -> Unit,
    onFinish: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        ConverterHeader(
            title = "Combine Audio",
            subtitle = "Turn two audio files into one, in any mix of formats",
            selectedTool = ConverterTool.COMBINE_AUDIO,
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
                export.isRunning -> ToolProgressCard("Combining", export, onCancel)
                outputPath != null -> ToolDoneCard(
                    outputPath = outputPath,
                    statusText = export.statusText,
                    folder = MediaStoreHelper.CONVERTED_RELATIVE_PATH,
                    mimeType = state.format.mimeType,
                    againLabel = "Combine other files",
                    onFinish = onFinish
                )
                else -> {
                    FilesCard(state, onPick, onSwap)
                    SoundCard(state, onModeChange, onVolumeChange)
                    SaveCard(state, export, onFormatChange, onBitrateChange, onCombine)
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun FilesCard(
    state: CombineAudioScreenState,
    onPick: (isFirst: Boolean, uri: Uri) -> Unit,
    onSwap: () -> Unit
) {
    ToolCard(title = "Choose files") {
        AudioSlot("first", state.first) { onPick(true, it) }
        AudioSlot("second", state.second) { onPick(false, it) }
        if (state.canCombine) {
            TextButton(onClick = onSwap, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Swap order")
            }
        }
    }
}

@Composable
private fun AudioSlot(position: String, slot: CombineAudioSlot, onPick: (Uri) -> Unit) {
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPick(uri)
    }
    PickButton(
        text = if (slot.media == null) "Choose $position audio" else "Change $position audio",
        enabled = !slot.isReading,
        // Some file managers list .opus and .ogg files as application/ogg
        onClick = { picker.launch(arrayOf("audio/*", "application/ogg")) }
    )
    if (slot.isReading) ReadingRow()
    slot.error?.let { ErrorText(it) }
    slot.media?.let { media ->
        PickedFile(
            media = media,
            icon = Icons.Default.AudioFile,
            details = listOfNotNull(
                formatDuration(media.probe.durationMs),
                media.probe.audioCodec?.uppercase(),
                media.probe.audioSampleRate?.let { "$it Hz" }
            ).joinToString(" • ")
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoundCard(
    state: CombineAudioScreenState,
    onModeChange: (CombineAudioMode) -> Unit,
    onVolumeChange: (isFirst: Boolean, percent: Int) -> Unit
) {
    ToolCard(title = "How to combine") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CombineAudioMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.mode == mode,
                    onClick = { onModeChange(mode) },
                    label = { Text(mode.label) }
                )
            }
        }
        Text(
            text = when (state.mode) {
                CombineAudioMode.JOIN -> "Plays the first file, then the second"
                CombineAudioMode.MIX -> "Plays both files together, like a voice over music"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        VolumeSlider("First audio volume", state.first.volumePercent) { onVolumeChange(true, it) }
        VolumeSlider("Second audio volume", state.second.volumePercent) { onVolumeChange(false, it) }
    }
}

@Composable
private fun SaveCard(
    state: CombineAudioScreenState,
    export: StandaloneConversionState,
    onFormatChange: (AudioFormat) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onCombine: () -> Unit
) {
    ToolCard(title = "Save as") {
        AudioFormatPicker(
            format = state.format,
            bitrateKbps = state.bitrateKbps,
            onFormatChange = onFormatChange,
            onBitrateChange = onBitrateChange
        )
        Text(
            text = if (state.format.supportsBitrate) {
                "Smaller file. Pick 320 for the best quality, or FLAC to lose nothing"
            } else {
                "Keeps the full quality of both files. Larger file"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = onCombine,
            enabled = state.canCombine,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(Icons.Default.Transform, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Combine")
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
}
