package com.vertdl.downloader.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.vertdl.downloader.engine.browser.AdBlocker
import com.vertdl.downloader.engine.browser.BrowserSnifferHelper
import com.vertdl.downloader.engine.protocol.YtDlpEngine
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.ui.SniffedLink
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

private class VertDlSnifferBridge(
    private val onPageUrlChangedCallback: (url: String, title: String) -> Unit,
    private val onDiscoveredUrlCallback: (url: String, label: String) -> Unit
) {
    @JavascriptInterface
    fun onPageUrlChanged(url: String?, title: String?) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isNotEmpty()) {
            onPageUrlChangedCallback(safeUrl, title?.trim().orEmpty())
        }
    }

    @JavascriptInterface
    fun onDiscoveredUrl(url: String?, label: String?) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isNotEmpty()) {
            onDiscoveredUrlCallback(safeUrl, label?.trim().orEmpty())
        }
    }
}

/**
 * Address bar input. Focusing it selects the whole URL, so typing or pasting replaces it. While
 * focused, page events don't overwrite what the user typed; leaving it shows the page URL again.
 */
@Composable
internal fun BrowserAddressField(
    url: String,
    focused: Boolean,
    onFocusedChange: (Boolean) -> Unit,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editValue by remember { mutableStateOf(TextFieldValue(url)) }
    val clipboardManager = LocalClipboardManager.current
    val shownValue = if (focused) editValue else TextFieldValue(url)

    LaunchedEffect(focused) {
        // Runs after the tap that gave focus has placed its cursor, which would drop the selection
        if (focused) editValue = editValue.copy(selection = TextRange(0, editValue.text.length))
    }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (shownValue.text.isBlank()) {
                Text(
                    text = "Search DuckDuckGo or URL",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = shownValue,
                onValueChange = { if (focused) editValue = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSubmit(editValue.text) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state ->
                        if (state.isFocused != focused) {
                            if (state.isFocused) editValue = TextFieldValue(url, TextRange(0, url.length))
                            onFocusedChange(state.isFocused)
                        }
                    }
            )
        }
        if (focused) {
            IconButton(
                onClick = {
                    clipboardManager.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { pasted ->
                        editValue = TextFieldValue(pasted, TextRange(pasted.length))
                    }
                },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = "Replace with copied link",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun BrowserSnifferScreen(
    initialUrl: String = BrowserSnifferHelper.DEFAULT_HOMEPAGE,
    onUrlChanged: (String) -> Unit = {},
    sniffedLinks: List<SniffedLink>,
    onSniffedLink: (SniffedLink) -> Unit,
    onClearSniffed: () -> Unit,
    onGrabUrl: (url: String, headers: Map<String, String>) -> Unit
) {
    val startUrl = remember(initialUrl) {
        initialUrl.trim().takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: BrowserSnifferHelper.DEFAULT_HOMEPAGE
    }
    var addressText by remember { mutableStateOf(startUrl) }
    var addressFocused by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showSniffSheet by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var adBlockEnabled by remember { mutableStateOf(true) }
    var desktopMode by remember { mutableStateOf(false) }
    var blockedCount by remember { mutableIntStateOf(0) }

    val currentPageUrlRef = remember { AtomicReference(startUrl) }
    val defaultMobileUaRef = remember { AtomicReference<String?>(null) }
    val cachedUserAgentRef = remember { AtomicReference<String?>(null) }
    val focusManager = LocalFocusManager.current
    val clipboardManager = LocalClipboardManager.current

    fun flushCookiesQuietly() {
        runCatching { CookieManager.getInstance().flush() }
    }

    fun collectCookiesForUrl(url: String): String? {
        flushCookiesQuietly()
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
        val primary = runCatching { cm.getCookie(url) }.getOrNull()
        val secondary = when {
            LinkResolver.isGoFileUrl(url) || LinkResolver.isGoFileDirectDownloadUrl(url) ->
                runCatching { cm.getCookie("https://gofile.io/") }.getOrNull()
            LinkResolver.isPixeldrainUrl(url) -> {
                val host = LinkResolver.extractNormalizedHost(url) ?: "pixeldrain.com"
                val rootCookie = runCatching { cm.getCookie("https://$host/") }.getOrNull()
                val viewerCookie = LinkResolver.buildPixeldrainViewerUrl(url)?.let { viewer ->
                    runCatching { cm.getCookie(viewer) }.getOrNull()
                }
                BrowserSnifferHelper.mergeCookieStrings(viewerCookie, rootCookie)
            }
            else -> null
        }
        return BrowserSnifferHelper.mergeCookieStrings(primary, secondary)
    }

    fun buildHeadersForUrl(
        url: String,
        explicitReferer: String? = null,
        explicitUa: String? = null
    ): Map<String, String> {
        val cookie = BrowserSnifferHelper.mergeCookieStrings(
            collectCookiesForUrl(url),
            YtDlpEngine.collectWebViewCookiesForUrl(url)
        )
        val ua = BrowserSnifferHelper.sanitizeWebViewUserAgent(
            explicitUa?.takeIf { it.isNotBlank() } ?: cachedUserAgentRef.get()
        )

        val pixeldrainTarget = LinkResolver.parsePixeldrainLink(url)
        if (pixeldrainTarget != null) {
            val refPath = when (pixeldrainTarget) {
                is LinkResolver.Companion.ParsedPixeldrainTarget.File -> "/u/${pixeldrainTarget.fileId}"
                is LinkResolver.Companion.ParsedPixeldrainTarget.FileList -> "/l/${pixeldrainTarget.listId}"
                is LinkResolver.Companion.ParsedPixeldrainTarget.Filesystem -> "/d/${pixeldrainTarget.fsId}"
            }
            return LinkResolver.buildPixeldrainHeaders(
                host = pixeldrainTarget.host,
                refererPath = refPath,
                userAgent = ua,
                cookie = cookie,
                isApiMetadata = false
            )
        }

        val referer = explicitReferer?.takeIf { it.isNotBlank() }
            ?: when {
                LinkResolver.isGoFileUrl(url) || LinkResolver.isGoFileDirectDownloadUrl(url) -> "https://gofile.io/"
                LinkResolver.isMegaUrl(url) -> "https://mega.nz/"
                else -> currentPageUrlRef.get()?.takeIf { it.startsWith("http", ignoreCase = true) }
            }
        return buildMap {
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
            if (!referer.isNullOrBlank()) put("Referer", referer)
            if (ua.isNotBlank()) put("User-Agent", ua)
        }
    }

    fun sniffPageIfSupported(url: String?, title: String?) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.isEmpty()) return
        val headers = buildHeadersForUrl(safeUrl, explicitReferer = safeUrl)
        BrowserSnifferHelper.buildSniffedLinkForPage(safeUrl, title, headers)?.let { link ->
            onSniffedLink(link)
        }
    }

    fun updateNavigationState(view: WebView?, url: String?) {
        val safeUrl = url?.trim().orEmpty()
        if (safeUrl.startsWith("http://", ignoreCase = true) ||
            safeUrl.startsWith("https://", ignoreCase = true)
        ) {
            addressText = safeUrl
            currentPageUrlRef.set(safeUrl)
            onUrlChanged(safeUrl)
        }
        canGoBack = view?.canGoBack() == true
        canGoForward = view?.canGoForward() == true
    }

    fun navigateTo(raw: String) {
        val url = BrowserSnifferHelper.buildNavigationUrl(raw)
        focusManager.clearFocus()
        addressText = url
        currentPageUrlRef.set(url)
        onUrlChanged(url)
        webViewRef?.loadUrl(url)
    }

    fun grabCurrentPage() {
        val targetUrl = webViewRef?.url?.takeIf { it.isNotBlank() }
            ?: currentPageUrlRef.get()
            ?: addressText
        val headers = buildHeadersForUrl(
            url = targetUrl,
            explicitReferer = targetUrl,
            explicitUa = webViewRef?.settings?.userAgentString
        )
        onGrabUrl(targetUrl, headers)
    }

    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.onPause()
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    val isCurrentPageGrabbable = BrowserSnifferHelper.isGrabbablePageUrl(addressText)
    val isLoading = loadProgress in 1..99
    val captureBadgeCount = sniffedLinks.size + if (
        isCurrentPageGrabbable && sniffedLinks.none { it.url == addressText }
    ) 1 else 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Single sleek 1DM-style top navigation & DuckDuckGo search bar (no extra chip/tab strip)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { webViewRef?.goBack() },
                            enabled = canGoBack,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        IconButton(
                            onClick = { navigateTo(BrowserSnifferHelper.DEFAULT_HOMEPAGE) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Default.Home,
                                contentDescription = "DuckDuckGo Home",
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Compact pill address / DuckDuckGo search bar
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (!addressFocused && addressText.startsWith("https://", ignoreCase = true)) {
                                        Icons.Default.Lock
                                    } else {
                                        Icons.Default.Search
                                    },
                                    contentDescription = null,
                                    tint = if (!addressFocused && addressText.startsWith("https://", ignoreCase = true)) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                BrowserAddressField(
                                    url = addressText,
                                    focused = addressFocused,
                                    onFocusedChange = { addressFocused = it },
                                    onSubmit = { navigateTo(it) },
                                    modifier = Modifier.weight(1f)
                                )
                                if (!addressFocused) {
                                    IconButton(
                                        onClick = {
                                            if (isLoading) {
                                                webViewRef?.stopLoading()
                                                loadProgress = 100
                                            } else {
                                                webViewRef?.reload()
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isLoading) Icons.Default.Close else Icons.Default.Refresh,
                                            contentDescription = if (isLoading) "Stop" else "Reload",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                adBlockEnabled = !adBlockEnabled
                                webViewRef?.reload()
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = if (adBlockEnabled) "AdBlock ON ($blockedCount blocked)" else "AdBlock OFF",
                                tint = if (adBlockEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Browser Menu",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Forward") },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                                    },
                                    enabled = canGoForward,
                                    onClick = {
                                        showOverflowMenu = false
                                        webViewRef?.goForward()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (desktopMode) "Mobile Site" else "Desktop Site") },
                                    leadingIcon = {
                                        Icon(Icons.Default.DesktopWindows, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        desktopMode = !desktopMode
                                        webViewRef?.let { wv ->
                                            val nextUa = if (desktopMode) {
                                                BrowserSnifferHelper.DESKTOP_USER_AGENT
                                            } else {
                                                defaultMobileUaRef.get()
                                                    ?: BrowserSnifferHelper.sanitizeWebViewUserAgent(null)
                                            }
                                            wv.settings.userAgentString = nextUa
                                            cachedUserAgentRef.set(nextUa)
                                            wv.reload()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy Page URL") },
                                    leadingIcon = {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null)
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        val copyTarget = webViewRef?.url?.takeIf { it.isNotBlank() } ?: addressText
                                        clipboardManager.setText(AnnotatedString(copyTarget))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear Captured (${sniffedLinks.size})") },
                                    leadingIcon = {
                                        Icon(Icons.Default.DeleteSweep, contentDescription = null)
                                    },
                                    enabled = sniffedLinks.isNotEmpty(),
                                    onClick = {
                                        showOverflowMenu = false
                                        onClearSniffed()
                                    }
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                }
            }

            if (isLoading) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            }

            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.mediaPlaybackRequiresUserGesture = true
                        settings.allowContentAccess = true
                        settings.allowFileAccess = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(true)

                        val cleanMobileUa = BrowserSnifferHelper.sanitizeWebViewUserAgent(settings.userAgentString)
                        defaultMobileUaRef.set(cleanMobileUa)
                        settings.userAgentString = cleanMobileUa
                        cachedUserAgentRef.set(cleanMobileUa)

                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        setOnTouchListener { _, event ->
                            // Tapping the page leaves the address bar, like in any other browser
                            if (event.actionMasked == MotionEvent.ACTION_DOWN && addressFocused) {
                                focusManager.clearFocus()
                            }
                            false
                        }

                        val webViewInstance = this
                        addJavascriptInterface(
                            VertDlSnifferBridge(
                                onPageUrlChangedCallback = { pageUrl, pageTitle ->
                                    if (pageUrl.startsWith("http://", ignoreCase = true) ||
                                        pageUrl.startsWith("https://", ignoreCase = true)
                                    ) {
                                        currentPageUrlRef.set(pageUrl)
                                        webViewInstance.post { updateNavigationState(webViewInstance, pageUrl) }
                                        sniffPageIfSupported(pageUrl, pageTitle)
                                    }
                                },
                                onDiscoveredUrlCallback = { discoveredUrl, label ->
                                    if (LinkResolver.isGoFileUrl(discoveredUrl) ||
                                        LinkResolver.isMegaUrl(discoveredUrl) ||
                                        LinkResolver.isPixeldrainUrl(discoveredUrl)
                                    ) {
                                        sniffPageIfSupported(discoveredUrl, label)
                                    } else if (BrowserSnifferHelper.isSniffableMediaUrl(discoveredUrl)) {
                                        val headers = buildHeadersForUrl(discoveredUrl)
                                        val fallbackName = LinkResolver.extractFileName(null, discoveredUrl, null)
                                        val displayName = label.takeIf {
                                            it.isNotBlank() && it.length <= 140 && !it.contains('\n')
                                        } ?: fallbackName
                                        onSniffedLink(
                                            SniffedLink(
                                                url = discoveredUrl,
                                                fileName = displayName,
                                                mimeType = LinkResolver.guessMimeFromFileName(displayName)
                                                    ?: LinkResolver.guessMimeFromFileName(fallbackName),
                                                headers = headers
                                            )
                                        )
                                    }
                                }
                            ),
                            "VertDlSniffer"
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }

                            override fun onCreateWindow(
                                view: WebView?,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message?
                            ): Boolean {
                                if (!isUserGesture && adBlockEnabled) {
                                    blockedCount++
                                    return false
                                }
                                val parent = view ?: return false
                                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

                                // Route legitimate target="_blank" / window.open clicks into the single tab
                                val tempWebView = WebView(parent.context)
                                var handled = false
                                fun handlePopupTarget(rawUrl: String?) {
                                    if (handled) return
                                    val popupUrl = rawUrl?.trim().orEmpty()
                                    if (popupUrl.isEmpty() || popupUrl.equals("about:blank", ignoreCase = true)) return
                                    handled = true
                                    tempWebView.stopLoading()
                                    parent.post { runCatching { tempWebView.destroy() } }
                                    if (!popupUrl.startsWith("http://", ignoreCase = true) &&
                                        !popupUrl.startsWith("https://", ignoreCase = true)
                                    ) {
                                        return
                                    }
                                    if (adBlockEnabled && AdBlocker.shouldBlock(popupUrl, isMainFrame = true)) {
                                        blockedCount++
                                        return
                                    }
                                    if (LinkResolver.isPixeldrainDirectFileUrl(popupUrl)) {
                                        onGrabUrl(popupUrl, buildHeadersForUrl(popupUrl))
                                    } else {
                                        navigateTo(popupUrl)
                                    }
                                }

                                tempWebView.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        popupView: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        handlePopupTarget(request?.url?.toString())
                                        return true
                                    }

                                    override fun onPageStarted(
                                        popupView: WebView?,
                                        url: String?,
                                        favicon: Bitmap?
                                    ) {
                                        handlePopupTarget(url)
                                    }
                                }
                                transport.webView = tempWebView
                                resultMsg.sendToTarget()
                                return true
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                updateNavigationState(view, url)
                                if (!url.isNullOrBlank()) {
                                    sniffPageIfSupported(url, view?.title)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                updateNavigationState(view, url)
                                if (!url.isNullOrBlank() && url.startsWith("http", ignoreCase = true)) {
                                    sniffPageIfSupported(url, view?.title)
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                updateNavigationState(view, url)
                                if (!url.isNullOrBlank() && url.startsWith("http", ignoreCase = true)) {
                                    sniffPageIfSupported(url, view?.title)
                                }
                                view?.evaluateJavascript(BrowserSnifferHelper.SNIFFER_BRIDGE_JS, null)
                                if (adBlockEnabled) {
                                    view?.evaluateJavascript(AdBlocker.COSMETIC_ADBLOCK_JS, null)
                                }
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val targetUrl = request?.url?.toString() ?: return false
                                if (!targetUrl.startsWith("http://", ignoreCase = true) &&
                                    !targetUrl.startsWith("https://", ignoreCase = true)
                                ) {
                                    if (adBlockEnabled) blockedCount++
                                    return true
                                }
                                if (adBlockEnabled && AdBlocker.shouldBlock(targetUrl, isMainFrame = request.isForMainFrame)) {
                                    blockedCount++
                                    return true
                                }

                                // Prevent Pixeldrain HTTP 403 hotlink_detected on direct API clicks or external referers
                                if (request.isForMainFrame && LinkResolver.isPixeldrainUrl(targetUrl)) {
                                    if (LinkResolver.isPixeldrainDirectFileUrl(targetUrl)) {
                                        val headers = buildHeadersForUrl(
                                            url = targetUrl,
                                            explicitUa = view?.settings?.userAgentString
                                        )
                                        onGrabUrl(targetUrl, headers)
                                        return true
                                    }
                                    val currentHost = currentPageUrlRef.get()?.let { LinkResolver.extractNormalizedHost(it) }
                                    if (!LinkResolver.isPixeldrainHost(currentHost)) {
                                        // Direct load clears external Referer (e.g. DuckDuckGo/forums) cleanly
                                        updateNavigationState(view, targetUrl)
                                        view?.loadUrl(targetUrl)
                                        return true
                                    }
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString()
                                if (!reqUrl.isNullOrBlank()) {
                                    if (adBlockEnabled && AdBlocker.shouldBlock(reqUrl, isMainFrame = request.isForMainFrame)) {
                                        view?.post { blockedCount++ }
                                        return WebResourceResponse(
                                            "text/plain",
                                            "utf-8",
                                            ByteArrayInputStream(ByteArray(0))
                                        )
                                    }
                                    if (BrowserSnifferHelper.isSniffableMediaUrl(reqUrl)) {
                                        val headers = buildHeadersForUrl(
                                            url = reqUrl,
                                            explicitReferer = request.requestHeaders?.get("Referer"),
                                            explicitUa = request.requestHeaders?.get("User-Agent")
                                        )
                                        val name = if (LinkResolver.isPixeldrainDirectFileUrl(reqUrl)) {
                                            val parsed = LinkResolver.parsePixeldrainLink(reqUrl) as? LinkResolver.Companion.ParsedPixeldrainTarget.File
                                            parsed?.let { "Pixeldrain (${it.fileId})" }
                                                ?: LinkResolver.extractFileName(null, reqUrl, null)
                                        } else {
                                            LinkResolver.extractFileName(null, reqUrl, null)
                                        }
                                        onSniffedLink(
                                            SniffedLink(
                                                url = reqUrl,
                                                fileName = name,
                                                mimeType = LinkResolver.guessMimeFromFileName(name),
                                                headers = headers
                                            )
                                        )
                                    } else {
                                        val goFilePage = BrowserSnifferHelper.extractGoFilePageUrlFromApiRequest(reqUrl)
                                        if (goFilePage != null) {
                                            sniffPageIfSupported(goFilePage, null)
                                        } else if (BrowserSnifferHelper.isMegaBackgroundRequest(reqUrl)) {
                                            view?.post {
                                                val pageUrl = view.url?.takeIf { it.isNotBlank() }
                                                    ?: currentPageUrlRef.get()
                                                sniffPageIfSupported(pageUrl, view.title)
                                            }
                                        }
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }

                        setDownloadListener(
                            DownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                                val currentPage = webViewRef?.url?.takeIf { it.isNotBlank() }
                                    ?: currentPageUrlRef.get()
                                    ?: addressText
                                val targetUrl = BrowserSnifferHelper.resolveDownloadListenerTarget(
                                    downloadUrl = url,
                                    currentPageUrl = currentPage
                                ) ?: return@DownloadListener

                                if (targetUrl != url) {
                                    val headers = buildHeadersForUrl(
                                        url = targetUrl,
                                        explicitReferer = targetUrl,
                                        explicitUa = userAgent
                                    )
                                    BrowserSnifferHelper.buildSniffedLinkForPage(
                                        url = targetUrl,
                                        pageTitle = webViewRef?.title,
                                        headers = headers
                                    )?.let { onSniffedLink(it) }
                                    onGrabUrl(targetUrl, headers)
                                } else {
                                    val headers = buildHeadersForUrl(
                                        url = targetUrl,
                                        explicitUa = userAgent
                                    )
                                    val name = LinkResolver.extractFileName(contentDisposition, targetUrl, mimetype)
                                    onSniffedLink(
                                        SniffedLink(
                                            url = targetUrl,
                                            fileName = name,
                                            mimeType = mimetype ?: LinkResolver.guessMimeFromFileName(name),
                                            headers = headers
                                        )
                                    )
                                    onGrabUrl(targetUrl, headers)
                                }
                            }
                        )

                        loadUrl(startUrl)
                        webViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }

        // 1DM-style floating media & download capture badge button
        ExtendedFloatingActionButton(
            onClick = { showSniffSheet = true },
            containerColor = if (captureBadgeCount > 0) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            contentColor = if (captureBadgeCount > 0) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
            shape = RoundedCornerShape(16.dp),
            icon = {
                BadgedBox(
                    badge = {
                        if (captureBadgeCount > 0) {
                            Badge { Text("$captureBadgeCount") }
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (isCurrentPageGrabbable) Icons.Default.Download else Icons.Default.Radar,
                        contentDescription = "Captured Media"
                    )
                }
            },
            text = {
                Text(if (isCurrentPageGrabbable) "Grab" else "Captured")
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        )
    }

    if (showSniffSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSniffSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Captured Downloads (${sniffedLinks.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (sniffedLinks.isNotEmpty()) {
                        TextButton(onClick = onClearSniffed) {
                            Text("Clear")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                if (isCurrentPageGrabbable) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showSniffSheet = false
                                grabCurrentPage()
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = BrowserSnifferHelper.grabButtonLabel(addressText),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = addressText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Grab Page",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                if (sniffedLinks.isEmpty() && !isCurrentPageGrabbable) {
                    Text(
                        text = "Search on DuckDuckGo or open any media/file page. Direct downloads open automatically, and detected videos/files appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 28.dp)
                    )
                } else if (sniffedLinks.isNotEmpty()) {
                    LazyColumn(modifier = Modifier.height(320.dp)) {
                        items(sniffedLinks, key = { it.url }) { item ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        item.fileName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        item.url,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingContent = {
                                    Icon(Icons.Default.Download, contentDescription = "Grab")
                                },
                                modifier = Modifier.clickable {
                                    showSniffSheet = false
                                    onGrabUrl(item.url, item.headers)
                                }
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}
