package com.vertdl.downloader.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vertdl.downloader.VertDlApp
import com.vertdl.downloader.data.db.DownloadTaskEntity
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.AddAudioRequest
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.CombineAudioInput
import com.vertdl.downloader.data.model.CombineAudioMode
import com.vertdl.downloader.data.model.CombineAudioRequest
import com.vertdl.downloader.data.model.DownloadCategory
import com.vertdl.downloader.data.model.MediaProbeInfo
import com.vertdl.downloader.data.model.ProtocolDownloadConfig
import com.vertdl.downloader.data.model.ProxyConfig
import com.vertdl.downloader.data.model.ProxyType
import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.data.model.StreamQualityOption
import com.vertdl.downloader.data.model.TaskProxyMode
import com.vertdl.downloader.data.model.ThemeMode
import com.vertdl.downloader.data.settings.AppSettings
import com.vertdl.downloader.engine.DownloadErrorFormatter
import com.vertdl.downloader.engine.EnqueueOptions
import com.vertdl.downloader.engine.StandaloneConversionState
import com.vertdl.downloader.engine.browser.BrowserSnifferHelper
import com.vertdl.downloader.engine.network.ProxyUriParser
import com.vertdl.downloader.engine.protocol.YtDlpEngine
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.engine.resolver.ResolvedMedia
import com.vertdl.downloader.util.BatchUrlItem
import com.vertdl.downloader.util.BatchUrlParser
import com.vertdl.downloader.util.ClipboardDetectionResult
import com.vertdl.downloader.util.ClipboardLinkDetector
import com.vertdl.downloader.util.MediaStoreHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class SniffedLink(
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val headers: Map<String, String> = emptyMap(),
    val capturedAt: Long = System.currentTimeMillis()
)

data class AddDialogState(
    val isVisible: Boolean = false,
    val isBatchMode: Boolean = false,
    val url: String = "",
    val batchUrlsText: String = "",
    val parsedBatchItems: List<BatchUrlItem> = emptyList(),
    val excludedBatchUrls: Set<String> = emptySet(),
    val password: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
    val isProbing: Boolean = false,
    val probeError: String? = null,
    val resolvedItems: List<ResolvedMedia> = emptyList(),
    val editableFileName: String = "",
    val threadCount: Int = AppSettings.AUTO_THREADS,
    val autoConvert: Boolean = false,
    val audioFormat: AudioFormat = AudioFormat.M4A,
    val bitrateKbps: Int = 192,
    val deleteVideoAfterConvert: Boolean = false,
    val selectedQuality: StreamQualityOption? = null,
    val downloadSubtitles: Boolean = false,
    val downloadPlaylist: Boolean = false,
    val liveDurationLimitMinutes: String = "",
    val expectedHash: String = "",
    val hashAlgorithm: String = "AUTO",
    val proxyMode: TaskProxyMode = TaskProxyMode.USE_GLOBAL,
    val customProxyType: ProxyType = ProxyType.SOCKS5,
    val customProxyHost: String = "",
    val customProxyPort: String = "",
    val customProxyUsername: String = "",
    val customProxyPassword: String = "",
    val isDetectingProxy: Boolean = false,
    val proxyAutoDetectNote: String? = null,
    val customFolderUri: String? = null,
    val hasUserSelectedFolder: Boolean = false
) {
    val selectedBatchUrls: List<String>
        get() = parsedBatchItems.map { it.url }.filter { it !in excludedBatchUrls }

    /** Switches to another link, dropping the file name, quality and info that belonged to the old one. */
    fun withUrl(newUrl: String): AddDialogState {
        if (newUrl == url) return copy(probeError = null)
        val isVideoSite = LinkResolver.isYtDlpUrl(newUrl)
        val keepsQuality = isVideoSite && LinkResolver.isYtDlpUrl(url)
        val checkedName = resolvedItems.firstOrNull()?.fileName
        return copy(
            url = newUrl,
            isProbing = false,
            probeError = null,
            resolvedItems = emptyList(),
            editableFileName = if (editableFileName == checkedName) "" else editableFileName,
            selectedQuality = when {
                keepsQuality && selectedQuality != null -> selectedQuality
                isVideoSite -> YtDlpEngine.defaultQualityPresets().firstOrNull()
                else -> null
            }
        )
    }

    fun toCustomProxyConfigOrNull(): ProxyConfig? {
        if (proxyMode != TaskProxyMode.CUSTOM) return null
        if (customProxyType == ProxyType.AUTO) return ProxyConfig(type = ProxyType.AUTO)
        if (customProxyType == ProxyType.NONE) return ProxyConfig(type = ProxyType.NONE)
        return ProxyConfig(
            type = customProxyType,
            host = customProxyHost.trim(),
            port = customProxyPort.toIntOrNull() ?: 0,
            username = customProxyUsername,
            password = customProxyPassword
        )
    }
}

data class ProxyUiFeedback(
    val isDetecting: Boolean = false,
    val statusMessage: String? = null
)

