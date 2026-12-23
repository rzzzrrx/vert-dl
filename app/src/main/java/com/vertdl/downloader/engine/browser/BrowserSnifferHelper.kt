package com.vertdl.downloader.engine.browser

import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.ui.SniffedLink
import java.net.URLEncoder

object BrowserSnifferHelper {

    const val DEFAULT_HOMEPAGE = "https://duckduckgo.com/"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val SNIFF_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "flv", "ts", "m4v",
        "m3u8", "mpd",
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz",
        "apk", "pdf", "iso"
    )

    private val GOFILE_API_CONTENT_REGEX =
        Regex("""^https?://api\.gofile\.io/contents/([A-Za-z0-9_-]+)(?:\?.*)?$""", RegexOption.IGNORE_CASE)

    private val GOFILE_RESERVED_CONTENT_SEGMENTS = setOf(
        "search",
        "createfolder",
        "copy",
        "move",
        "import",
        "restore",
        "recycle",
        "removerecycle",
        "setuprecycle"
    )

    private val MEGA_API_OR_STORAGE_REGEX =
        Regex(
            """^https?://(?:[a-z0-9-]+\.api\.mega(?:\.co)?\.nz/cs\b|[a-z0-9-]+\.userstorage\.mega(?:\.co)?\.nz/dl/)""",
            RegexOption.IGNORE_CASE
        )

    fun buildNavigationUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return DEFAULT_HOMEPAGE
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val looksLikeHost = trimmed.contains('.') &&
            !trimmed.any { it.isWhitespace() } &&
            !trimmed.startsWith('.') &&
            !trimmed.endsWith('.')
        if (looksLikeHost) {
            return "https://$trimmed"
        }
        val encoded = runCatching { URLEncoder.encode(trimmed, "UTF-8") }
            .getOrElse { trimmed.replace(" ", "+") }
        return "https://duckduckgo.com/?q=$encoded"
    }

    fun sanitizeWebViewUserAgent(rawUa: String?): String =
        LinkResolver.sanitizeWebViewUserAgent(rawUa)

    fun isSniffableMediaUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        if (LinkResolver.isGoFileDirectDownloadUrl(trimmed)) return true
        if (LinkResolver.isPixeldrainDirectFileUrl(trimmed)) return true
        val clean = trimmed.substringBefore('?').substringBefore('#').lowercase()
        val lastSegment = clean.substringAfterLast('/', "")
        val ext = lastSegment.substringAfterLast('.', "")
        return ext.isNotEmpty() && ext != lastSegment && ext in SNIFF_EXTENSIONS
    }

    fun isGrabbablePageUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        return LinkResolver.isGoFileUrl(trimmed) ||
            LinkResolver.isMegaUrl(trimmed) ||
            LinkResolver.isPixeldrainUrl(trimmed) ||
            LinkResolver.parseGoogleDriveLink(trimmed) is LinkResolver.Companion.ParsedGoogleDriveTarget.File ||
            LinkResolver.isYtDlpUrl(trimmed)
    }

    fun grabButtonLabel(url: String): String = when {
        LinkResolver.isGoFileUrl(url) -> "Grab GoFile"
        LinkResolver.isMegaUrl(url) -> "Grab Mega"
        LinkResolver.isPixeldrainUrl(url) -> "Grab Pixeldrain"
        LinkResolver.isGoogleDriveUrl(url) -> "Grab Google Drive"
        else -> LinkResolver.detectVideoPlatformLabel(url)?.let { "Grab $it" } ?: "Grab Current Page"
    }

    /**
     * Extracts the canonical `https://gofile.io/d/<id>` share URL from a WebView's
     * background XHR/fetch call to `https://api.gofile.io/contents/<id>`.
     */
    fun extractGoFilePageUrlFromApiRequest(requestUrl: String): String? {
        val match = GOFILE_API_CONTENT_REGEX.find(requestUrl.trim()) ?: return null
        val contentId = match.groupValues[1]
        if (contentId.lowercase() in GOFILE_RESERVED_CONTENT_SEGMENTS) return null
        return "https://gofile.io/d/$contentId"
    }

    /**
     * Returns true when [requestUrl] is a Mega RPC or encrypted userstorage transfer.
     * Raw Mega storage chunks are encrypted without keys, so we sniff the page URL (with `#key`) instead.
     */
    fun isMegaBackgroundRequest(requestUrl: String): Boolean =
        MEGA_API_OR_STORAGE_REGEX.containsMatchIn(requestUrl.trim())

    /**
     * Resolves a WebView `DownloadListener` URL into a downloadable target URL.
     * Mega (and some GoFile flows) trigger `blob:` downloads after JS processing;
     * when that happens, rewrite to the active Mega/GoFile page URL so vert-dl resolves natively.
     */
    fun resolveDownloadListenerTarget(
        downloadUrl: String,
        currentPageUrl: String?
    ): String? {
        val trimmed = downloadUrl.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("blob:", ignoreCase = true)) {
            val page = currentPageUrl?.trim().orEmpty()
            return when {
                LinkResolver.isMegaUrl(page) -> page
                LinkResolver.isGoFileUrl(page) -> page
                LinkResolver.isPixeldrainUrl(page) -> page
                else -> null
            }
        }
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            null
        }
    }

    fun buildSniffedLinkForPage(
        url: String,
        pageTitle: String?,
        headers: Map<String, String>
    ): SniffedLink? {
        val trimmed = url.trim()
        if (LinkResolver.isGoFileUrl(trimmed)) {
            val contentId = LinkResolver.extractGoFileContentId(trimmed) ?: return null
            val cleanTitle = cleanGoFileTitle(pageTitle)
            val displayName = cleanTitle ?: "GoFile ($contentId)"
            return SniffedLink(
                url = trimmed,
                fileName = displayName,
                mimeType = LinkResolver.guessMimeFromFileName(displayName),
                headers = headers
            )
        }
        val megaTarget = LinkResolver.parseMegaLink(trimmed)
        if (megaTarget != null) {
            val cleanTitle = cleanMegaTitle(pageTitle)
            val fallbackName = when (megaTarget) {
                is LinkResolver.Companion.ParsedMegaTarget.File -> "Mega (${megaTarget.fileId})"
                is LinkResolver.Companion.ParsedMegaTarget.Folder -> {
                    if (!megaTarget.targetFileId.isNullOrBlank()) {
                        "Mega (${megaTarget.targetFileId})"
                    } else {
                        "Mega Folder (${megaTarget.folderId})"
                    }
                }
            }
            val displayName = cleanTitle ?: fallbackName
            return SniffedLink(
                url = trimmed,
                fileName = displayName,
                mimeType = LinkResolver.guessMimeFromFileName(displayName),
                headers = headers
            )
        }
        val pixeldrainTarget = LinkResolver.parsePixeldrainLink(trimmed)
        if (pixeldrainTarget != null) {
            val cleanTitle = cleanPixeldrainTitle(pageTitle)
            val fallbackName = when (pixeldrainTarget) {
                is LinkResolver.Companion.ParsedPixeldrainTarget.File -> "Pixeldrain (${pixeldrainTarget.fileId})"
                is LinkResolver.Companion.ParsedPixeldrainTarget.FileList -> "Pixeldrain List (${pixeldrainTarget.listId})"
                is LinkResolver.Companion.ParsedPixeldrainTarget.Filesystem -> "Pixeldrain (${pixeldrainTarget.fsId})"
            }
            val displayName = cleanTitle ?: fallbackName
            return SniffedLink(
                url = trimmed,
                fileName = displayName,
                mimeType = LinkResolver.guessMimeFromFileName(displayName),
                headers = headers
            )
        }
        return null
    }

    fun mergeCookieStrings(primary: String?, secondary: String?): String? {
        val merged = LinkedHashMap<String, String>()
        fun addAll(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split(';').forEach { part ->
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) {
                    val key = trimmed.substring(0, eq).trim()
                    val value = trimmed.substring(eq + 1).trim()
                    if (key.isNotEmpty() && !merged.containsKey(key)) {
                        merged[key] = value
                    }
                }
            }
        }
        addAll(primary)
        addAll(secondary)
        return merged.entries
            .joinToString("; ") { (k, v) -> "$k=$v" }
            .takeIf { it.isNotBlank() }
    }

    private fun cleanGoFileTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(Regex("""\s*[-—|]\s*Gofile.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isBlank() ||
            cleaned.equals("Gofile", ignoreCase = true) ||
            cleaned.equals("Files", ignoreCase = true) ||
            cleaned.startsWith("Gofile —", ignoreCase = true)
        ) {
            return null
        }
        return cleaned
    }

    private fun cleanMegaTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(Regex("""\s*[-—|]\s*MEGA\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isBlank() ||
            cleaned.equals("MEGA", ignoreCase = true) ||
            cleaned.startsWith("MEGA —", ignoreCase = true) ||
            cleaned.startsWith("MEGA -", ignoreCase = true)
        ) {
            return null
        }
        return cleaned
    }

    private fun cleanPixeldrainTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(Regex("""\s*[~—|-]\s*pixeldrain.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isBlank() ||
            cleaned.equals("pixeldrain", ignoreCase = true) ||
            cleaned.startsWith("Cloud storage", ignoreCase = true)
        ) {
            return null
        }
        return cleaned
    }

    /**
     * Injected into WebView pages to track SPA route/hash/title changes (essential for Mega `#key`
     * URLs and GoFile SPA navigation) and discover direct GoFile/Mega/media links in the DOM.
     */
    const val SNIFFER_BRIDGE_JS: String = """
        (function() {
            var bridge = window.VertDlSniffer;
            if (!bridge) return;
            var notifyPage = function() {
                try {
                    bridge.onPageUrlChanged(String(location.href || ''), String(document.title || ''));
                } catch (e) {}
            };
            var scanDom = function() {
                try {
                    var seen = Object.create(null);
                    var count = 0;
                    var emit = function(href, label) {
                        if (!href || count >= 25) return;
                        if (href.indexOf('http://') !== 0 && href.indexOf('https://') !== 0) return;
                        if (seen[href]) return;
                        seen[href] = true;
                        var interesting =
                            /gofile\.io\/(?:d\/|download)/i.test(href) ||
                            /mega(?:\.co)?\.nz\/(?:file|folder|embed)\/[^#]+#[^\s]+/i.test(href) ||
                            /mega(?:\.co)?\.nz\/#F?![^!]+![^\s]+/i.test(href) ||
                            /pixeldrain\.(?:com|net|dev|eu)\/(?:u|l|d|api\/file)\/[A-Za-z0-9_-]+/i.test(href);
                        if (interesting) {
                            count++;
                            bridge.onDiscoveredUrl(href, String(label || '').trim());
                        }
                    };
                    var anchors = document.querySelectorAll('a[href]');
                    for (var i = 0; i < anchors.length && count < 25; i++) {
                        var a = anchors[i];
                        var label = a.getAttribute('download') || a.textContent || a.getAttribute('title') || '';
                        emit(a.href, label);
                    }
                    var mediaNodes = document.querySelectorAll('video[src], audio[src], video source[src], audio source[src]');
                    for (var j = 0; j < mediaNodes.length && count < 25; j++) {
                        var src = mediaNodes[j].src || mediaNodes[j].getAttribute('src') || '';
                        if (src && (src.indexOf('http://') === 0 || src.indexOf('https://') === 0) && !seen[src]) {
                            seen[src] = true;
                            count++;
                            bridge.onDiscoveredUrl(src, document.title || '');
                        }
                    }
                } catch (e) {}
            };
            if (!window.__vertDlSnifferHooked) {
                window.__vertDlSnifferHooked = true;
                var scanTimer = null;
                var scheduleScan = function() {
                    if (scanTimer) clearTimeout(scanTimer);
                    scanTimer = setTimeout(function() {
                        notifyPage();
                        scanDom();
                    }, 400);
                };
                var wrapHistory = function(name) {
                    var orig = history[name];
                    if (typeof orig !== 'function') return;
                    history[name] = function() {
                        var res = orig.apply(this, arguments);
                        scheduleScan();
                        return res;
                    };
                };
                wrapHistory('pushState');
                wrapHistory('replaceState');
                window.addEventListener('popstate', scheduleScan);
                window.addEventListener('hashchange', scheduleScan);
                if (typeof MutationObserver !== 'undefined') {
                    var titleEl = document.querySelector('title');
                    if (titleEl) {
                        new MutationObserver(notifyPage).observe(titleEl, { childList: true, characterData: true, subtree: true });
                    }
                    if (document.body) {
                        new MutationObserver(scheduleScan).observe(document.body, { childList: true, subtree: true });
                    }
                }
            }
            notifyPage();
            scanDom();
        })();
    """
}
