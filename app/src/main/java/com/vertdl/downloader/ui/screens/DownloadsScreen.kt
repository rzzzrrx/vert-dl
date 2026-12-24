package com.vertdl.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vertdl.downloader.data.db.DownloadTaskEntity
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.ChunkSegment
import com.vertdl.downloader.data.model.DownloadStatus
import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.ui.components.ChunkProgressBar
import com.vertdl.downloader.ui.theme.LocalVertDlColors
import com.vertdl.downloader.util.ClipboardDetectionResult
import com.vertdl.downloader.util.MediaStoreHelper
import java.io.File
import kotlinx.serialization.json.Json

private enum class QueueFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    COMPLETED("Done"),
    FAILED("Failed")
}

private val chunkJson = Json { ignoreUnknownKeys = true }

/**
 * Hides the add button while the user scrolls down, so it doesn't cover file names,
 * and brings it back when they scroll up or the list returns to the top.
 */
@Composable
fun rememberAddButtonVisible(listState: LazyListState): State<Boolean> {
    val visible = remember(listState) { mutableStateOf(true) }
    LaunchedEffect(listState) {
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.canScrollBackward
            )
        }.collect { (index, offset, canScrollBackward) ->
            if (!canScrollBackward) {
                visible.value = true
            } else if (listState.isScrollInProgress && (index != lastIndex || offset != lastOffset)) {
                visible.value = index < lastIndex || (index == lastIndex && offset < lastOffset)
            }
            lastIndex = index
            lastOffset = offset
        }
    }
    return visible
}

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTaskEntity>,
    listState: LazyListState = rememberLazyListState(),
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    clipboardDetection: ClipboardDetectionResult? = null,
    onAcceptClipboard: () -> Unit = {},
    onDismissClipboard: () -> Unit = {},
    onOpenBatchAdd: () -> Unit = {},
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onUpdateLink: (taskId: String, newUrl: String, headersText: String, password: String?) -> Unit,
    onDelete: (taskId: String, deleteFiles: Boolean) -> Unit,
    onClearFinished: () -> Unit,
    onConvertNow: (String, AudioFormat, Int, Boolean) -> Unit
) {
    val context = LocalContext.current
    val vertColors = LocalVertDlColors.current
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(QueueFilter.ALL) }
    var editingLinkTask by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var pendingDeleteTask by remember { mutableStateOf<DownloadTaskEntity?>(null) }

    val activeCount = remember(tasks) {
        tasks.count {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.RESOLVING ||
                it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.CONVERTING ||
                it.status == DownloadStatus.PAUSED
        }
    }
    val completedCount = remember(tasks) {
        tasks.count { it.status == DownloadStatus.COMPLETED }
    }
    val failedCount = remember(tasks) {
        tasks.count { it.status == DownloadStatus.FAILED || it.status == DownloadStatus.CANCELED }
    }
    val hasFinished = completedCount > 0 || failedCount > 0

    val filteredTasks = remember(tasks, searchQuery, selectedFilter) {
        tasks
            .filter { task ->
                when (selectedFilter) {
                    QueueFilter.ALL -> true
                    QueueFilter.ACTIVE -> task.status == DownloadStatus.DOWNLOADING ||
                        task.status == DownloadStatus.RESOLVING ||
                        task.status == DownloadStatus.QUEUED ||
                        task.status == DownloadStatus.CONVERTING ||
                        task.status == DownloadStatus.PAUSED
                    QueueFilter.COMPLETED -> task.status == DownloadStatus.COMPLETED
                    QueueFilter.FAILED -> task.status == DownloadStatus.FAILED || task.status == DownloadStatus.CANCELED
                }
            }
            .filter { task ->
                searchQuery.isBlank() || task.fileName.contains(searchQuery.trim(), ignoreCase = true)
            }
    }

    val totalSpeedBytes = remember(tasks) {
        tasks.filter { it.status == DownloadStatus.DOWNLOADING }.sumOf { it.speedBytesPerSec }
    }
    val downloadingNow = remember(tasks) {
        tasks.count {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.RESOLVING ||
                it.status == DownloadStatus.CONVERTING
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Calm Top App Bar (Stitch vert-dl header)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "vert-dl",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val telemetrySubtitle = when {
                                downloadingNow > 0 -> "$downloadingNow active • ${formatSpeedMb(totalSpeedBytes)} MB/s"
                                tasks.isNotEmpty() -> "${tasks.size} item${if (tasks.size == 1) "" else "s"} • idle"
                                else -> "Ready"
                            }
                            Text(
                                text = telemetrySubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (downloadingNow > 0) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        HeaderIconAction(
                            onClick = onToggleTheme,
                            contentDescription = if (isDarkTheme) "Switch to Day Mode" else "Switch to Night Mode",
                            icon = {
                                Icon(
                                    imageVector = if (isDarkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                                    contentDescription = if (isDarkTheme) "Day mode" else "Night mode",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        )
                        HeaderIconAction(
                            onClick = { MediaStoreHelper.openDefaultVertDlFolder(context) },
                            contentDescription = "Open vert-dl folder",
                            icon = {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = "Open vert-dl folder",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        )
                        HeaderIconAction(
                            onClick = onOpenBatchAdd,
                            contentDescription = "Batch add URLs",
                            icon = {
                                Icon(
                                    imageVector = Icons.Default.LibraryAdd,
                                    contentDescription = "Batch add URLs",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        )
                        HeaderIconAction(
                            onClick = {
                                showSearch = !showSearch
                                if (!showSearch) searchQuery = ""
                            },
                            contentDescription = "Search downloads",
                            icon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Search downloads",
                                    tint = if (showSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        )
                    }
                }
                HorizontalDivider(color = vertColors.cardBorder, thickness = 1.dp)
            }
        }

        // Collapsible Search Bar
        AnimatedVisibility(visible = showSearch) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, vertColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { innerTextField ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "Filter by filename...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                innerTextField()
                            }
                        )
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear search",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { searchQuery = "" }
                            )
                        }
                    }
                }
            }
        }

        // Filter Pill Row + Clear Done
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    QueueFilter.ALL to tasks.size,
                    QueueFilter.ACTIVE to activeCount,
                    QueueFilter.COMPLETED to completedCount,
                    QueueFilter.FAILED to failedCount
                ).forEach { (filter, count) ->
                    val isSelected = selectedFilter == filter
                    Surface(
                        onClick = { selectedFilter = filter },
                        shape = CircleShape,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.background
                        },
                        border = if (isSelected) null else BorderStroke(1.dp, vertColors.cardBorder)
                    ) {
                        Text(
                            text = "${filter.label} ($count)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            if (hasFinished) {
                TextButton(
                    onClick = onClearFinished,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Clear done",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(bottom = 96.dp)
        ) {
            // Clipboard detection banner
            if (clipboardDetection != null) {
                item(key = "clipboard_banner") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Link detected in clipboard",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = clipboardDetection.primaryUrl,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = onAcceptClipboard) {
                                Text("Add", color = MaterialTheme.colorScheme.primary)
                            }
                            IconButton(onClick = onDismissClipboard, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (filteredTasks.isEmpty()) {
                item(key = "empty_state") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, vertColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 40.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Text(
                                text = when {
                                    searchQuery.isNotBlank() -> "No matching downloads"
                                    selectedFilter != QueueFilter.ALL -> "No ${selectedFilter.label.lowercase()} transfers"
                                    else -> "Your queue is clear"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tap + to paste a link from YouTube/Shorts, TikTok, Instagram, Facebook, Bilibili, Mega, GoFile, or any direct URL.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(
                    items = filteredTasks,
                    key = { it.id },
                    contentType = { it.status == DownloadStatus.COMPLETED }
                ) { task ->
                    if (task.status == DownloadStatus.COMPLETED) {
                        FinishedDownloadRow(
                            task = task,
                            onDelete = { pendingDeleteTask = task },
                            onConvertNow = { onConvertNow(task.id, AudioFormat.M4A, 192, false) }
                        )
                    } else {
                        UnfinishedDownloadCard(
                            task = task,
                            onPause = { onPause(task.id) },
                            onResume = { onResume(task.id) },
                            onDelete = { onDelete(task.id, true) },
                            onEditLink = { editingLinkTask = task },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }

    editingLinkTask?.let { task ->
        UpdateLinkDialog(
            task = task,
            onDismiss = { editingLinkTask = null },
            onSubmit = { newUrl, headersText, password ->
                onUpdateLink(task.id, newUrl, headersText, password)
                editingLinkTask = null
            }
        )
    }

    pendingDeleteTask?.let { task ->
        RemoveCompletedDownloadDialog(
            task = task,
            onDismiss = { pendingDeleteTask = null },
            onConfirm = { alsoDeleteFiles ->
                onDelete(task.id, alsoDeleteFiles)
                pendingDeleteTask = null
            }
        )
    }
}

@Composable
private fun HeaderIconAction(
    onClick: () -> Unit,
    contentDescription: String,
    icon: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
    ) {
        icon()
    }
}

private fun fileIconFor(task: DownloadTaskEntity): ImageVector {
    val lower = task.fileName.lowercase()
    fun endsWithAny(vararg extensions: String) = extensions.any { lower.endsWith(it) }
    return when {
        endsWithAny(".mp3", ".flac", ".m4a", ".wav", ".ogg", ".opus") -> Icons.Default.AudioFile
        task.sourceType == SourceType.YTDLP || endsWithAny(".mp4", ".mkv", ".webm", ".mov") -> Icons.Default.VideoFile
        endsWithAny(".zip", ".rar", ".7z", ".tar", ".gz", ".tgz") -> Icons.Default.FolderZip
        else -> Icons.Default.InsertDriveFile
    }
}

/** Where the file came from, or null when it is a plain link and there is nothing useful to say. */
private fun sourceLabelFor(task: DownloadTaskEntity): String? = when (task.sourceType) {
    SourceType.YTDLP -> LinkResolver.detectVideoPlatformLabel(task.originalUrl)
    SourceType.GOFILE -> "GoFile"
    SourceType.MEGA -> "Mega"
    SourceType.PIXELDRAIN -> "Pixeldrain"
    SourceType.GDRIVE -> "Google Drive"
    SourceType.DIRECT, SourceType.HLS, SourceType.DASH, SourceType.FTP -> null
}

private fun finishedSizeBytes(task: DownloadTaskEntity): Long {
    if (task.downloadedBytes > 0L && task.downloadedBytes == task.totalBytes) return task.downloadedBytes
    val onDisk = task.outputFilePath.takeIf { it.isNotBlank() }?.let { File(it).length() } ?: 0L
    return listOf(onDisk, task.downloadedBytes, task.totalBytes).firstOrNull { it > 0L } ?: 0L
}

@Composable
private fun FileTypeIcon(task: DownloadTaskEntity, tint: Color, background: Color) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = fileIconFor(task),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
private fun OverflowMenu(fileName: String, items: @Composable (close: () -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "More options for $fileName",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            items { expanded = false }
        }
    }
}

@Composable
private fun OverflowMenuItem(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
        onClick = onClick
    )
}

/** One slim line per finished file: tap to open, everything else lives in the menu. */
@Composable
private fun FinishedDownloadRow(
    task: DownloadTaskEntity,
    onDelete: () -> Unit,
    onConvertNow: () -> Unit
) {
    val context = LocalContext.current
    val vertColors = LocalVertDlColors.current
    val sizeBytes = remember(task.id, task.outputFilePath, task.downloadedBytes, task.totalBytes) {
        finishedSizeBytes(task)
    }
    val hasAudioCopy = !task.convertedAudioPath.isNullOrBlank()
    val canOpen = task.outputFilePath.isNotBlank() || hasAudioCopy || task.exportedUrisJson != "[]"
    val canConvert = canOpen && !hasAudioCopy && LinkResolver.isLikelyVideoFile(task.fileName, task.mimeType)
    val note = task.conversionMessage?.takeIf { it.isNotBlank() }
    val conversionFailed = !hasAudioCopy && note?.startsWith("Conversion error") == true
    val details = listOfNotNull(
        MediaStoreHelper.formatBytes(sizeBytes).takeIf { sizeBytes > 0L },
        sourceLabelFor(task),
        if (hasAudioCopy) "Audio saved" else note
    ).joinToString(" • ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = canOpen, onClickLabel = "Open") {
                MediaStoreHelper.openTaskMedia(context, task)
            }
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FileTypeIcon(task, tint = vertColors.success, background = vertColors.successContainer)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = task.fileName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details.isNotEmpty()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conversionFailed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = if (conversionFailed) 3 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        OverflowMenu(task.fileName) { close ->
            OverflowMenuItem("Open folder", Icons.Default.FolderOpen) {
                close()
                MediaStoreHelper.openFolderForTask(context, task)
            }
            if (canConvert) {
                OverflowMenuItem("Convert to audio", Icons.Default.AudioFile) {
                    close()
                    onConvertNow()
                }
            }
            OverflowMenuItem("Remove or delete…", Icons.Default.DeleteOutline) {
                close()
                onDelete()
            }
        }
    }
}

/** Downloads that still need attention: running, waiting, paused, failed or canceled. */
@Composable
private fun UnfinishedDownloadCard(
    task: DownloadTaskEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onEditLink: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vertColors = LocalVertDlColors.current
    val isResolving = task.status == DownloadStatus.RESOLVING
    val isDownloading = task.status == DownloadStatus.DOWNLOADING
    val isConverting = task.status == DownloadStatus.CONVERTING
    val isPaused = task.status == DownloadStatus.PAUSED
    val isFailed = task.status == DownloadStatus.FAILED
    val isQueued = task.status == DownloadStatus.QUEUED
    // All bytes received; the finished file is being verified and copied to the download folder
    val isSaving = isDownloading && task.totalBytes > 0L && task.downloadedBytes >= task.totalBytes
    val canResume = isPaused || isFailed || isQueued

    val progress = when {
        isConverting -> task.conversionProgress.coerceIn(0f, 1f)
        task.totalBytes > 0L -> (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    val chunks = remember(task.chunksJson) {
        if (task.chunksJson.isBlank() || task.chunksJson == "[]") {
            emptyList()
        } else {
            runCatching { chunkJson.decodeFromString<List<ChunkSegment>>(task.chunksJson) }.getOrDefault(emptyList())
        }
    }

    val (statusLabel, statusColor) = when {
        isResolving -> "Getting file info" to MaterialTheme.colorScheme.primary
        isSaving -> "Saving" to MaterialTheme.colorScheme.primary
        isDownloading -> "Downloading" to MaterialTheme.colorScheme.primary
        isConverting -> "Converting" to MaterialTheme.colorScheme.primary
        isPaused -> "Paused" to vertColors.onWarningContainer
        isFailed -> "Failed" to MaterialTheme.colorScheme.error
        isQueued -> "Waiting" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "Canceled" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, vertColors.cardBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FileTypeIcon(
                    task = task,
                    tint = MaterialTheme.colorScheme.primary,
                    background = MaterialTheme.colorScheme.surfaceContainer
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor
                        )
                        sourceLabelFor(task)?.let { source ->
                            Text(
                                text = " • $source",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (isDownloading || isResolving) {
                    IconButton(onClick = onPause) {
                        Icon(
                            imageVector = Icons.Default.Pause,
                            contentDescription = "Pause",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                } else if (canResume) {
                    IconButton(onClick = onResume) {
                        Icon(
                            imageVector = if (isFailed) Icons.Default.Refresh else Icons.Default.PlayArrow,
                            contentDescription = when {
                                isFailed -> "Retry"
                                isQueued -> "Start now"
                                else -> "Resume"
                            },
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                OverflowMenu(task.fileName) { close ->
                    if (canResume && task.sourceType != SourceType.YTDLP) {
                        OverflowMenuItem("Change link", Icons.Default.Edit) {
                            close()
                            onEditLink()
                        }
                    }
                    if (!task.convertedAudioPath.isNullOrBlank() || task.outputFilePath.isNotBlank()) {
                        OverflowMenuItem("Open folder", Icons.Default.FolderOpen) {
                            close()
                            MediaStoreHelper.openFolderForTask(context, task)
                        }
                    }
                    OverflowMenuItem("Cancel and delete", Icons.Default.DeleteOutline) {
                        close()
                        onDelete()
                    }
                }
            }

            Column(
                modifier = Modifier.padding(top = 10.dp, end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isDownloading && chunks.size > 1 && task.totalBytes > 0L) {
                    ChunkProgressBar(
                        chunks = chunks,
                        totalBytes = task.totalBytes,
                        fallbackFraction = progress
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = if (isPaused) vertColors.warning else statusColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        gapSize = 0.dp,
                        drawStopIndicator = {}
                    )
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = when {
                            isFailed -> task.errorMessage ?: "Download failed"
                            isConverting -> task.conversionMessage ?: "Making the audio file…"
                            isSaving -> "Copying to your download folder…"
                            task.totalBytes > 0L ->
                                "${MediaStoreHelper.formatBytes(task.downloadedBytes)} of ${MediaStoreHelper.formatBytes(task.totalBytes)}"
                            task.downloadedBytes > 0L -> MediaStoreHelper.formatBytes(task.downloadedBytes)
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isFailed) 3 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    if (isDownloading && !isSaving) {
                        Text(
                            text = "${formatSpeedMb(task.speedBytesPerSec)} MB/s",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    if (isConverting || task.totalBytes > 0L) {
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

private fun formatSpeedMb(bytesPerSec: Long): String {
    val mb = bytesPerSec / (1024.0 * 1024.0)
    return String.format("%.1f", mb)
}

@Composable
private fun UpdateLinkDialog(
    task: DownloadTaskEntity,
    onDismiss: () -> Unit,
    onSubmit: (newUrl: String, headersText: String, password: String?) -> Unit
) {
    var newUrl by remember { mutableStateOf(task.originalUrl) }
    val initialHeaders = remember(task.headersJson) {
        runCatching {
            Json.decodeFromString<Map<String, String>>(task.headersJson)
                .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                .entries.joinToString("\n") { "${it.key}: ${it.value}" }
        }.getOrDefault("")
    }
    var headersText by remember { mutableStateOf(initialHeaders) }
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        title = { Text("Update Download Link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${task.fileName} (${MediaStoreHelper.formatBytes(task.downloadedBytes)} saved — keeps downloaded chunks)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = { newUrl = it },
                    label = { Text("New URL (Direct, Mega, or GoFile)") },
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("Optional headers (Key: Value per line)") },
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (newUrl.contains("gofile.io", ignoreCase = true)) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("GoFile Password (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(newUrl, headersText, password.takeIf { it.isNotBlank() }) },
                enabled = newUrl.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text("Update & Resume")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun RemoveCompletedDownloadDialog(
    task: DownloadTaskEntity,
    onDismiss: () -> Unit,
    onConfirm: (alsoDeleteFiles: Boolean) -> Unit
) {
    var alsoDeleteFiles by remember(task.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        title = { Text("Remove from list") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Remove \"${task.fileName}\" from your downloads list?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { alsoDeleteFiles = !alsoDeleteFiles }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = alsoDeleteFiles,
                        onCheckedChange = { alsoDeleteFiles = it }
                    )
                    Text(
                        text = "Also delete downloaded file(s)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(alsoDeleteFiles) },
                shape = RoundedCornerShape(12.dp),
                colors = if (alsoDeleteFiles) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                }
            ) {
                Text(if (alsoDeleteFiles) "Delete" else "Remove")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