data class YtDlpUiState(
    val activeVersion: String? = null,
    val isUpdating: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

data class ConverterScreenState(
    val selectedFilePath: String? = null,
    val selectedFileName: String? = null,
    val selectedSourceUri: Uri? = null,
    val isTempInputCopy: Boolean = false,
    val isProbing: Boolean = false,
    val probeInfo: MediaProbeInfo? = null,
    val format: AudioFormat = AudioFormat.M4A,
    val bitrateKbps: Int = 192,
    val deleteOriginal: Boolean = false
)

data class AddAudioMedia(
    val path: String,
    val name: String,
    val sourceUri: Uri,
    val isTempCopy: Boolean,
    val probe: MediaProbeInfo,
    val thumbnail: Bitmap? = null
)

data class AddAudioScreenState(
    val video: AddAudioMedia? = null,
    val audio: AddAudioMedia? = null,
    val isReadingVideo: Boolean = false,
    val isReadingAudio: Boolean = false,
    val videoError: String? = null,
    val audioError: String? = null,
    val selectedMode: AddAudioMode = AddAudioMode.MIX,
    val originalVolumePercent: Int = 100,
    val newVolumePercent: Int = 100,
    val offsetText: String = "0",
    val deleteOriginal: Boolean = false
) {
    /** Without a sound track there is nothing to mix with. */
    val canMix: Boolean
        get() = video == null || video.probe.audioCodec != null

    val mode: AddAudioMode
        get() = if (canMix) selectedMode else AddAudioMode.REPLACE

    /** Null when the text isn't a usable number of seconds. Accepts a decimal comma. */
    val offsetMs: Long?
        get() {
            if (offsetText.isBlank()) return 0L
            return offsetText.trim().replace(',', '.').toBigDecimalOrNull()
                ?.takeIf { it.signum() >= 0 && it < MAX_OFFSET_SECONDS }
                ?.movePointRight(3)
                ?.toLong()
        }

    val offsetError: String?
        get() {
            val ms = offsetMs ?: return "Enter the seconds as a number, like 2.5"
            val videoMs = video?.probe?.durationMs ?: 0L
            return if (videoMs > 0L && ms >= videoMs) "The video ends before the new audio starts" else null
        }

    val canExport: Boolean
        get() = video != null && audio != null && !isReadingVideo && !isReadingAudio && offsetError == null

    private companion object {
        val MAX_OFFSET_SECONDS = 1_000_000.toBigDecimal()
    }
}

/** One of the two files of Combine Audio. */
data class CombineAudioSlot(
    val media: AddAudioMedia? = null,
    val isReading: Boolean = false,
    val error: String? = null,
    val volumePercent: Int = 100
)

data class CombineAudioScreenState(
    val first: CombineAudioSlot = CombineAudioSlot(),
    val second: CombineAudioSlot = CombineAudioSlot(),
    val mode: CombineAudioMode = CombineAudioMode.JOIN,
    /** Null until the user picks one, then [suggestedFormat] no longer applies. */
    val selectedFormat: AudioFormat? = null,
    val bitrateKbps: Int = 320
) {
    /** Lossless when a picked file is lossless, else what both already use, so little quality is lost. */
    val suggestedFormat: AudioFormat
        get() {
            val codecs = listOfNotNull(first.media, second.media).map { it.probe.audioCodec.orEmpty().lowercase() }
            if (codecs.any { it in LOSSLESS_CODECS || it.startsWith("pcm_") }) return AudioFormat.FLAC
            return when (codecs.distinct().singleOrNull()) {
                "mp3" -> AudioFormat.MP3
                "opus" -> AudioFormat.OPUS
                else -> AudioFormat.M4A
            }
        }

    val format: AudioFormat
        get() = selectedFormat ?: suggestedFormat

    val isReading: Boolean
        get() = first.isReading || second.isReading

    val canCombine: Boolean
        get() = first.media != null && second.media != null && !isReading

    fun updateSlot(isFirst: Boolean, change: (CombineAudioSlot) -> CombineAudioSlot): CombineAudioScreenState =
        if (isFirst) copy(first = change(first)) else copy(second = change(second))

    private companion object {
        val LOSSLESS_CODECS = setOf("flac", "alac", "ape", "wavpack", "tta", "tak", "mlp", "truehd")
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as VertDlApp
    private val orchestrator = app.orchestrator
    private val settingsRepo = app.settingsRepository

    val downloads: StateFlow<List<DownloadTaskEntity>> = orchestrator.downloads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val standaloneConversion: StateFlow<StandaloneConversionState> = orchestrator.standaloneConversion

    private val _addDialog = MutableStateFlow(AddDialogState())
    val addDialog: StateFlow<AddDialogState> = _addDialog.asStateFlow()

    private val _sniffedLinks = MutableStateFlow<List<SniffedLink>>(emptyList())
    val sniffedLinks: StateFlow<List<SniffedLink>> = _sniffedLinks.asStateFlow()

    private val _browserUrl = MutableStateFlow(BrowserSnifferHelper.DEFAULT_HOMEPAGE)
    val browserUrl: StateFlow<String> = _browserUrl.asStateFlow()

    fun updateBrowserUrl(url: String) {
        val safe = url.trim()
        if (safe.startsWith("http://", ignoreCase = true) ||
            safe.startsWith("https://", ignoreCase = true)
        ) {
            _browserUrl.value = safe
        }
    }

    private val _converterState = MutableStateFlow(ConverterScreenState())
    val converterState: StateFlow<ConverterScreenState> = _converterState.asStateFlow()

    val addAudioExport: StateFlow<StandaloneConversionState> = orchestrator.addAudioExport

    private val _addAudioState = MutableStateFlow(AddAudioScreenState())
    val addAudioState: StateFlow<AddAudioScreenState> = _addAudioState.asStateFlow()

    val combineAudioExport: StateFlow<StandaloneConversionState> = orchestrator.combineAudioExport

    private val _combineAudioState = MutableStateFlow(CombineAudioScreenState())
    val combineAudioState: StateFlow<CombineAudioScreenState> = _combineAudioState.asStateFlow()

    private val _clipboardDetection = MutableStateFlow<ClipboardDetectionResult?>(null)
    val clipboardDetection: StateFlow<ClipboardDetectionResult?> = _clipboardDetection.asStateFlow()

    private val _proxyFeedback = MutableStateFlow(ProxyUiFeedback())
    val proxyFeedback: StateFlow<ProxyUiFeedback> = _proxyFeedback.asStateFlow()

    private val _ytDlpState = MutableStateFlow(YtDlpUiState())
    val ytDlpState: StateFlow<YtDlpUiState> = _ytDlpState.asStateFlow()

    private var lastHandledClipboardText: String? = null

    init {
        viewModelScope.launch {
            val activeVer = orchestrator.awaitYtDlpVersion()
            _ytDlpState.update { it.copy(activeVersion = activeVer) }
        }
    }

    fun checkClipboardText(rawText: String?) {
        if (!settings.value.clipboardDetectionEnabled) return
        if (_addDialog.value.isVisible) return
        val detected = ClipboardLinkDetector.classifyClipboardText(rawText, lastHandledClipboardText)
        if (detected != null) {
            _clipboardDetection.value = detected
        }
    }

    fun dismissClipboardBanner() {
        _clipboardDetection.value?.let { lastHandledClipboardText = it.rawText }
        _clipboardDetection.value = null
    }

    fun acceptClipboardBanner() {
        val current = _clipboardDetection.value ?: return
        lastHandledClipboardText = current.rawText
        _clipboardDetection.value = null
        if (current.isBatch) {
            openAddDialog(initialBatchUrls = current.urls, batchMode = true)
        } else {
            openAddDialog(initialUrl = current.primaryUrl, autoProbe = true)
        }
    }

    fun openAddDialog(
        initialUrl: String = "",
        headers: Map<String, String> = emptyMap(),
        autoProbe: Boolean = false,
        initialBatchUrls: List<String> = emptyList(),
        batchMode: Boolean = initialBatchUrls.size > 1
    ) {
        val currentSettings = settings.value
        val batchText = initialBatchUrls.joinToString("\n")
        val isYtDlp = LinkResolver.isYtDlpUrl(initialUrl)
        val initialCategory = if (isYtDlp) {
            DownloadCategory.VIDEOS
        } else {
            LinkResolver.classifyCategory(
                initialUrl.substringAfterLast('/').substringBefore('?'),
                null
            )
        }
        _addDialog.value = AddDialogState(
            isVisible = true,
            isBatchMode = batchMode,
            url = initialUrl,
            batchUrlsText = batchText,
            parsedBatchItems = BatchUrlParser.parseBatchItems(batchText),
            customHeaders = headers,
            threadCount = currentSettings.defaultThreads,
            autoConvert = currentSettings.defaultAutoConvert,
            audioFormat = currentSettings.defaultAudioFormat,
            bitrateKbps = currentSettings.defaultAudioBitrateKbps,
            deleteVideoAfterConvert = currentSettings.deleteVideoAfterConvert,
            selectedQuality = if (isYtDlp) YtDlpEngine.defaultQualityPresets().firstOrNull() else null,
            customFolderUri = currentSettings.lastFolderFor(initialCategory),
            hasUserSelectedFolder = false
        )
        if (!batchMode && autoProbe && initialUrl.isNotBlank() && !isYtDlp) {
            probeCurrentUrl()
        }
    }

    fun closeAddDialog() {
        _addDialog.value = _addDialog.value.copy(isVisible = false)
    }

    fun updateDialogBatchMode(enabled: Boolean) {
        _addDialog.update { st ->
            if (enabled && st.batchUrlsText.isBlank() && st.url.isNotBlank()) {
                val items = BatchUrlParser.parseBatchItems(st.url)
                st.copy(isBatchMode = true, batchUrlsText = st.url, parsedBatchItems = items)
            } else {
                st.copy(isBatchMode = enabled)
            }
        }
    }

    fun updateDialogBatchText(text: String) {
        val parsed = BatchUrlParser.parseBatchItems(text)
        val validUrls = parsed.map { it.url }.toSet()
        _addDialog.update { st ->
            st.copy(
                batchUrlsText = text,
                parsedBatchItems = parsed,
                excludedBatchUrls = st.excludedBatchUrls.intersect(validUrls)
            )
        }
    }

    fun toggleBatchItemSelected(url: String) {
        _addDialog.update { st ->
            val next = if (url in st.excludedBatchUrls) {
                st.excludedBatchUrls - url
            } else {
                st.excludedBatchUrls + url
            }
            st.copy(excludedBatchUrls = next)
        }
    }

    fun pasteIntoDialogFromClipboardText(rawText: String?) {
        if (rawText.isNullOrBlank()) return
        val urls = BatchUrlParser.parseUrls(rawText)
        if (urls.size > 1) {
            val joined = urls.joinToString("\n")
            _addDialog.update { st ->
                st.copy(
                    isBatchMode = true,
                    batchUrlsText = joined,
                    parsedBatchItems = BatchUrlParser.parseBatchItems(joined),
                    excludedBatchUrls = emptySet()
                )
            }
        } else if (urls.size == 1) {
            val single = urls.first()
            _addDialog.update { st ->
                if (st.isBatchMode) {
                    val combined = listOf(st.batchUrlsText.trim(), single)
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                    st.copy(
                        batchUrlsText = combined,
                        parsedBatchItems = BatchUrlParser.parseBatchItems(combined)
                    )
                } else {
                    st.withUrl(single)
                }
            }
        } else {
            _addDialog.update { st ->
                if (st.isBatchMode) {
                    st.copy(
                        batchUrlsText = rawText,
                        parsedBatchItems = BatchUrlParser.parseBatchItems(rawText)
                    )
                } else {
                    st.withUrl(rawText.trim())
                }
            }
        }
    }

    fun updateDialogUrl(url: String) {
        val cleaned = BatchUrlParser.extractShareUrlOrKeep(url)
        _addDialog.update { it.withUrl(cleaned) }
    }

    fun updateDialogProxyMode(mode: TaskProxyMode) {
        _addDialog.value = _addDialog.value.copy(proxyMode = mode, proxyAutoDetectNote = null)
    }

    fun updateDialogCustomProxyType(type: ProxyType) {
        _addDialog.value = _addDialog.value.copy(customProxyType = type)
    }

    fun updateDialogCustomProxyHost(hostInput: String) {
        val parsed = if (hostInput.contains("://") || hostInput.contains('@')) {
            ProxyUriParser.parseProxyString(hostInput, defaultType = _addDialog.value.customProxyType)
        } else null
        if (parsed != null) {
            _addDialog.value = _addDialog.value.copy(
                customProxyType = parsed.type,
                customProxyHost = parsed.host,
                customProxyPort = parsed.port.toString(),
                customProxyUsername = parsed.username,
                customProxyPassword = parsed.password,
                proxyAutoDetectNote = "Parsed ${parsed.toDisplayLabel()}"
            )
        } else {
            _addDialog.value = _addDialog.value.copy(customProxyHost = hostInput)
        }
    }

    fun updateDialogCustomProxyPort(port: String) {
        _addDialog.value = _addDialog.value.copy(customProxyPort = port.filter { it.isDigit() }.take(5))
    }

    fun updateDialogCustomProxyUsername(username: String) {
        _addDialog.value = _addDialog.value.copy(customProxyUsername = username)
    }

    fun updateDialogCustomProxyPassword(password: String) {
        _addDialog.value = _addDialog.value.copy(customProxyPassword = password)
    }

    fun autoDetectDialogProxy() {
        viewModelScope.launch {
            _addDialog.update { it.copy(isDetectingProxy = true, proxyAutoDetectNote = null) }
            val result = orchestrator.detectAutoProxy()
            _addDialog.update { st ->
                if (result.config.isExplicitProxy) {
                    st.copy(
                        proxyMode = TaskProxyMode.CUSTOM,
                        customProxyType = result.config.type,
                        customProxyHost = result.config.host,
                        customProxyPort = result.config.port.toString(),
                        customProxyUsername = result.config.username,
                        customProxyPassword = result.config.password,
                        isDetectingProxy = false,
                        proxyAutoDetectNote = "Detected: ${result.source}"
                    )
                } else {
                    st.copy(
                        isDetectingProxy = false,
                        proxyAutoDetectNote = result.source
                    )
                }
            }
        }
    }

    fun updateDialogPassword(password: String) {
        _addDialog.value = _addDialog.value.copy(password = password)
    }

    fun updateDialogFileName(name: String) {
        val current = _addDialog.value
        val next = current.copy(editableFileName = name)
        _addDialog.value = if (current.hasUserSelectedFolder) {
            next
        } else {
            val category = inferDialogCategory(next)
            next.copy(customFolderUri = settings.value.lastFolderFor(category))
        }
    }

    fun updateDialogFolderUri(folderUri: String?) {
        _addDialog.value = _addDialog.value.copy(
            customFolderUri = folderUri?.takeIf { it.isNotBlank() },
            hasUserSelectedFolder = true
        )
    }

    private fun inferDialogCategory(state: AddDialogState): DownloadCategory {
        if (LinkResolver.isYtDlpUrl(state.url) && state.editableFileName.isBlank()) {
            return if (YtDlpEngine.isAudioOnlySelection(state.selectedQuality?.id)) {
                DownloadCategory.MUSICS
            } else {
                DownloadCategory.VIDEOS
            }
        }
        val firstResolved = state.resolvedItems.firstOrNull()
        val name = when {
            state.editableFileName.isNotBlank() -> state.editableFileName
            firstResolved != null -> firstResolved.fileName
            else -> state.url.substringAfterLast('/').substringBefore('?')
        }
        return LinkResolver.classifyCategory(name, firstResolved?.mimeType)
    }

    fun updateDialogThreads(threads: Int) {
        _addDialog.value = _addDialog.value.copy(threadCount = threads.coerceIn(0, 16))
    }

    fun updateDialogAutoConvert(enabled: Boolean) {
        _addDialog.value = _addDialog.value.copy(autoConvert = enabled)
    }

    fun updateDialogAudioFormat(format: AudioFormat) {
        _addDialog.value = _addDialog.value.copy(audioFormat = format)
    }

    fun updateDialogBitrate(kbps: Int) {
        _addDialog.value = _addDialog.value.copy(bitrateKbps = kbps)
    }

    fun updateDialogDeleteOriginal(enabled: Boolean) {
        _addDialog.value = _addDialog.value.copy(deleteVideoAfterConvert = enabled)
    }

    fun updateDialogQuality(option: StreamQualityOption) {
        _addDialog.value = _addDialog.value.copy(selectedQuality = option)
    }

    fun updateDialogSubtitles(enabled: Boolean) {
        _addDialog.value = _addDialog.value.copy(downloadSubtitles = enabled)
    }

    fun updateDialogPlaylist(enabled: Boolean) {
        _addDialog.value = _addDialog.value.copy(downloadPlaylist = enabled)
    }

    fun updateDialogLiveDurationMinutes(minutes: String) {
        _addDialog.value = _addDialog.value.copy(liveDurationLimitMinutes = minutes.filter { it.isDigit() })
    }

    fun updateDialogExpectedHash(hash: String) {
        _addDialog.value = _addDialog.value.copy(expectedHash = hash)
    }

    fun updateDialogHashAlgorithm(alg: String) {
        _addDialog.value = _addDialog.value.copy(hashAlgorithm = alg)
    }

    fun probeCurrentUrl() {
        val state = _addDialog.value
        if (state.url.isBlank() || LinkResolver.isYtDlpUrl(state.url)) return
        viewModelScope.launch {
            _addDialog.value = state.copy(isProbing = true, probeError = null, resolvedItems = emptyList(), selectedQuality = null)
            val result = orchestrator.inspectLink(
                url = state.url.trim(),
                password = state.password.takeIf { it.isNotBlank() },
                customHeaders = state.customHeaders,
                includePlaylist = state.downloadPlaylist,
                proxyMode = state.proxyMode,
                customProxy = state.toCustomProxyConfigOrNull()
            )
            result.onSuccess { items ->
                val first = items.firstOrNull()
                val isYtDlpResolved = first?.sourceType == SourceType.YTDLP
                _addDialog.update { current ->
                    if (current.url != state.url) return@update current
                    current.copy(
                        isProbing = false,
                        probeError = null,
                        resolvedItems = items,
                        editableFileName = if (isYtDlpResolved) {
                            current.editableFileName
                        } else {
                            first?.fileName ?: current.editableFileName
                        },
                        selectedQuality = first?.availableQualities?.firstOrNull()
                    )
                }
            }.onFailure { err ->
                _addDialog.update { current ->
                    if (current.url != state.url) return@update current
                    current.copy(
                        isProbing = false,
                        probeError = DownloadErrorFormatter.format(err).toDisplayMessage()
                    )
                }
            }
        }
    }

    fun submitDownload(startPaused: Boolean) {
        val state = _addDialog.value
        if (!state.isVisible) return
        val limitSec = (state.liveDurationLimitMinutes.toLongOrNull() ?: 0L) * 60L
        val protocolConfig = ProtocolDownloadConfig(
            selectedQualityId = state.selectedQuality?.id,
            selectedQualityLabel = state.selectedQuality?.label,
            selectedAudioUrl = state.selectedQuality?.audioUrl,
            downloadSubtitles = state.downloadSubtitles,
            downloadPlaylist = state.downloadPlaylist,
            liveDurationLimitSec = limitSec,
            expectedHash = state.expectedHash.trim().takeIf { it.isNotEmpty() },
            expectedHashAlgorithm = state.hashAlgorithm,
            proxyMode = state.proxyMode,
            customProxy = state.toCustomProxyConfigOrNull(),
            customFolderUri = state.customFolderUri
        )
        val category = inferDialogCategory(state)
        orchestrator.rememberLastFolder(category, state.customFolderUri)

        if (state.isBatchMode) {
            val urls = state.selectedBatchUrls
            if (urls.isEmpty()) return
            orchestrator.enqueueBatchFromOptions(
                urls = urls,
                template = EnqueueOptions(
                    url = urls.first(),
                    password = state.password.takeIf { it.isNotBlank() },
                    customHeaders = state.customHeaders,
                    threadCount = state.threadCount,
                    startPaused = startPaused,
                    autoConvertToAudio = state.autoConvert,
                    audioFormat = state.audioFormat,
                    audioBitrateKbps = state.bitrateKbps,
                    deleteVideoAfterConvert = state.deleteVideoAfterConvert,
                    protocolConfig = protocolConfig
                )
            )
            closeAddDialog()
            return
        }

        if (state.url.isBlank()) return
        orchestrator.enqueueFromOptions(
            EnqueueOptions(
                url = state.url.trim(),
                password = state.password.takeIf { it.isNotBlank() },
                customFileName = state.editableFileName.takeIf { it.isNotBlank() },
                customHeaders = state.customHeaders,
                threadCount = state.threadCount,
                startPaused = startPaused,
                autoConvertToAudio = state.autoConvert,
                audioFormat = state.audioFormat,
                audioBitrateKbps = state.bitrateKbps,
                deleteVideoAfterConvert = state.deleteVideoAfterConvert,
                selectedQualityUrl = state.selectedQuality?.url,
                protocolConfig = protocolConfig
            )
        )
        closeAddDialog()
    }

    fun pauseDownload(id: String) = orchestrator.pauseDownload(id)
    fun resumeDownload(id: String) = orchestrator.resumeDownload(id)
    fun updateTaskLink(id: String, newUrl: String, headersText: String, password: String?) {
        orchestrator.updateTaskLink(
            taskId = id,
            newUrl = newUrl,
            customHeaders = LinkResolver.parseHeadersText(headersText),
            password = password?.takeIf { it.isNotBlank() }
        )
    }
    fun deleteDownload(id: String, deleteFiles: Boolean = false) =
        orchestrator.cancelAndDelete(id, deleteFiles)
    fun clearFinished() = orchestrator.clearFinished()

    fun convertTaskNow(
        taskId: String,
        format: AudioFormat,
        bitrateKbps: Int,
        deleteVideo: Boolean
    ) = orchestrator.convertTaskToAudio(taskId, format, bitrateKbps, deleteVideo)

    fun recordSniffedLink(link: SniffedLink) {
        _sniffedLinks.update { current ->
            val existingIdx = current.indexOfFirst { it.url == link.url }
            if (existingIdx < 0) {
                listOf(link) + current.take(49)
            } else {
                val existing = current[existingIdx]
                val mergedHeaders = existing.headers + link.headers
                val betterName = if (
                    link.fileName.isNotBlank() &&
                    (existing.fileName.isBlank() ||
                        existing.fileName.startsWith("GoFile ", ignoreCase = true) ||
                        existing.fileName.startsWith("Mega ", ignoreCase = true) ||
                        existing.fileName.startsWith("Pixeldrain ", ignoreCase = true)) &&
                    !link.fileName.startsWith("GoFile ", ignoreCase = true) &&
                    !link.fileName.startsWith("Mega ", ignoreCase = true) &&
                    !link.fileName.startsWith("Pixeldrain ", ignoreCase = true)
                ) {
                    link.fileName
                } else {
                    existing.fileName
                }
                val updated = existing.copy(
                    fileName = betterName,
                    mimeType = link.mimeType ?: existing.mimeType,
                    headers = mergedHeaders
                )
                if (updated == existing) {
                    current
                } else {
                    current.toMutableList().apply { set(existingIdx, updated) }
                }
            }
        }
    }

    fun clearSniffedLinks() {
        _sniffedLinks.value = emptyList()
    }

    // Standalone FFmpeg Studio actions
    fun selectLocalUriForConverter(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _converterState.value = _converterState.value.copy(isProbing = true)
            val directFile = MediaStoreHelper.resolveDirectReadableFile(app, uri)
            val resolvedFile = directFile ?: MediaStoreHelper.copyUriToTempFile(app, uri)
            val isTempCopy = directFile == null && resolvedFile != null
            if (resolvedFile != null) {
                val probe = orchestrator.probeFile(resolvedFile.absolutePath)
                _converterState.value = _converterState.value.copy(
                    selectedFilePath = resolvedFile.absolutePath,
                    selectedFileName = resolvedFile.name,
                    selectedSourceUri = uri,
                    isTempInputCopy = isTempCopy,
                    isProbing = false,
                    probeInfo = probe
                )
            } else {
                _converterState.value = _converterState.value.copy(isProbing = false)
            }
        }
    }

    fun selectExistingFileForConverter(path: String, fileName: String, sourceUri: Uri? = null) {
        viewModelScope.launch {
            _converterState.value = _converterState.value.copy(
                selectedFilePath = path,
                selectedFileName = fileName,
                selectedSourceUri = sourceUri,
                isTempInputCopy = false,
                isProbing = true
            )
            val probe = orchestrator.probeFile(path)
            _converterState.value = _converterState.value.copy(
                isProbing = false,
                probeInfo = probe
            )
        }
    }

    fun updateConverterFormat(format: AudioFormat) {
        _converterState.value = _converterState.value.copy(format = format)
    }

    fun updateConverterBitrate(kbps: Int) {
        _converterState.value = _converterState.value.copy(bitrateKbps = kbps)
    }

    fun updateConverterDeleteOriginal(enabled: Boolean) {
        _converterState.value = _converterState.value.copy(deleteOriginal = enabled)
    }

    fun startStandaloneConversion() {
        val st = _converterState.value
        val path = st.selectedFilePath ?: return
        orchestrator.startStandaloneConversion(
            inputPath = path,
            format = st.format,
            bitrateKbps = st.bitrateKbps,
            deleteOriginal = st.deleteOriginal,
            knownProbeInfo = st.probeInfo,
            sourceUri = st.selectedSourceUri,
            isTempInputCopy = st.isTempInputCopy
        )
    }

    fun onStandaloneDeleteConfirmationResult(approved: Boolean) {
        orchestrator.onStandaloneDeleteConfirmationResult(approved)
    }

    // Add Audio actions
    fun pickAddAudioVideo(uri: Uri) {
        if (addAudioExport.value.isRunning || _addAudioState.value.isReadingVideo) return
        // Also withdraws the delete confirmation, which was given for the previous video
        _addAudioState.update {
            it.copy(video = null, isReadingVideo = true, videoError = null, deleteOriginal = false)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val media = readAddAudioMedia(uri, MediaStoreHelper.ADD_AUDIO_VIDEO_CACHE)
            val usable = media?.takeIf { it.probe.videoCodec != null }
                ?.let { it.copy(thumbnail = MediaStoreHelper.loadVideoThumbnail(it.path)) }
            _addAudioState.update {
                it.copy(
                    video = usable,
                    isReadingVideo = false,
                    videoError = if (usable == null) "This video can't be read" else null
                )
            }
        }
    }

    fun pickAddAudioAudio(uri: Uri) {
        if (addAudioExport.value.isRunning || _addAudioState.value.isReadingAudio) return
        _addAudioState.update { it.copy(audio = null, isReadingAudio = true, audioError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val media = readAddAudioMedia(uri, MediaStoreHelper.ADD_AUDIO_AUDIO_CACHE)
                ?.takeIf { it.probe.audioCodec != null }
            _addAudioState.update {
                it.copy(
                    audio = media,
                    isReadingAudio = false,
                    audioError = if (media == null) "This audio file can't be read" else null
                )
            }
        }
    }

    /** Empties [cacheFolder] first, so it may only hold copies that the new pick replaces. */
    private suspend fun readAddAudioMedia(uri: Uri, cacheFolder: String): AddAudioMedia? = runCatching {
        MediaStoreHelper.clearPickedCopies(app, cacheFolder)
        val directFile = MediaStoreHelper.resolveDirectReadableFile(app, uri)
        val file = directFile
            ?: MediaStoreHelper.copyUriToTempFile(app, uri, cacheFolder)
            ?: return@runCatching null
        val probe = orchestrator.probeFile(file.absolutePath) ?: return@runCatching null
        AddAudioMedia(
            path = file.absolutePath,
            name = file.name,
            sourceUri = uri,
            isTempCopy = directFile == null,
            probe = probe
        )
    }.getOrNull()

    fun updateAddAudioMode(mode: AddAudioMode) = _addAudioState.update { it.copy(selectedMode = mode) }

    fun updateAddAudioOriginalVolume(percent: Int) =
        _addAudioState.update { it.copy(originalVolumePercent = percent.coerceIn(0, 200)) }

    fun updateAddAudioNewVolume(percent: Int) =
        _addAudioState.update { it.copy(newVolumePercent = percent.coerceIn(0, 200)) }

    fun updateAddAudioOffset(text: String) = _addAudioState.update { it.copy(offsetText = text) }

    fun updateAddAudioDeleteOriginal(enabled: Boolean) =
        _addAudioState.update { it.copy(deleteOriginal = enabled) }

    fun startAddAudioExport() {
        val state = _addAudioState.value
        if (!state.canExport) return
        val video = state.video ?: return
        val audio = state.audio ?: return
        orchestrator.startAddAudioExport(
            request = AddAudioRequest(
                videoPath = video.path,
                audioPath = audio.path,
                outputDir = "",
                outputBaseName = "${File(video.name).nameWithoutExtension}_audio",
                mode = state.mode,
                originalVolumePercent = state.originalVolumePercent,
                newVolumePercent = state.newVolumePercent,
                offsetMs = state.offsetMs ?: 0L,
                videoDurationMs = video.probe.durationMs
            ),
            deleteOriginal = state.deleteOriginal,
            sourceUri = video.sourceUri,
            isTempInputCopy = video.isTempCopy
        )
    }

    fun cancelAddAudioExport() = orchestrator.cancelAddAudioExport()

    fun onAddAudioDeleteConfirmationResult(approved: Boolean) =
        orchestrator.onAddAudioDeleteConfirmationResult(approved)

    /** Leaves the done screen with an empty form, and frees the copies of the picked files. */
    fun finishAddAudio() {
        _addAudioState.value = AddAudioScreenState()
        orchestrator.clearAddAudioExport()
        viewModelScope.launch(Dispatchers.IO) {
            MediaStoreHelper.clearPickedCopies(app, MediaStoreHelper.ADD_AUDIO_VIDEO_CACHE)
            MediaStoreHelper.clearPickedCopies(app, MediaStoreHelper.ADD_AUDIO_AUDIO_CACHE)
        }
    }

    // Combine Audio actions
    fun pickCombineAudio(isFirst: Boolean, uri: Uri) {
        val state = _combineAudioState.value
        val slot = if (isFirst) state.first else state.second
        if (combineAudioExport.value.isRunning || slot.isReading) return
        _combineAudioState.update { current ->
            current.updateSlot(isFirst) { it.copy(media = null, isReading = true, error = null) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            slot.media?.let(::deletePickedCopy)
            // Each pick gets its own folder: the files can trade places or have the same name
            val folder = "${MediaStoreHelper.COMBINE_AUDIO_CACHE}/${UUID.randomUUID()}"
            val media = readAddAudioMedia(uri, folder)
            val usable = media?.takeIf { it.probe.audioCodec != null }
            if (usable == null) MediaStoreHelper.clearPickedCopies(app, folder)
            _combineAudioState.update { current ->
                current.updateSlot(isFirst) {
                    it.copy(
                        media = usable,
                        isReading = false,
                        error = if (usable == null) "This audio file can't be read" else null
                    )
                }
            }
        }
    }

    private fun deletePickedCopy(media: AddAudioMedia) {
        if (media.isTempCopy) File(media.path).parentFile?.deleteRecursively()
    }

    fun swapCombineAudio() = _combineAudioState.update {
        if (it.isReading) it else it.copy(first = it.second, second = it.first)
    }

    fun updateCombineAudioVolume(isFirst: Boolean, percent: Int) = _combineAudioState.update { state ->
        state.updateSlot(isFirst) { it.copy(volumePercent = percent.coerceIn(0, 200)) }
    }

    fun updateCombineAudioMode(mode: CombineAudioMode) = _combineAudioState.update { it.copy(mode = mode) }

    fun updateCombineAudioFormat(format: AudioFormat) =
        _combineAudioState.update { it.copy(selectedFormat = format) }

    fun updateCombineAudioBitrate(kbps: Int) = _combineAudioState.update { it.copy(bitrateKbps = kbps) }

    fun startCombineAudioExport() {
        val state = _combineAudioState.value
        if (!state.canCombine) return
        val first = state.first.media ?: return
        val second = state.second.media ?: return
        orchestrator.startCombineAudioExport(
            CombineAudioRequest(
                first = CombineAudioInput(first.path, first.probe, state.first.volumePercent),
                second = CombineAudioInput(second.path, second.probe, state.second.volumePercent),
                outputDir = "",
                outputBaseName = "${File(first.name).nameWithoutExtension}_combined",
                mode = state.mode,
                format = state.format,
                bitrateKbps = state.bitrateKbps
            )
        )
    }

    fun cancelCombineAudioExport() = orchestrator.cancelCombineAudioExport()

    /** Leaves the done screen with an empty form, and frees the copies of the picked files. */
    fun finishCombineAudio() {
        _combineAudioState.value = CombineAudioScreenState()
        orchestrator.clearCombineAudioExport()
        viewModelScope.launch(Dispatchers.IO) {
            MediaStoreHelper.clearPickedCopies(app, MediaStoreHelper.COMBINE_AUDIO_CACHE)
        }
    }

    // Settings mutations
    fun setDefaultThreads(n: Int) = viewModelScope.launch { settingsRepo.updateThreads(n) }
    fun setMaxConcurrent(n: Int) = viewModelScope.launch { settingsRepo.updateMaxConcurrent(n) }
    fun setDefaultAutoConvert(b: Boolean) = viewModelScope.launch { settingsRepo.updateAutoConvert(b) }
    fun setDefaultAudioFormat(f: AudioFormat) = viewModelScope.launch { settingsRepo.updateAudioFormat(f) }
    fun setDefaultBitrate(kbps: Int) = viewModelScope.launch { settingsRepo.updateAudioBitrate(kbps) }
    fun setDeleteAfterConvert(b: Boolean) = viewModelScope.launch { settingsRepo.updateDeleteAfterConvert(b) }
    fun setSpeedLimitKb(limit: Int) = viewModelScope.launch { settingsRepo.updateSpeedLimitKb(limit) }
    fun setClipboardDetectionEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepo.updateClipboardDetection(enabled)
        if (!enabled) _clipboardDetection.value = null
    }
    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        settingsRepo.updateThemeMode(mode)
    }
    fun toggleDayNightMode(isCurrentlyDark: Boolean) = viewModelScope.launch {
        settingsRepo.updateThemeMode(if (isCurrentlyDark) ThemeMode.DAY else ThemeMode.NIGHT)
    }
    fun setGlobalProxy(proxy: ProxyConfig) = viewModelScope.launch {
        settingsRepo.updateGlobalProxy(proxy)
        _proxyFeedback.value = ProxyUiFeedback(
            isDetecting = false,
            statusMessage = "Saved: ${proxy.toDisplayLabel()}"
        )
    }

    fun autoDetectGlobalProxy() {
        viewModelScope.launch {
            _proxyFeedback.value = ProxyUiFeedback(isDetecting = true, statusMessage = "Probing system & local proxy ports...")
            val result = orchestrator.detectAutoProxy()
            if (result.config.isExplicitProxy) {
                settingsRepo.updateGlobalProxy(result.config)
            }
            _proxyFeedback.value = ProxyUiFeedback(
                isDetecting = false,
                statusMessage = result.source
            )
        }
    }

    fun updateYtDlpNightly() {
        if (_ytDlpState.value.isUpdating) return
        viewModelScope.launch {
            _ytDlpState.update {
                it.copy(
                    isUpdating = true,
                    statusMessage = "Checking yt-dlp Nightly release...",
                    isError = false
                )
            }
            val result = orchestrator.updateYtDlpNightly()
            result.onSuccess { res ->
                _ytDlpState.value = YtDlpUiState(
                    activeVersion = res.activeVersion,
                    isUpdating = false,
                    statusMessage = res.statusLabel,
                    isError = false
                )
            }.onFailure { err ->
                val ver = orchestrator.awaitYtDlpVersion()
                _ytDlpState.value = YtDlpUiState(
                    activeVersion = ver,
                    isUpdating = false,
                    statusMessage = err.message ?: "yt-dlp Nightly update failed",
                    isError = true
                )
            }
        }
    }
}
