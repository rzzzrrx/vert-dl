package com.vertdl.downloader.ui.components

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.ProxyType
import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.data.model.StreamQualityOption
import com.vertdl.downloader.data.model.TaskProxyMode
import com.vertdl.downloader.engine.protocol.YtDlpEngine
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.ui.AddDialogState
import com.vertdl.downloader.util.BatchUrlParser
import com.vertdl.downloader.util.MediaStoreHelper

/**
 * Bottom sheet for adding downloads. Shows only the link, quality and Start;
 * every other option is folded under Advanced.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDownloadDialog(
    state: AddDialogState,
    onDismiss: () -> Unit,
    onBatchModeChange: (Boolean) -> Unit = {},
    onBatchTextChange: (String) -> Unit = {},
    onToggleBatchItem: (String) -> Unit = {},
    onPasteFromClipboard: (String?) -> Unit = {},
    onUrlChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onProbe: () -> Unit,
    onThreadsChange: (Int) -> Unit,
    onAutoConvertChange: (Boolean) -> Unit,
    onFormatChange: (AudioFormat) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onDeleteOriginalChange: (Boolean) -> Unit,
    onQualityChange: (StreamQualityOption) -> Unit = {},
    onSubtitlesChange: (Boolean) -> Unit = {},
    onPlaylistChange: (Boolean) -> Unit = {},
    onLiveDurationChange: (String) -> Unit = {},
    onExpectedHashChange: (String) -> Unit = {},
    onHashAlgorithmChange: (String) -> Unit = {},
    onProxyModeChange: (TaskProxyMode) -> Unit = {},
    onCustomProxyTypeChange: (ProxyType) -> Unit = {},
    onCustomProxyHostChange: (String) -> Unit = {},
    onCustomProxyPortChange: (String) -> Unit = {},
    onCustomProxyUsernameChange: (String) -> Unit = {},
    onCustomProxyPasswordChange: (String) -> Unit = {},
    onAutoDetectProxy: () -> Unit = {},
    onFolderChange: (String?) -> Unit = {},
    onStartNow: () -> Unit,
    onQueuePaused: () -> Unit
) {
    if (!state.isVisible) return

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        AddDownloadContent(
            state = state,
            onBatchModeChange = onBatchModeChange,
            onBatchTextChange = onBatchTextChange,
            onToggleBatchItem = onToggleBatchItem,
            onPasteFromClipboard = onPasteFromClipboard,
            onUrlChange = onUrlChange,
            onPasswordChange = onPasswordChange,
            onFileNameChange = onFileNameChange,
            onProbe = onProbe,
            onThreadsChange = onThreadsChange,
            onAutoConvertChange = onAutoConvertChange,
            onFormatChange = onFormatChange,
            onBitrateChange = onBitrateChange,
            onDeleteOriginalChange = onDeleteOriginalChange,
            onQualityChange = onQualityChange,
            onSubtitlesChange = onSubtitlesChange,
            onPlaylistChange = onPlaylistChange,
            onLiveDurationChange = onLiveDurationChange,
            onExpectedHashChange = onExpectedHashChange,
            onHashAlgorithmChange = onHashAlgorithmChange,
            onProxyModeChange = onProxyModeChange,
            onCustomProxyTypeChange = onCustomProxyTypeChange,
            onCustomProxyHostChange = onCustomProxyHostChange,
            onCustomProxyPortChange = onCustomProxyPortChange,
            onCustomProxyUsernameChange = onCustomProxyUsernameChange,
            onCustomProxyPasswordChange = onCustomProxyPasswordChange,
            onAutoDetectProxy = onAutoDetectProxy,
            onFolderChange = onFolderChange,
            onStartNow = onStartNow,
            onQueuePaused = onQueuePaused
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddDownloadContent(
    state: AddDialogState,
    onBatchModeChange: (Boolean) -> Unit = {},
    onBatchTextChange: (String) -> Unit = {},
    onToggleBatchItem: (String) -> Unit = {},
    onPasteFromClipboard: (String?) -> Unit = {},
    onUrlChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onProbe: () -> Unit,
    onThreadsChange: (Int) -> Unit,
    onAutoConvertChange: (Boolean) -> Unit,
    onFormatChange: (AudioFormat) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onDeleteOriginalChange: (Boolean) -> Unit,
    onQualityChange: (StreamQualityOption) -> Unit = {},
    onSubtitlesChange: (Boolean) -> Unit = {},
    onPlaylistChange: (Boolean) -> Unit = {},
    onLiveDurationChange: (String) -> Unit = {},
    onExpectedHashChange: (String) -> Unit = {},
    onHashAlgorithmChange: (String) -> Unit = {},
    onProxyModeChange: (TaskProxyMode) -> Unit = {},
    onCustomProxyTypeChange: (ProxyType) -> Unit = {},
    onCustomProxyHostChange: (String) -> Unit = {},
    onCustomProxyPortChange: (String) -> Unit = {},
    onCustomProxyUsernameChange: (String) -> Unit = {},
    onCustomProxyPasswordChange: (String) -> Unit = {},
    onAutoDetectProxy: () -> Unit = {},
    onFolderChange: (String?) -> Unit = {},
    onStartNow: () -> Unit,
    onQueuePaused: () -> Unit,
    initiallyShowAdvanced: Boolean = false
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onFolderChange(uri.toString())
        }
    }

    val clipboardManager = LocalClipboardManager.current
    var showAdvanced by rememberSaveable { mutableStateOf(initiallyShowAdvanced) }
    val selectedBatchCount = state.selectedBatchUrls.size
    val canSubmit = if (state.isBatchMode) selectedBatchCount > 0 else state.url.isNotBlank()
    val firstItem = state.resolvedItems.firstOrNull()
    val isVideoSite = !state.isBatchMode &&
        (LinkResolver.isYtDlpUrl(state.url) || firstItem?.sourceType == SourceType.YTDLP)

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.isBatchMode) "Add several links" else "Add download",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { onBatchModeChange(!state.isBatchMode) }) {
                    Text(if (state.isBatchMode) "Just one" else "Add several")
                }
            }

            if (state.isBatchMode) {
                OutlinedTextField(
                    value = state.batchUrlsText,
                    onValueChange = onBatchTextChange,
                    label = { Text("Links, one per line") },
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "$selectedBatchCount of ${state.parsedBatchItems.size} links selected",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                state.parsedBatchItems.forEach { item ->
                    val isSelected = item.url !in state.excludedBatchUrls
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleBatchItem(item.url) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggleBatchItem(item.url) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.suggestedFileName,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    value = state.url,
                    onValueChange = { rawInput ->
                        onUrlChange(BatchUrlParser.extractShareUrlOrKeep(rawInput))
                    },
                    label = { Text("Link") },
                    maxLines = 3,
                    trailingIcon = {
                        IconButton(onClick = { onPasteFromClipboard(clipboardManager.getText()?.text) }) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste copied link")
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                LinkStatus(state = state, isVideoSite = isVideoSite, onProbe = onProbe)

                if (state.url.contains("gofile.io", ignoreCase = true)) {
                    OutlinedTextField(
                        value = state.password,
                        onValueChange = onPasswordChange,
                        label = { Text("Password (if the link needs one)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val qualities = if (isVideoSite) {
                    YtDlpEngine.defaultQualityPresets()
                } else {
                    firstItem?.availableQualities.orEmpty()
                }
                if (qualities.isNotEmpty()) {
                    Column {
                        Text("Quality", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            qualities.forEach { q ->
                                FilterChip(
                                    selected = (state.selectedQuality?.id ?: qualities.first().id) == q.id,
                                    onClick = { onQualityChange(q) },
                                    label = { Text(q.label) }
                                )
                            }
                        }
                    }
                }
            }

            AdvancedToggle(
                expanded = showAdvanced,
                summary = advancedSummary(state),
                onToggle = { showAdvanced = !showAdvanced }
            )

            if (showAdvanced) {
                if (!state.isBatchMode) {
                    OutlinedTextField(
                        value = state.editableFileName,
                        onValueChange = onFileNameChange,
                        label = { Text("File name") },
                        placeholder = { Text("Automatic") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val folderLabel = MediaStoreHelper.formatFolderUriForDisplay(state.customFolderUri)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Save to",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = folderLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (state.customFolderUri != null) {
                                TextButton(onClick = { onFolderChange(null) }) {
                                    Text("Reset")
                                }
                            }
                            OutlinedButton(onClick = { folderPickerLauncher.launch(null) }) {
                                Text("Change")
                            }
                        }
                    }

                    if (isVideoSite) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Download subtitles", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = state.downloadSubtitles, onCheckedChange = onSubtitlesChange)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Download the whole playlist", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = state.downloadPlaylist, onCheckedChange = onPlaylistChange)
                        }
                    }

                    val isHls = state.url.substringBefore('?').lowercase().endsWith(".m3u8") ||
                        state.resolvedItems.firstOrNull()?.isLiveStream == true
                    if (isHls) {
                        OutlinedTextField(
                            value = state.liveDurationLimitMinutes,
                            onValueChange = onLiveDurationChange,
                            label = { Text("Stop live recording after (minutes)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Convert video to audio",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Makes an audio copy when the download finishes",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.autoConvert,
                        onCheckedChange = onAutoConvertChange
                    )
                }

                if (state.autoConvert) {
                    Text("Audio format", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        AudioFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = state.audioFormat == fmt,
                                onClick = { onFormatChange(fmt) },
                                label = { Text(fmt.name) }
                            )
                        }
                    }

                    if (state.audioFormat.supportsBitrate) {
                        Text("Audio quality", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(128, 192, 256, 320).forEach { kbps ->
                                FilterChip(
                                    selected = state.bitrateKbps == kbps,
                                    onClick = { onBitrateChange(kbps) },
                                    label = { Text("${kbps}k") }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Delete video after conversion",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(
                            checked = state.deleteVideoAfterConvert,
                            onCheckedChange = onDeleteOriginalChange
                        )
                    }
                }

                ConnectionsSetting(threads = state.threadCount, onThreadsChange = onThreadsChange)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Proxy", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        TaskProxyMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.proxyMode == mode,
                                onClick = { onProxyModeChange(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    if (state.proxyMode == TaskProxyMode.CUSTOM) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp)
                        ) {
                            listOf(ProxyType.SOCKS5, ProxyType.HTTP, ProxyType.HTTPS, ProxyType.AUTO).forEach { pType ->
                                FilterChip(
                                    selected = state.customProxyType == pType,
                                    onClick = { onCustomProxyTypeChange(pType) },
                                    label = { Text(pType.label) }
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onAutoDetectProxy,
                            enabled = !state.isDetectingProxy
                        ) {
                            if (state.isDetectingProxy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if (state.isDetectingProxy) "Detecting..." else "Auto-Detect Proxy")
                        }
                        if (!state.proxyAutoDetectNote.isNullOrBlank()) {
                            Text(
                                text = state.proxyAutoDetectNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (state.customProxyType != ProxyType.AUTO && state.customProxyType != ProxyType.NONE) {
                            OutlinedTextField(
                                value = state.customProxyHost,
                                onValueChange = onCustomProxyHostChange,
                                label = { Text("Proxy host or URI") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = state.customProxyPort,
                                onValueChange = onCustomProxyPortChange,
                                label = { Text("Port") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.customProxyUsername,
                                    onValueChange = onCustomProxyUsernameChange,
                                    label = { Text("User") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = state.customProxyPassword,
                                    onValueChange = onCustomProxyPasswordChange,
                                    label = { Text("Pass") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                if (!state.isBatchMode) {
                    OutlinedTextField(
                        value = state.expectedHash,
                        onValueChange = onExpectedHashChange,
                        label = { Text("Checksum to verify (MD5, SHA1 or SHA256)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (state.expectedHash.isNotBlank()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("AUTO", "MD5", "SHA1", "SHA256").forEach { alg ->
                                FilterChip(
                                    selected = state.hashAlgorithm == alg,
                                    onClick = { onHashAlgorithmChange(alg) },
                                    label = { Text(alg) }
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onQueuePaused,
                enabled = canSubmit,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
            ) {
                Text("Add paused")
            }
            Button(
                onClick = onStartNow,
                enabled = canSubmit,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
            ) {
                Text(if (state.isBatchMode && selectedBatchCount > 0) "Start $selectedBatchCount" else "Start")
            }
        }
    }
}

/** What we know about the pasted link: the site, the file and its size, or what went wrong. */
@Composable
private fun LinkStatus(state: AddDialogState, isVideoSite: Boolean, onProbe: () -> Unit) {
    val firstItem = state.resolvedItems.firstOrNull()
    when {
        state.url.isBlank() -> Text(
            text = "Works with YouTube, TikTok, Instagram, Facebook, Google Drive, Mega, GoFile, Pixeldrain and direct links.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        state.isProbing -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Checking link…", style = MaterialTheme.typography.bodySmall)
        }
        state.probeError != null -> Column {
            Text(
                text = state.probeError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            if (!isVideoSite) {
                TextButton(onClick = onProbe) { Text("Check again") }
            }
        }
        isVideoSite -> Text(
            text = "${LinkResolver.detectVideoPlatformLabel(state.url) ?: "Video"} link",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        firstItem != null -> {
            val bytes = state.selectedQuality?.estimatedSizeBytes?.takeIf { it > 0L } ?: firstItem.totalBytes
            val size = if (bytes > 0L) MediaStoreHelper.formatBytes(bytes) else "Size unknown"
            Text(
                text = if (state.resolvedItems.size > 1) {
                    "${state.resolvedItems.size} files found, all will be added"
                } else {
                    "${firstItem.fileName} • $size"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        else -> TextButton(onClick = onProbe) { Text("Check file name and size") }
    }
}

@Composable
private fun AdvancedToggle(expanded: Boolean, summary: String, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = if (expanded) "Hide" else "Show", onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Advanced", style = MaterialTheme.typography.labelLarge)
            if (!expanded) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(
            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Folded options still apply, so name the ones that change what the user gets. */
internal fun advancedSummary(state: AddDialogState): String = buildList {
    val customName = state.editableFileName.trim()
    if (!state.isBatchMode && customName.isNotEmpty() && customName != state.resolvedItems.firstOrNull()?.fileName) {
        add("Named $customName")
    }
    if (state.autoConvert) {
        add("Converts to ${state.audioFormat.name}" + if (state.deleteVideoAfterConvert) ", deletes video" else "")
    }
    if (!state.customFolderUri.isNullOrBlank()) {
        add("Saves to ${MediaStoreHelper.formatFolderUriForDisplay(state.customFolderUri)}")
    }
    if (!state.isBatchMode && state.downloadPlaylist) add("Whole playlist")
    if (!state.isBatchMode && state.downloadSubtitles) add("Subtitles")
    if (state.proxyMode != TaskProxyMode.USE_GLOBAL) add("Proxy: ${state.proxyMode.label}")
    if (!state.isBatchMode && state.expectedHash.isNotBlank()) add("Checksum")
    if (state.threadCount > 0) add("${state.threadCount} connections")
}.joinToString(" • ").ifEmpty { "Name, folder, audio, proxy" }
