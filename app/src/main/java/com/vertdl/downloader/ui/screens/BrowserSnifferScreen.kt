package com.vertdl.downloader.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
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

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserSnifferScreen(
    sniffedLinks: List<SniffedLink>,
    onSniffedLink: (SniffedLink) -> Unit,
    onClearSniffed: () -> Unit,
    onGrabUrl: (url: String, headers: Map<String, String>) -> Unit
) {
    var addressText by remember { mutableStateOf("https://gofile.io/") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showSniffSheet by remember { mutableStateOf(false) }
    var adBlockEnabled by remember { mutableStateOf(true) }
    var blockedCount by remember { mutableIntStateOf(0) }
    val currentPageUrlRef = remember { AtomicReference("https://gofile.io/") }
    val cachedUserAgentRef = remember { AtomicReference<String?>(null) }

    fun collectCookiesForUrl(url: String): String? {
        val primary = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        val secondary = if (LinkResolver.isGoFileUrl(url) || LinkResolver.isGoFileDirectDownloadUrl(url)) {
            runCatching { CookieManager.getInstance().getCookie("https://gofile.io/") }.getOrNull()
        } else {
            null
        }
        return BrowserSnifferHelper.mergeCookieStrings(primary, secondary)
    }

    fun buildHeadersForUrl(
        url: String,
        explicitReferer: String? = null,
        explicitUa: String? = null
    ): Map<String, String> {
        val cookie = collectCookiesForUrl(url)
        val ua = explicitUa?.takeIf { it.isNotBlank() } ?: cachedUserAgentRef.get()
        val referer = explicitReferer?.takeIf { it.isNotBlank() }
            ?: when {
                LinkResolver.isGoFileUrl(url) || LinkResolver.isGoFileDirectDownloadUrl(url) -> "https://gofile.io/"
                LinkResolver.isMegaUrl(url) -> "https://mega.nz/"
                else -> currentPageUrlRef.get()?.takeIf { it.startsWith("http", ignoreCase = true) }
            }
        return buildMap {
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
            if (!referer.isNullOrBlank()) put("Referer", referer)
            if (!ua.isNullOrBlank()) put("User-Agent", ua)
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

    fun navigateTo(raw: String) {
        val trimmed = raw.trim()
        val url = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://duckduckgo.com/?q=${trimmed.replace(" ", "+")}"
        }
        addressText = url
        currentPageUrlRef.set(url)
        webViewRef?.loadUrl(url)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Address bar + navigation controls
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { webViewRef?.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                        IconButton(onClick = { webViewRef?.goForward() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                        }
                        OutlinedTextField(
                            value = addressText,
                            onValueChange = { addressText = it },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { navigateTo(addressText) }),
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Enter URL or media link") }
                        )
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload")
                        }
                    }

                    // Quick source shortcuts + AdBlock toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = adBlockEnabled,
                            onClick = {
                                adBlockEnabled = !adBlockEnabled
                                webViewRef?.reload()
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Shield,
                                    contentDescription = "AdBlock",
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(if (adBlockEnabled) "AdBlock ($blockedCount)" else "AdBlock OFF")
                            }
                        )
                        if (BrowserSnifferHelper.isGrabbablePageUrl(addressText)) {
                            AssistChip(
                                onClick = {
                                    val targetUrl = webViewRef?.url?.takeIf { it.isNotBlank() } ?: addressText
                                    val cookie = BrowserSnifferHelper.mergeCookieStrings(
                                        YtDlpEngine.collectWebViewCookiesForUrl(targetUrl),
                                        collectCookiesForUrl(targetUrl)
                                    )
                                    val ua = webViewRef?.settings?.userAgentString ?: cachedUserAgentRef.get()
                                    val pageHeaders = buildMap {
                                        if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                                        if (!ua.isNullOrBlank()) put("User-Agent", ua)
                                        if (targetUrl.startsWith("http", ignoreCase = true)) put("Referer", targetUrl)
                                    }
                                    onGrabUrl(targetUrl, pageHeaders)
                                },
                                leadingIcon = { Icon(Icons.Default.Download, null) },
                                label = { Text(BrowserSnifferHelper.grabButtonLabel(addressText)) }
                            )
                        }
                        AssistChip(
                            onClick = { navigateTo("https://m.youtube.com/shorts") },
                            label = { Text("YT Shorts") }
                        )
                        AssistChip(
                            onClick = { navigateTo("https://www.tiktok.com/") },
                            label = { Text("TikTok") }
                        )
                        AssistChip(
                            onClick = { navigateTo("https://www.instagram.com/reels/") },
                            label = { Text("Instagram") }
                        )
                        AssistChip(
                            onClick = { navigateTo("https://m.facebook.com/reel/") },
                            label = { Text("Facebook") }
                        )
                        AssistChip(
                            onClick = { navigateTo("https://gofile.io/") },
                            label = { Text("GoFile.io") }
                        )
                        AssistChip(
                            onClick = { navigateTo("https://mega.nz/") },
                            label = { Text("Mega.nz") }
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        cachedUserAgentRef.set(settings.userAgentString)
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                        val webViewInstance = this
                        addJavascriptInterface(
                            VertDlSnifferBridge(
                                onPageUrlChangedCallback = { pageUrl, pageTitle ->
                                    if (pageUrl.startsWith("http://", ignoreCase = true) ||
                                        pageUrl.startsWith("https://", ignoreCase = true)
                                    ) {
                                        currentPageUrlRef.set(pageUrl)
                                        webViewInstance.post { addressText = pageUrl }
                                        sniffPageIfSupported(pageUrl, pageTitle)
                                    }
                                },
                                onDiscoveredUrlCallback = { discoveredUrl, label ->
                                    if (LinkResolver.isGoFileUrl(discoveredUrl) || LinkResolver.isMegaUrl(discoveredUrl)) {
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
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                if (!url.isNullOrBlank()) {
                                    addressText = url
                                    currentPageUrlRef.set(url)
                                    sniffPageIfSupported(url, view?.title)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                super.doUpdateVisitedHistory(view, url, isReload)
                                if (!url.isNullOrBlank() && url.startsWith("http", ignoreCase = true)) {
                                    addressText = url
                                    currentPageUrlRef.set(url)
                                    sniffPageIfSupported(url, view?.title)
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank() && url.startsWith("http", ignoreCase = true)) {
                                    currentPageUrlRef.set(url)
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
                                        val name = LinkResolver.extractFileName(null, reqUrl, null)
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

                        loadUrl(addressText)
                        webViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }

        // Calm floating media sniffer button
        ExtendedFloatingActionButton(
            onClick = { showSniffSheet = true },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(16.dp),
            icon = {
                BadgedBox(
                    badge = {
                        if (sniffedLinks.isNotEmpty()) {
                            Badge { Text("${sniffedLinks.size}") }
                        }
                    }
                ) {
                    Icon(Icons.Default.Radar, contentDescription = "Sniffed Media")
                }
            },
            text = { Text("Sniffed") },
            modifier = Modifier
                .align(Alignment.BottomStart)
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
                        text = "Captured Media Links (${sniffedLinks.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (sniffedLinks.isNotEmpty()) {
                        TextButton(onClick = onClearSniffed) {
                            Text("Clear")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (sniffedLinks.isEmpty()) {
                    Text(
                        text = "Browse YouTube Shorts, TikTok, Instagram, Facebook, Mega, or GoFile. Tap Grab above for reels/videos, or pick detected streams here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 28.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(340.dp)) {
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
                }
            }
        }
    }
}
