package com.vertdl.downloader.engine.resolver

import com.vertdl.downloader.data.model.DownloadCategory
import com.vertdl.downloader.data.model.ProxyConfig
import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.data.model.StreamQualityOption
import com.vertdl.downloader.data.settings.AppSettings
import com.vertdl.downloader.engine.FailureCategory
import com.vertdl.downloader.engine.LinkResolutionException
import com.vertdl.downloader.engine.download.ChunkHttpException
import com.vertdl.downloader.engine.download.SegmentedDownloadEngine
import com.vertdl.downloader.engine.protocol.DashParser
import com.vertdl.downloader.engine.protocol.FtpDownloadEngine
import com.vertdl.downloader.engine.protocol.HlsParser
import com.vertdl.downloader.engine.protocol.YtDlpEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

data class ResolvedMedia(
    val originalUrl: String,
    val directUrl: String,
    val fileName: String,
    val totalBytes: Long,
    val supportsRange: Boolean,
    val mimeType: String?,
    val headers: Map<String, String>,
    val sourceType: SourceType,
    val megaKeyHex: String? = null,
    val megaNonceHex: String? = null,
    val availableQualities: List<StreamQualityOption> = emptyList(),
    val isLiveStream: Boolean = false
)

class LinkResolver(
    private val httpClient: OkHttpClient,
    private val ftpEngine: FtpDownloadEngine = FtpDownloadEngine(),
    private val goFileTokenProvider: GoFileWebsiteTokenProvider = FallbackGoFileWebsiteTokenProvider(),
    private val goFileApiBaseUrl: String = "https://api.gofile.io",
    private val megaApiUrl: String = DEFAULT_MEGA_API_URL,
    private val cookieProvider: (String) -> String? = { null },
    private val pixeldrainApiBaseUrlOverride: String? = null,
    private val googleDriveDownloadUrl: String = "https://drive.usercontent.google.com/download"
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolve(
        url: String,
        password: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String = AppSettings.DEFAULT_USER_AGENT,
        includePlaylist: Boolean = false,
        httpClientOverride: OkHttpClient? = null,
        proxyConfig: ProxyConfig? = null
    ): List<ResolvedMedia> = withContext(Dispatchers.IO) {
        val activeClient = httpClientOverride ?: httpClient
        val trimmed = url.trim()
        when (detectSourceType(trimmed)) {
            SourceType.MEGA -> resolveMega(trimmed, userAgent, activeClient)
            SourceType.GOFILE -> resolveGoFile(trimmed, password, customHeaders, userAgent, activeClient)
            SourceType.PIXELDRAIN -> resolvePixeldrain(trimmed, customHeaders, userAgent, activeClient)
            SourceType.GDRIVE -> listOf(resolveGoogleDrive(trimmed, customHeaders, userAgent, activeClient))
            SourceType.FTP -> listOf(resolveFtp(trimmed, proxyConfig))
            SourceType.HLS -> listOf(resolveHls(trimmed, customHeaders, userAgent, activeClient))
            SourceType.DASH -> listOf(resolveDash(trimmed, customHeaders, userAgent, activeClient))
            SourceType.YTDLP -> listOf(buildYtDlpResolvedMedia(trimmed))
            SourceType.DIRECT -> listOf(resolveDirect(trimmed, customHeaders, userAgent, activeClient))
        }
    }

    fun detectSourceType(url: String): SourceType {
        val trimmed = url.trim()
        val pathOnly = trimmed.substringBefore('?').substringBefore('#').lowercase()
        return when {
            trimmed.startsWith("ftp://", ignoreCase = true) -> SourceType.FTP
            Companion.isMegaUrl(trimmed) -> SourceType.MEGA
            Companion.isGoFileUrl(trimmed) -> SourceType.GOFILE
            Companion.isPixeldrainUrl(trimmed) -> SourceType.PIXELDRAIN
            Companion.isGoogleDriveUrl(trimmed) -> SourceType.GDRIVE
            isYtDlpUrl(trimmed) -> SourceType.YTDLP
            pathOnly.endsWith(".m3u8") -> SourceType.HLS
            pathOnly.endsWith(".mpd") -> SourceType.DASH
            else -> SourceType.DIRECT
        }
    }

    private suspend fun resolveFtp(url: String, proxyConfig: ProxyConfig? = null): ResolvedMedia {
        val target = FtpDownloadEngine.parseFtpUrl(url)
        val size = runCatching { ftpEngine.probeSize(url, proxyConfig) }.getOrDefault(-1L)
        return ResolvedMedia(
            originalUrl = url,
            directUrl = url,
            fileName = sanitizeFileName(target.fileName),
            totalBytes = size,
            supportsRange = true,
            mimeType = guessMimeFromFileName(target.fileName),
            headers = emptyMap(),
            sourceType = SourceType.FTP
        )
    }

    private fun resolveHls(
        url: String,
        customHeaders: Map<String, String>,
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): ResolvedMedia {
        val headers = buildMap {
            put("User-Agent", userAgent)
            putAll(customHeaders)
        }
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val text = activeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw ChunkHttpException(resp.code, SegmentedDownloadEngine.parseRetryAfterMs(resp.header("Retry-After")), "HTTP ${resp.code} fetching HLS playlist")
            }
            resp.body?.string() ?: throw IOException("Empty HLS playlist")
        }
        val qualities = if (HlsParser.isMasterPlaylist(text)) {
            HlsParser.parseMasterPlaylist(url, text)
        } else {
            emptyList()
        }
        val firstMediaUrl = qualities.firstOrNull()?.url ?: url
        val mediaText = if (firstMediaUrl == url) {
            text
        } else {
            val mReq = Request.Builder().url(firstMediaUrl).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            activeClient.newCall(mReq).execute().use { it.body?.string().orEmpty() }
        }
        val isLive = mediaText.isNotBlank() && HlsParser.parseMediaPlaylist(firstMediaUrl, mediaText).isLive
        val baseName = extractFileName(null, url, "video/mp4")
            .substringBeforeLast('.')
            .ifBlank { "hls_stream_${System.currentTimeMillis()}" }
        val ext = if (isLive) "ts" else "mp4"
        return ResolvedMedia(
            originalUrl = url,
            directUrl = firstMediaUrl,
            fileName = sanitizeFileName("$baseName.$ext"),
            totalBytes = -1L,
            supportsRange = false,
            mimeType = if (isLive) "video/mp2t" else "video/mp4",
            headers = headers,
            sourceType = SourceType.HLS,
            availableQualities = qualities,
            isLiveStream = isLive
        )
    }

    private fun resolveDash(
        url: String,
        customHeaders: Map<String, String>,
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): ResolvedMedia {
        val headers = buildMap {
            put("User-Agent", userAgent)
            putAll(customHeaders)
        }
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val xmlText = activeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw ChunkHttpException(resp.code, SegmentedDownloadEngine.parseRetryAfterMs(resp.header("Retry-After")), "HTTP ${resp.code} fetching DASH MPD")
            }
            resp.body?.string() ?: throw IOException("Empty DASH MPD")
        }
        val qualities = DashParser.parseMpdQualities(url, xmlText)
        val baseName = extractFileName(null, url, "video/mp4")
            .substringBeforeLast('.')
            .ifBlank { "dash_stream_${System.currentTimeMillis()}" }
        return ResolvedMedia(
            originalUrl = url,
            directUrl = url,
            fileName = sanitizeFileName("$baseName.mp4"),
            totalBytes = -1L,
            supportsRange = true,
            mimeType = "video/mp4",
            headers = headers,
            sourceType = SourceType.DASH,
            availableQualities = qualities
        )
    }

    /**
     * Resolves public Mega.nz file, embed, and folder links:
     * - https://mega.nz/file/<id>#<key>
     * - https://mega.nz/embed/<id>#<key>
     * - https://mega.nz/#!<id>!<key>
     * - https://mega.nz/folder/<folderId>#<key>[/file/<fileId> | /folder/<subFolderId>]
     * - https://mega.nz/#F!<folderId>!<key>[!<fileId>]
     */
    internal fun resolveMega(
        url: String,
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): List<ResolvedMedia> {
        val target = parseMegaLink(url)
            ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Mega",
                "Unsupported Mega URL format. Expected https://mega.nz/file/<id>#<key> or https://mega.nz/folder/<id>#<key>"
            )

        return when (target) {
            is ParsedMegaTarget.File -> listOf(
                resolveMegaFile(url, target.fileId, target.key, userAgent, activeClient)
            )
            is ParsedMegaTarget.Folder -> resolveMegaFolder(url, target, userAgent, activeClient)
        }
    }

    private fun resolveMegaFile(
        url: String,
        fileId: String,
        key: String,
        userAgent: String,
        activeClient: OkHttpClient
    ): ResolvedMedia {
        val fileKey = runCatching { MegaCrypto.parseFileKey(key) }.getOrElse { err ->
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Mega",
                err.message ?: "Invalid Mega decryption key in URL",
                err
            )
        }
        val payload = buildJsonArray {
            addJsonObject {
                put("a", "g")
                put("g", 1)
                put("ssl", 2)
                put("p", fileId)
            }
        }.toString()
        val bodyText = executeMegaApiPost(
            queryParams = "id=1",
            payload = payload,
            userAgent = userAgent,
            activeClient = activeClient
        )

        val root = json.parseToJsonElement(bodyText)
        if (root is JsonArray && root.isNotEmpty()) {
            val first = root[0]
            if (first is JsonObject) {
                val errCode = first["e"]?.jsonPrimitive?.intOrNull
                if (errCode != null && errCode < 0) {
                    throw megaErrorToException(errCode)
                }
                val directUrl = first["g"]?.jsonPrimitive?.contentOrNull
                    ?: throw LinkResolutionException(
                        FailureCategory.RESOLVER_FAILED,
                        "Mega",
                        "Mega did not return a download URL"
                    )
                val size = first["s"]?.jsonPrimitive?.longOrNull ?: -1L
                val attrB64 = first["at"]?.jsonPrimitive?.contentOrNull
                val fileName = attrB64?.let { MegaCrypto.decryptFileName(it, fileKey.aesKey) }
                    ?.takeIf { it.isNotBlank() }
                    ?: "mega_${fileId}.bin"

                return ResolvedMedia(
                    originalUrl = url,
                    directUrl = directUrl,
                    fileName = sanitizeFileName(fileName),
                    totalBytes = size,
                    supportsRange = true,
                    mimeType = guessMimeFromFileName(fileName),
                    headers = mapOf("User-Agent" to userAgent),
                    sourceType = SourceType.MEGA,
                    megaKeyHex = fileKey.aesKeyHex(),
                    megaNonceHex = fileKey.nonceHex()
                )
            } else {
                val errCode = first.jsonPrimitive.intOrNull
                if (errCode != null && errCode < 0) {
                    throw megaErrorToException(errCode)
                }
            }
        }
        throw LinkResolutionException(
            FailureCategory.RESOLVER_FAILED,
            "Mega",
            "Unexpected Mega API response"
        )
    }

    private data class MegaFolderFileNode(
        val handle: String,
        val fileName: String,
        val size: Long,
        val fileKey: MegaFileKey
    )

    private fun resolveMegaFolder(
        originalUrl: String,
        target: ParsedMegaTarget.Folder,
        userAgent: String,
        activeClient: OkHttpClient
    ): List<ResolvedMedia> {
        val folderKey = runCatching { MegaCrypto.parseFolderKey(target.key) }.getOrElse { err ->
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Mega",
                err.message ?: "Invalid Mega folder key in URL",
                err
            )
        }

        val listPayload = buildJsonArray {
            addJsonObject {
                put("a", "f")
                put("c", 1)
                put("r", 1)
                put("ca", 1)
            }
        }.toString()
        val listBody = executeMegaApiPost(
            queryParams = "id=1&n=${target.folderId}",
            payload = listPayload,
            userAgent = userAgent,
            activeClient = activeClient
        )

        val root = json.parseToJsonElement(listBody)
        if (root !is JsonArray || root.isEmpty()) {
            throw LinkResolutionException(FailureCategory.RESOLVER_FAILED, "Mega", "Unexpected Mega folder API response")
        }
        val first = root[0]
        if (first !is JsonObject) {
            val errCode = first.jsonPrimitive.intOrNull
            if (errCode != null && errCode < 0) throw megaErrorToException(errCode)
            throw LinkResolutionException(FailureCategory.RESOLVER_FAILED, "Mega", "Unexpected Mega folder response")
        }
        val errCode = first["e"]?.jsonPrimitive?.intOrNull
        if (errCode != null && errCode < 0) throw megaErrorToException(errCode)

        val rawNodes = first["f"]?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
        if (rawNodes.isEmpty()) {
            throw LinkResolutionException(FailureCategory.FILE_NOT_FOUND, "Mega", "Mega folder is empty or inaccessible")
        }

        val allowedHandles: Set<String>? = when {
            !target.targetFileId.isNullOrBlank() -> setOf(target.targetFileId)
            !target.targetSubFolderId.isNullOrBlank() -> {
                val childrenByParent = mutableMapOf<String, MutableList<String>>()
                rawNodes.forEach { node ->
                    val h = node["h"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val p = node["p"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    childrenByParent.getOrPut(p) { mutableListOf() }.add(h)
                }
                val collected = HashSet<String>()
                val queue = ArrayDeque<String>()
                queue.add(target.targetSubFolderId)
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    if (!collected.add(cur)) continue
                    childrenByParent[cur]?.forEach { queue.addLast(it) }
                }
                collected
            }
            else -> null
        }

        val fileNodes = mutableListOf<MegaFolderFileNode>()
        for (node in rawNodes) {
            if (fileNodes.size >= MAX_MEGA_FOLDER_FILES) break
            val nodeType = node["t"]?.jsonPrimitive?.intOrNull ?: continue
            if (nodeType != 0) continue
            val handle = node["h"]?.jsonPrimitive?.contentOrNull ?: continue
            if (allowedHandles != null && handle !in allowedHandles) continue
            val keyField = node["k"]?.jsonPrimitive?.contentOrNull ?: continue
            val fileKey = MegaCrypto.decryptFileNodeKey(
                nodeKeyField = keyField,
                folderAesKey = folderKey,
                preferredPrefix = target.folderId
            ) ?: continue
            val attrB64 = node["a"]?.jsonPrimitive?.contentOrNull
            val fileName = attrB64?.let { MegaCrypto.decryptFileName(it, fileKey.aesKey) }
                ?.takeIf { it.isNotBlank() }
                ?: "mega_${handle}.bin"
            val size = node["s"]?.jsonPrimitive?.longOrNull ?: -1L
            fileNodes += MegaFolderFileNode(
                handle = handle,
                fileName = fileName,
                size = size,
                fileKey = fileKey
            )
        }

        if (fileNodes.isEmpty()) {
            throw LinkResolutionException(
                FailureCategory.FILE_NOT_FOUND,
                "Mega",
                "No downloadable files found in Mega folder"
            )
        }

        val results = mutableListOf<ResolvedMedia>()
        var requestSeq = 2
        for (batch in fileNodes.chunked(25)) {
            val dlPayload = buildJsonArray {
                batch.forEach { fn ->
                    addJsonObject {
                        put("a", "g")
                        put("g", 1)
                        put("ssl", 2)
                        put("n", fn.handle)
                    }
                }
            }.toString()
            val dlBody = executeMegaApiPost(
                queryParams = "id=${requestSeq++}&n=${target.folderId}",
                payload = dlPayload,
                userAgent = userAgent,
                activeClient = activeClient
            )
            val dlRoot = json.parseToJsonElement(dlBody)
            if (dlRoot !is JsonArray) continue

            batch.forEachIndexed { idx, fn ->
                val item = dlRoot.getOrNull(idx) ?: return@forEachIndexed
                if (item is JsonObject) {
                    val itemErr = item["e"]?.jsonPrimitive?.intOrNull
                    if (itemErr != null && itemErr < 0) {
                        if (batch.size == 1) throw megaErrorToException(itemErr)
                        return@forEachIndexed
                    }
                    val directUrl = item["g"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                    val perFileOriginalUrl = if (!target.targetFileId.isNullOrBlank()) {
                        originalUrl
                    } else {
                        "https://mega.nz/folder/${target.folderId}#${target.key}/file/${fn.handle}"
                    }
                    results += ResolvedMedia(
                        originalUrl = perFileOriginalUrl,
                        directUrl = directUrl,
                        fileName = sanitizeFileName(fn.fileName),
                        totalBytes = fn.size,
                        supportsRange = true,
                        mimeType = guessMimeFromFileName(fn.fileName),
                        headers = mapOf("User-Agent" to userAgent),
                        sourceType = SourceType.MEGA,
                        megaKeyHex = fn.fileKey.aesKeyHex(),
                        megaNonceHex = fn.fileKey.nonceHex()
                    )
                } else {
                    val itemErr = item.jsonPrimitive.intOrNull
                    if (itemErr != null && itemErr < 0 && batch.size == 1) {
                        throw megaErrorToException(itemErr)
                    }
                }
            }
        }

        if (results.isEmpty()) {
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Mega",
                "Mega did not return download URLs for folder items"
            )
        }
        return results
    }

    private fun executeMegaApiPost(
        queryParams: String,
        payload: String,
        userAgent: String,
        activeClient: OkHttpClient
    ): String {
        val separator = if (megaApiUrl.contains('?')) '&' else '?'
        val request = Request.Builder()
            .url("$megaApiUrl$separator$queryParams")
            .header("User-Agent", userAgent)
            .header("Origin", "https://mega.nz")
            .header("Referer", "https://mega.nz/")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        return activeClient.newCall(request).execute().use { resp ->
            if (resp.code == 429) {
                throw LinkResolutionException(FailureCategory.RATE_LIMITED, "Mega", "Mega API rate-limited (HTTP 429)")
            }
            if (!resp.isSuccessful) {
                throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "Mega",
                    "Mega API returned HTTP ${resp.code}"
                )
            }
            resp.body?.string() ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Mega",
                "Empty Mega API response"
            )
        }
    }

    private fun megaErrorToException(errCode: Int): LinkResolutionException {
        val category = when (errCode) {
            -9 -> FailureCategory.FILE_NOT_FOUND
            -17 -> FailureCategory.RATE_LIMITED
            else -> FailureCategory.RESOLVER_FAILED
        }
        return LinkResolutionException(
            category = category,
            sourceLabel = "Mega",
            message = "Mega API error $errCode (${describeMegaError(errCode)})"
        )
    }

    /**
     * Resolves GoFile links (`https://gofile.io/d/<contentId>`) using a guest (or browser)
     * account token and a live `X-Website-Token` generated from GoFile's `/js/wt.obf.js`.
     */
    internal suspend fun resolveGoFile(
        url: String,
        password: String?,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): List<ResolvedMedia> {
        val contentId = extractGoFileContentId(url)
            ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "GoFile",
                "Could not extract GoFile content ID from URL"
            )

        val effectiveRequestUa = findHeaderIgnoreCase(customHeaders, "User-Agent")
            ?.takeIf { it.isNotBlank() }
            ?: userAgent
        val passwordHash = password?.takeIf { it.isNotBlank() }?.let { sha256Hex(it) }

        var token = extractGoFileAccountToken(customHeaders)
            ?: createGoFileGuestToken(effectiveRequestUa, activeClient)
        var signature = goFileTokenProvider.generateWebsiteToken(token, effectiveRequestUa, activeClient)

        var firstResponse = executeGoFileContentRequest(
            contentId = contentId,
            page = 1,
            passwordHash = passwordHash,
            token = token,
            signature = signature,
            activeClient = activeClient
        )

        if (shouldRetryGoFileAuth(firstResponse.httpCode, firstResponse.bodyText)) {
            goFileTokenProvider.invalidateCache()
            token = createGoFileGuestToken(effectiveRequestUa, activeClient)
            signature = goFileTokenProvider.generateWebsiteToken(token, effectiveRequestUa, activeClient)
            firstResponse = executeGoFileContentRequest(
                contentId = contentId,
                page = 1,
                passwordHash = passwordHash,
                token = token,
                signature = signature,
                activeClient = activeClient
            )
        }

        ensureGoFileHttpSuccess(firstResponse)

        val collectedFiles = mutableListOf<ResolvedMedia>()
        val visitedFolders = hashSetOf(contentId)
        collectGoFileFolderRecursive(
            originalUrl = url,
            folderId = contentId,
            initialPageBody = firstResponse.bodyText,
            passwordHash = passwordHash,
            token = token,
            signature = signature,
            activeClient = activeClient,
            depth = 0,
            visitedFolders = visitedFolders,
            collectedFiles = collectedFiles
        )

        if (collectedFiles.isEmpty()) {
            throw LinkResolutionException(
                FailureCategory.FILE_NOT_FOUND,
                "GoFile",
                "No downloadable files found in GoFile link (folder may require a password or be empty)"
            )
        }
        return collectedFiles
    }

    private fun collectGoFileFolderRecursive(
        originalUrl: String,
        folderId: String,
        initialPageBody: String?,
        passwordHash: String?,
        token: String,
        signature: GoFileWtSignature,
        activeClient: OkHttpClient,
        depth: Int,
        visitedFolders: MutableSet<String>,
        collectedFiles: MutableList<ResolvedMedia>
    ) {
        var page = 1
        val childFolderIds = mutableListOf<String>()
        while (page <= MAX_GOFILE_PAGES && collectedFiles.size < MAX_GOFILE_FILES) {
            val body = if (page == 1 && initialPageBody != null) {
                initialPageBody
            } else {
                val resp = executeGoFileContentRequest(
                    contentId = folderId,
                    page = page,
                    passwordHash = passwordHash,
                    token = token,
                    signature = signature,
                    activeClient = activeClient
                )
                ensureGoFileHttpSuccess(resp)
                resp.bodyText
            }
            val parsed = parseGoFilePage(
                originalUrl = originalUrl,
                bodyText = body,
                token = token,
                userAgent = signature.userAgent
            )
            for (file in parsed.files) {
                if (collectedFiles.size >= MAX_GOFILE_FILES) break
                collectedFiles += file
            }
            childFolderIds += parsed.subfolderIds
            if (!parsed.hasNextPage) break
            page++
        }

        if (depth < MAX_GOFILE_FOLDER_DEPTH && collectedFiles.size < MAX_GOFILE_FILES) {
            for (subId in childFolderIds) {
                if (collectedFiles.size >= MAX_GOFILE_FILES) break
                if (!visitedFolders.add(subId)) continue
                runCatching {
                    collectGoFileFolderRecursive(
                        originalUrl = originalUrl,
                        folderId = subId,
                        initialPageBody = null,
                        passwordHash = passwordHash,
                        token = token,
                        signature = signature,
                        activeClient = activeClient,
                        depth = depth + 1,
                        visitedFolders = visitedFolders,
                        collectedFiles = collectedFiles
                    )
                }
            }
        }
    }

    private data class GoFileHttpResponse(
        val httpCode: Int,
        val bodyText: String
    )

    private data class GoFileParsedPage(
        val files: List<ResolvedMedia>,
        val subfolderIds: List<String>,
        val hasNextPage: Boolean
    )

    private fun executeGoFileContentRequest(
        contentId: String,
        page: Int,
        passwordHash: String?,
        token: String,
        signature: GoFileWtSignature,
        activeClient: OkHttpClient
    ): GoFileHttpResponse {
        val base = goFileApiBaseUrl.trimEnd('/')
        val apiUrl = buildString {
            append(base)
            append("/contents/")
            append(contentId)
            append("?page=")
            append(page)
            append("&pageSize=100&sortField=name&sortDirection=1")
            if (!passwordHash.isNullOrBlank()) {
                append("&password=")
                append(passwordHash)
            }
        }

        val request = Request.Builder()
            .url(apiUrl)
            .header("Authorization", "Bearer $token")
            .header("X-Website-Token", signature.websiteToken)
            .header("X-BL", signature.browserLanguage)
            .header("User-Agent", signature.userAgent)
            .header("Origin", "https://gofile.io")
            .header("Referer", "https://gofile.io/")
            .header("Accept", "*/*")
            .get()
            .build()

        return activeClient.newCall(request).execute().use { resp ->
            GoFileHttpResponse(
                httpCode = resp.code,
                bodyText = resp.body?.string().orEmpty()
            )
        }
    }

    private fun shouldRetryGoFileAuth(httpCode: Int, bodyText: String): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        val apiStatus = runCatching {
            json.parseToJsonElement(bodyText).jsonObject["status"]?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: return false
        return apiStatus in GOFILE_AUTH_RETRY_STATUSES
    }

    private fun ensureGoFileHttpSuccess(resp: GoFileHttpResponse) {
        when (resp.httpCode) {
            404 -> throw LinkResolutionException(FailureCategory.FILE_NOT_FOUND, "GoFile", "GoFile link not found (HTTP 404)")
            429 -> throw LinkResolutionException(FailureCategory.RATE_LIMITED, "GoFile", "GoFile API rate-limited (HTTP 429)")
        }
        if (resp.httpCode !in 200..299) {
            val apiStatus = runCatching {
                json.parseToJsonElement(resp.bodyText).jsonObject["status"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            val detail = if (!apiStatus.isNullOrBlank()) {
                "GoFile API returned HTTP ${resp.httpCode} ($apiStatus)"
            } else {
                "GoFile API returned HTTP ${resp.httpCode}"
            }
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "GoFile",
                detail
            )
        }
        if (resp.bodyText.isBlank()) {
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "GoFile",
                "Empty GoFile API response"
            )
        }
    }

    internal fun parseGoFileContentResponse(
        originalUrl: String,
        bodyText: String,
        token: String,
        userAgent: String
    ): List<ResolvedMedia> {
        val parsed = parseGoFilePage(originalUrl, bodyText, token, userAgent)
        if (parsed.files.isEmpty()) {
            throw LinkResolutionException(
                FailureCategory.FILE_NOT_FOUND,
                "GoFile",
                "No downloadable files found in GoFile link (folder may require a password or be empty)"
            )
        }
        return parsed.files
    }

    private fun parseGoFilePage(
        originalUrl: String,
        bodyText: String,
        token: String,
        userAgent: String
    ): GoFileParsedPage {
        val root = json.parseToJsonElement(bodyText).jsonObject
        val status = root["status"]?.jsonPrimitive?.contentOrNull
        if (status != "ok") {
            val cat = when {
                status?.contains("notFound", ignoreCase = true) == true -> FailureCategory.FILE_NOT_FOUND
                status?.contains("rateLimit", ignoreCase = true) == true -> FailureCategory.RATE_LIMITED
                else -> FailureCategory.RESOLVER_FAILED
            }
            throw LinkResolutionException(cat, "GoFile", "GoFile error status: ${status ?: "unknown"}")
        }

        val data = root["data"]?.jsonObject
            ?: throw LinkResolutionException(FailureCategory.RESOLVER_FAILED, "GoFile", "GoFile response missing data object")

        if (data["canAccess"]?.jsonPrimitive?.booleanOrNull == false) {
            val requiresPassword = data["password"]?.jsonPrimitive?.booleanOrNull == true
            val passwordStatus = data["passwordStatus"]?.jsonPrimitive?.contentOrNull
            val isPublic = data["public"]?.jsonPrimitive?.booleanOrNull
            val hasExpire = data["expire"]?.jsonPrimitive?.contentOrNull?.let {
                it.isNotBlank() && it != "null" && it != "false" && it != "0"
            } == true
            when {
                requiresPassword && passwordStatus == "passwordWrong" -> throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "GoFile",
                    "Wrong GoFile password"
                )
                requiresPassword -> throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "GoFile",
                    "GoFile link requires a password"
                )
                isPublic == false -> throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "GoFile",
                    "GoFile folder is private"
                )
                hasExpire -> throw LinkResolutionException(
                    FailureCategory.FILE_NOT_FOUND,
                    "GoFile",
                    "GoFile link has expired"
                )
                else -> throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "GoFile",
                    "Access denied to GoFile content"
                )
            }
        }

        val results = mutableListOf<ResolvedMedia>()
        val subfolderIds = mutableListOf<String>()
        val headers = mapOf(
            "Cookie" to "accountToken=$token",
            "User-Agent" to userAgent,
            "Referer" to "https://gofile.io/"
        )

        fun collectChild(obj: JsonObject) {
            val type = obj["type"]?.jsonPrimitive?.contentOrNull
            when (type) {
                "file" -> {
                    val link = obj["link"]?.jsonPrimitive?.contentOrNull ?: return
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "gofile_download.bin"
                    val size = obj["size"]?.jsonPrimitive?.longOrNull ?: -1L
                    val mime = obj["mimetype"]?.jsonPrimitive?.contentOrNull
                    results += ResolvedMedia(
                        originalUrl = originalUrl,
                        directUrl = link,
                        fileName = sanitizeFileName(name),
                        totalBytes = size,
                        supportsRange = true,
                        mimeType = mime ?: guessMimeFromFileName(name),
                        headers = headers,
                        sourceType = SourceType.GOFILE
                    )
                }
                "folder" -> {
                    val subId = obj["id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["code"]?.jsonPrimitive?.contentOrNull
                    if (!subId.isNullOrBlank()) {
                        subfolderIds += subId
                    }
                }
            }
        }

        val childrenElement = data["children"]
        when {
            childrenElement is JsonObject && childrenElement.isNotEmpty() -> {
                childrenElement.values.forEach { child ->
                    if (child is JsonObject) collectChild(child)
                }
            }
            childrenElement is JsonArray && childrenElement.isNotEmpty() -> {
                childrenElement.forEach { child ->
                    if (child is JsonObject) collectChild(child)
                }
            }
            else -> collectChild(data)
        }

        val metadata = root["metadata"]?.jsonObject
        val hasNextPage = metadata?.get("hasNextPage")?.jsonPrimitive?.booleanOrNull == true
        return GoFileParsedPage(
            files = results,
            subfolderIds = subfolderIds,
            hasNextPage = hasNextPage
        )
    }

    private fun createGoFileGuestToken(
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): String {
        val base = goFileApiBaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base/accounts")
            .header("User-Agent", userAgent)
            .header("Origin", "https://gofile.io")
            .header("Referer", "https://gofile.io/")
            .header("Accept", "*/*")
            .post(ByteArray(0).toRequestBody(null))
            .build()

        val bodyText = activeClient.newCall(req).execute().use { resp ->
            if (resp.code == 429) {
                throw LinkResolutionException(FailureCategory.RATE_LIMITED, "GoFile", "GoFile token API rate-limited (HTTP 429)")
            }
            if (!resp.isSuccessful) {
                throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "GoFile",
                    "GoFile account creation failed: HTTP ${resp.code}"
                )
            }
            resp.body?.string() ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "GoFile",
                "Empty GoFile account response"
            )
        }

        val root = json.parseToJsonElement(bodyText).jsonObject
        val status = root["status"]?.jsonPrimitive?.contentOrNull
        if (status != "ok") {
            throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "GoFile",
                "GoFile guest token failed: ${status ?: "unknown"}"
            )
        }
        return root["data"]?.jsonObject?.get("token")?.jsonPrimitive?.contentOrNull
            ?: throw LinkResolutionException(FailureCategory.RESOLVER_FAILED, "GoFile", "GoFile response missing guest token")
    }

    /**
     * Resolves Pixeldrain file (`/u/{id}`, `/api/file/{id}`), list (`/l/{id}[#item=N]`), and
     * filesystem (`/d/{id}[/path]`) links via the metadata API with clean same-origin headers
     * so Pixeldrain does not reject downloads with HTTP 403 `hotlink_detected` or `embed_not_allowed`.
     */
    internal fun resolvePixeldrain(
        url: String,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String = AppSettings.DEFAULT_USER_AGENT,
        activeClient: OkHttpClient = httpClient
    ): List<ResolvedMedia> {
        val target = parsePixeldrainLink(url)
            ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Pixeldrain",
                "Unsupported Pixeldrain URL format"
            )

        val effectiveUa = sanitizeWebViewUserAgent(
            findHeaderIgnoreCase(customHeaders, "User-Agent")?.takeIf { it.isNotBlank() } ?: userAgent
        )
        val mergedCookies = mergeCookieHeaderValues(
            findHeaderIgnoreCase(customHeaders, "Cookie"),
            cookieProvider(url),
            cookieProvider("https://${target.host}/"),
            when (target) {
                is ParsedPixeldrainTarget.File -> cookieProvider("https://${target.host}/u/${target.fileId}")
                is ParsedPixeldrainTarget.FileList -> cookieProvider("https://${target.host}/l/${target.listId}")
                is ParsedPixeldrainTarget.Filesystem -> cookieProvider("https://${target.host}/d/${target.fsId}")
            }
        )
        val apiOrigin = pixeldrainApiBaseUrlOverride?.trimEnd('/') ?: "https://${target.host}"

        return when (target) {
            is ParsedPixeldrainTarget.File -> listOf(
                resolvePixeldrainFile(
                    originalUrl = url,
                    target = target,
                    apiOrigin = apiOrigin,
                    userAgent = effectiveUa,
                    cookie = mergedCookies,
                    activeClient = activeClient
                )
            )
            is ParsedPixeldrainTarget.FileList -> resolvePixeldrainList(
                originalUrl = url,
                target = target,
                apiOrigin = apiOrigin,
                userAgent = effectiveUa,
                cookie = mergedCookies,
                activeClient = activeClient
            )
            is ParsedPixeldrainTarget.Filesystem -> listOf(
                resolvePixeldrainFilesystem(
                    originalUrl = url,
                    target = target,
                    apiOrigin = apiOrigin,
                    userAgent = effectiveUa,
                    cookie = mergedCookies,
                    activeClient = activeClient
                )
            )
        }
    }

    private fun resolvePixeldrainFile(
        originalUrl: String,
        target: ParsedPixeldrainTarget.File,
        apiOrigin: String,
        userAgent: String,
        cookie: String?,
        activeClient: OkHttpClient
    ): ResolvedMedia {
        val infoUrl = "$apiOrigin/api/file/${target.fileId}/info"
        val infoHeaders = buildPixeldrainHeaders(
            host = target.host,
            refererPath = "/u/${target.fileId}",
            userAgent = userAgent,
            cookie = cookie,
            isApiMetadata = true
        )
        val req = Request.Builder()
            .url(infoUrl)
            .apply { infoHeaders.forEach { (k, v) -> header(k, v) } }
            .get()
            .build()

        val bodyText = activeClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 404) {
                throw LinkResolutionException(
                    FailureCategory.FILE_NOT_FOUND,
                    "Pixeldrain",
                    parsePixeldrainErrorMessage(body) ?: "Pixeldrain file not found (HTTP 404)"
                )
            }
            if (resp.code == 429) {
                throw LinkResolutionException(
                    FailureCategory.RATE_LIMITED,
                    "Pixeldrain",
                    parsePixeldrainErrorMessage(body) ?: "Pixeldrain rate-limited (HTTP 429)"
                )
            }
            if (!resp.isSuccessful) {
                val parsedErr = parsePixeldrainErrorMessage(body)
                throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "Pixeldrain",
                    parsedErr ?: "Pixeldrain info API returned HTTP ${resp.code}"
                )
            }
            body
        }

        val obj = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
            ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Pixeldrain",
                "Unexpected Pixeldrain file info response"
            )
        if (obj["success"]?.jsonPrimitive?.booleanOrNull == false) {
            val errCode = obj["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val errMsg = obj["message"]?.jsonPrimitive?.contentOrNull ?: errCode.ifBlank { "Pixeldrain API error" }
            val cat = when (errCode) {
                "not_found" -> FailureCategory.FILE_NOT_FOUND
                else -> FailureCategory.RESOLVER_FAILED
            }
            throw LinkResolutionException(cat, "Pixeldrain", errMsg)
        }

        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "pixeldrain_${target.fileId}.bin"
        val size = obj["size"]?.jsonPrimitive?.longOrNull ?: -1L
        val mime = obj["mime_type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: guessMimeFromFileName(name)
        val directUrl = buildPixeldrainFileDownloadUrl(apiOrigin, target.fileId, target.rawQuery)
        val downloadHeaders = buildPixeldrainHeaders(
            host = target.host,
            refererPath = "/u/${target.fileId}",
            userAgent = userAgent,
            cookie = cookie,
            isApiMetadata = false
        )

        return ResolvedMedia(
            originalUrl = originalUrl,
            directUrl = directUrl,
            fileName = sanitizeFileName(name),
            totalBytes = size,
            supportsRange = size > 0L,
            mimeType = mime,
            headers = downloadHeaders,
            sourceType = SourceType.PIXELDRAIN
        )
    }

    private fun resolvePixeldrainList(
        originalUrl: String,
        target: ParsedPixeldrainTarget.FileList,
        apiOrigin: String,
        userAgent: String,
        cookie: String?,
        activeClient: OkHttpClient
    ): List<ResolvedMedia> {
        val listUrl = "$apiOrigin/api/list/${target.listId}"
        val infoHeaders = buildPixeldrainHeaders(
            host = target.host,
            refererPath = "/l/${target.listId}",
            userAgent = userAgent,
            cookie = cookie,
            isApiMetadata = true
        )
        val req = Request.Builder()
            .url(listUrl)
            .apply { infoHeaders.forEach { (k, v) -> header(k, v) } }
            .get()
            .build()

        val bodyText = activeClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 404) {
                throw LinkResolutionException(
                    FailureCategory.FILE_NOT_FOUND,
                    "Pixeldrain",
                    parsePixeldrainErrorMessage(body) ?: "Pixeldrain list not found (HTTP 404)"
                )
            }
            if (resp.code == 429) {
                throw LinkResolutionException(
                    FailureCategory.RATE_LIMITED,
                    "Pixeldrain",
                    parsePixeldrainErrorMessage(body) ?: "Pixeldrain rate-limited (HTTP 429)"
                )
            }
            if (!resp.isSuccessful) {
                throw LinkResolutionException(
                    FailureCategory.RESOLVER_FAILED,
                    "Pixeldrain",
                    parsePixeldrainErrorMessage(body) ?: "Pixeldrain list API returned HTTP ${resp.code}"
                )
            }
            body
        }

        val root = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
            ?: throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                "Pixeldrain",
                "Unexpected Pixeldrain list response"
            )
        if (root["success"]?.jsonPrimitive?.booleanOrNull == false) {
            val errCode = root["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val errMsg = root["message"]?.jsonPrimitive?.contentOrNull ?: "Pixeldrain list error"
            val cat = if (errCode == "not_found") FailureCategory.FILE_NOT_FOUND else FailureCategory.RESOLVER_FAILED
            throw LinkResolutionException(cat, "Pixeldrain", errMsg)
        }

        val allFiles = root["files"]?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
        val selectedFiles = if (target.itemIndex != null && target.itemIndex in allFiles.indices) {
            listOf(allFiles[target.itemIndex])
        } else {
            allFiles.take(MAX_PIXELDRAIN_LIST_FILES)
        }
        if (selectedFiles.isEmpty()) {
            throw LinkResolutionException(
                FailureCategory.FILE_NOT_FOUND,
                "Pixeldrain",
                "No downloadable files found in Pixeldrain list"
            )
        }

        return selectedFiles.mapNotNull { fileObj ->
            val fileId = fileObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = fileObj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "pixeldrain_${fileId}.bin"
            val size = fileObj["size"]?.jsonPrimitive?.longOrNull ?: -1L
            val mime = fileObj["mime_type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: guessMimeFromFileName(name)
            val downloadHeaders = buildPixeldrainHeaders(
                host = target.host,
                refererPath = "/l/${target.listId}",
                userAgent = userAgent,
                cookie = cookie,
                isApiMetadata = false
            )
            ResolvedMedia(
                originalUrl = if (selectedFiles.size == 1) originalUrl else "https://${target.host}/u/$fileId",
                directUrl = buildPixeldrainFileDownloadUrl(apiOrigin, fileId, null),
                fileName = sanitizeFileName(name),
                totalBytes = size,
                supportsRange = size > 0L,
                mimeType = mime,
                headers = downloadHeaders,
                sourceType = SourceType.PIXELDRAIN
            )
        }.ifEmpty {
            throw LinkResolutionException(
                FailureCategory.FILE_NOT_FOUND,
                "Pixeldrain",
                "No downloadable files found in Pixeldrain list"
            )
        }
    }

    private fun resolvePixeldrainFilesystem(
        originalUrl: String,
        target: ParsedPixeldrainTarget.Filesystem,
        apiOrigin: String,
        userAgent: String,
        cookie: String?,
        activeClient: OkHttpClient
    ): ResolvedMedia {
        val normalizedSubPath = target.subPath?.trimStart('/')?.takeIf { it.isNotBlank() }
        val apiPath = if (normalizedSubPath != null) {
            "/api/filesystem/${target.fsId}/$normalizedSubPath"
        } else {
            "/api/filesystem/${target.fsId}"
        }
        val directUrl = "$apiOrigin$apiPath?attach"
        val downloadHeaders = buildPixeldrainHeaders(
            host = target.host,
            refererPath = if (normalizedSubPath != null) "/d/${target.fsId}/$normalizedSubPath" else "/d/${target.fsId}",
            userAgent = userAgent,
            cookie = cookie,
            isApiMetadata = false
        )
        val probed = resolveDirect(
            url = directUrl,
            customHeaders = downloadHeaders,
            userAgent = userAgent,
            activeClient = activeClient
        )
        return probed.copy(
            originalUrl = originalUrl,
            headers = downloadHeaders,
            sourceType = SourceType.PIXELDRAIN
        )
    }

    private fun parsePixeldrainErrorMessage(bodyText: String): String? {
        val obj = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull() ?: return null
        val code = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val msg = obj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return when {
            code.isNotEmpty() && msg.isNotEmpty() -> "$msg ($code)"
            msg.isNotEmpty() -> msg
            code.isNotEmpty() -> code
            else -> null
        }
    }

    private fun buildPixeldrainFileDownloadUrl(
        apiOrigin: String,
        fileId: String,
        rawQuery: String?
    ): String {
        val query = rawQuery?.trim()?.trimStart('?').orEmpty()
        if (query.isEmpty()) {
            return "$apiOrigin/api/file/$fileId?download"
        }
        val hasDownloadParam = query.split('&').any { part ->
            part.equals("download", ignoreCase = true) || part.startsWith("download=", ignoreCase = true)
        }
        return if (hasDownloadParam) {
            "$apiOrigin/api/file/$fileId?$query"
        } else {
            "$apiOrigin/api/file/$fileId?download&$query"
        }
    }

    /**
     * Resolves Google Drive share, `uc`, and `drive.usercontent.google.com` links by file ID.
     *
     * Links captured from the browser carry a short-lived `at`/`uuid` token and start returning
     * HTTP 403 once it expires, so they are always rebuilt from the file ID instead of being reused.
     */
    internal fun resolveGoogleDrive(
        url: String,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String = AppSettings.DEFAULT_USER_AGENT,
        activeClient: OkHttpClient = httpClient
    ): ResolvedMedia {
        val target = when (val parsed = parseGoogleDriveLink(url)) {
            is ParsedGoogleDriveTarget.File -> parsed
            is ParsedGoogleDriveTarget.Folder -> throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                GOOGLE_DRIVE_LABEL,
                "Google Drive folders can't be downloaded directly. Open the folder and grab each file instead"
            )
            null -> throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                GOOGLE_DRIVE_LABEL,
                "Unsupported Google Drive URL format"
            )
        }

        val cookie = mergeCookieHeaderValues(
            cookieProvider(googleDriveDownloadUrl),
            findHeaderIgnoreCase(customHeaders, "Cookie")
        )
        val headers = buildMap {
            put(
                "User-Agent",
                sanitizeWebViewUserAgent(
                    findHeaderIgnoreCase(customHeaders, "User-Agent")?.takeIf { it.isNotBlank() } ?: userAgent
                )
            )
            put("Accept", "*/*")
            // Look like a link opened from the address bar: Drive answers cross-site fetches with HTTP 403
            put("Sec-Fetch-Site", "none")
            put("Sec-Fetch-Mode", "navigate")
            put("Sec-Fetch-Dest", "document")
            put("Sec-Fetch-User", "?1")
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
        }

        val downloadUrl = googleDriveDownloadUrl.toHttpUrl().newBuilder()
            .addQueryParameter("id", target.fileId)
            .addQueryParameter("export", "download")
            .addQueryParameter("authuser", target.authUser ?: "0")
            .addQueryParameter("confirm", "t")
            .apply { target.resourceKey?.let { addQueryParameter("resourcekey", it) } }
            .build()

        var activeHeaders = headers
        var probe = probeGoogleDrive(downloadUrl, activeHeaders, activeClient)
        if (probe is GoogleDriveProbe.Rejected && probe.isAccessError && cookie != null) {
            // Cookies of the wrong signed-in account can block a file that is public
            val anonymousHeaders = headers - "Cookie"
            val anonymousProbe = probeGoogleDrive(downloadUrl, anonymousHeaders, activeClient)
            if (anonymousProbe !is GoogleDriveProbe.Rejected) {
                probe = anonymousProbe
                activeHeaders = anonymousHeaders
            }
        }
        if (probe is GoogleDriveProbe.Confirm) {
            probe = probeGoogleDrive(probe.url, activeHeaders, activeClient)
        }

        return when (probe) {
            is GoogleDriveProbe.File -> ResolvedMedia(
                originalUrl = target.toShareUrl(),
                directUrl = probe.url,
                fileName = sanitizeFileName(probe.fileName ?: "gdrive_${target.fileId}.bin"),
                totalBytes = probe.totalBytes,
                supportsRange = probe.supportsRange && probe.totalBytes > 0L,
                mimeType = probe.fileName?.let { guessMimeFromFileName(it) } ?: probe.mimeType,
                headers = activeHeaders,
                sourceType = SourceType.GDRIVE
            )
            is GoogleDriveProbe.Rejected -> throw LinkResolutionException(
                probe.category,
                GOOGLE_DRIVE_LABEL,
                probe.message
            )
            is GoogleDriveProbe.Confirm -> throw LinkResolutionException(
                FailureCategory.RESOLVER_FAILED,
                GOOGLE_DRIVE_LABEL,
                "Google Drive keeps asking to confirm this download"
            )
        }
    }

    private sealed class GoogleDriveProbe {
        data class File(
            val url: String,
            val fileName: String?,
            val totalBytes: Long,
            val supportsRange: Boolean,
            val mimeType: String?
        ) : GoogleDriveProbe()

        /** The "can't scan this file for viruses" page; [url] is where its Download button leads. */
        data class Confirm(val url: HttpUrl) : GoogleDriveProbe()

        data class Rejected(
            val category: FailureCategory,
            val message: String,
            val isAccessError: Boolean = false
        ) : GoogleDriveProbe()
    }

    private fun probeGoogleDrive(
        url: HttpUrl,
        headers: Map<String, String>,
        activeClient: OkHttpClient
    ): GoogleDriveProbe {
        val req = Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .header("Range", "bytes=0-0")
            .get()
            .build()

        return activeClient.newCall(req).execute().use { resp ->
            val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()
            val contentDisposition = resp.header("Content-Disposition")
            // An actual .html file is still sent as an attachment, unlike Drive's own pages
            val isFile = resp.isSuccessful &&
                (contentDisposition != null || !contentType.equals("text/html", ignoreCase = true))
            if (isFile) {
                val isPartial = resp.code == 206
                val total = if (isPartial) {
                    resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                } else {
                    resp.header("Content-Length")?.toLongOrNull()
                }
                return@use GoogleDriveProbe.File(
                    url = resp.request.url.toString(),
                    fileName = contentDisposition
                        ?.let { extractFileName(it, "", contentType) }
                        ?.takeIf { it.isNotBlank() },
                    totalBytes = total ?: -1L,
                    supportsRange = isPartial,
                    mimeType = contentType
                )
            }

            val page = runCatching { resp.peekBody(MAX_GOOGLE_DRIVE_PAGE_BYTES).string() }.getOrDefault("")
            val confirmUrl = if (resp.isSuccessful) parseGoogleDriveConfirmUrl(resp.request.url, page) else null
            when {
                confirmUrl != null -> GoogleDriveProbe.Confirm(confirmUrl)
                resp.code == 429 || GOOGLE_DRIVE_QUOTA_REGEX.containsMatchIn(page) -> GoogleDriveProbe.Rejected(
                    FailureCategory.RATE_LIMITED,
                    "Too many people downloaded this file recently, so Google Drive blocked it for now (up to 24 hours)",
                    isAccessError = true
                )
                resp.request.url.host == "accounts.google.com" -> GoogleDriveProbe.Rejected(
                    FailureCategory.RESOLVER_FAILED,
                    "This file is private and needs a signed-in Google account",
                    isAccessError = true
                )
                resp.code == 404 -> GoogleDriveProbe.Rejected(
                    FailureCategory.FILE_NOT_FOUND,
                    "File not found, or it isn't shared with you (HTTP 404)",
                    isAccessError = true
                )
                resp.code >= 500 -> GoogleDriveProbe.Rejected(
                    FailureCategory.SERVER_ERROR,
                    "Google Drive returned HTTP ${resp.code}"
                )
                else -> GoogleDriveProbe.Rejected(
                    FailureCategory.RESOLVER_FAILED,
                    "Google Drive denied access to this file (HTTP ${resp.code}). It may be private",
                    isAccessError = true
                )
            }
        }
    }

    /**
     * Probes a direct HTTP/HTTPS URL via HEAD (with fallback to `Range: bytes=0-0` GET)
     * to determine filename, Content-Length, and byte-range support.
     */
    internal fun resolveDirect(
        url: String,
        customHeaders: Map<String, String>,
        userAgent: String,
        activeClient: OkHttpClient = httpClient
    ): ResolvedMedia {
        val baseHeaders = buildMap {
            put("User-Agent", sanitizeWebViewUserAgent(userAgent))
            putAll(customHeaders)
            val targetHost = extractNormalizedHost(url)
            if (targetHost != null && isPixeldrainHost(targetHost)) {
                put("Referer", "https://$targetHost/")
                put("Sec-Fetch-Site", "same-origin")
                put("Sec-Fetch-Mode", "navigate")
                put("Sec-Fetch-Dest", "document")
                put("Sec-Fetch-User", "?1")
            }
        }

        // Try HEAD first
        val headReq = Request.Builder().url(url).apply {
            baseHeaders.forEach { (k, v) -> header(k, v) }
            head()
        }.build()

        var contentLength = -1L
        var acceptRanges = false
        var contentDisposition: String? = null
        var contentType: String? = null
        var finalUrl = url
        var redirectedYtDlp: ResolvedMedia? = null

        runCatching {
            activeClient.newCall(headReq).execute().use { resp ->
                finalUrl = resp.request.url.toString()
                redirectedYtDlp = checkYtDlpRedirect(resp)
                if (redirectedYtDlp == null && resp.isSuccessful) {
                    contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    acceptRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    contentDisposition = resp.header("Content-Disposition")
                    contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()
                }
            }
        }
        redirectedYtDlp?.let { return it }

        // Many CDNs ignore HEAD or omit Accept-Ranges on HEAD; confirm with a 1-byte Range GET
        if (!acceptRanges || contentLength <= 0L) {
            val probeReq = Request.Builder().url(finalUrl).apply {
                baseHeaders.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=0-0")
                get()
            }.build()

            activeClient.newCall(probeReq).execute().use { resp ->
                finalUrl = resp.request.url.toString()
                checkYtDlpRedirect(resp)?.let { return it }
                if (!resp.isSuccessful && resp.code != 206) {
                    val retryAfterMs = SegmentedDownloadEngine.parseRetryAfterMs(resp.header("Retry-After"))
                    throw ChunkHttpException(
                        statusCode = resp.code,
                        retryAfterMs = retryAfterMs,
                        message = "HTTP ${resp.code} while probing URL"
                    )
                }
                if (resp.code == 206) {
                    acceptRanges = true
                    val cr = resp.header("Content-Range") // e.g. bytes 0-0/123456
                    val parsedTotal = cr?.substringAfterLast('/')?.toLongOrNull()
                    if (parsedTotal != null && parsedTotal > 0L) {
                        contentLength = parsedTotal
                    }
                } else if (resp.isSuccessful && contentLength <= 0L) {
                    contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                }
                if (contentDisposition == null) {
                    contentDisposition = resp.header("Content-Disposition")
                }
                if (contentType == null) {
                    contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()
                }
            }
        }

        if (isYtDlpUrl(finalUrl)) {
            return buildYtDlpResolvedMedia(finalUrl)
        }

        val fileName = extractFileName(contentDisposition, finalUrl, contentType)
        return ResolvedMedia(
            originalUrl = url,
            directUrl = finalUrl,
            fileName = sanitizeFileName(fileName),
            totalBytes = contentLength,
            supportsRange = acceptRanges && contentLength > 0L,
            mimeType = contentType ?: guessMimeFromFileName(fileName),
            headers = baseHeaders,
            sourceType = SourceType.DIRECT
        )
    }

    private fun checkYtDlpRedirect(resp: Response): ResolvedMedia? {
        val requestUrl = resp.request.url.toString()
        if (isYtDlpUrl(requestUrl)) {
            return buildYtDlpResolvedMedia(requestUrl)
        }
        val locationHeader = resp.header("Location") ?: return null
        val resolvedLocation = runCatching { resp.request.url.resolve(locationHeader)?.toString() }.getOrNull()
        if (!resolvedLocation.isNullOrBlank() && isYtDlpUrl(resolvedLocation)) {
            return buildYtDlpResolvedMedia(resolvedLocation)
        }
        return null
    }

    private fun buildYtDlpResolvedMedia(rawUrl: String): ResolvedMedia {
        val normalized = YtDlpEngine.normalizeYtDlpUrl(rawUrl)
        return ResolvedMedia(
            originalUrl = normalized,
            directUrl = normalized,
            fileName = YtDlpEngine.placeholderTitleForUrl(normalized),
            totalBytes = -1L,
            supportsRange = true,
            mimeType = "video/mp4",
            headers = emptyMap(),
            sourceType = SourceType.YTDLP,
            availableQualities = YtDlpEngine.defaultQualityPresets()
        )
    }

    companion object {
        private const val MAX_GOFILE_PAGES = 20
        private const val MAX_GOFILE_FOLDER_DEPTH = 3
        private const val MAX_GOFILE_FILES = 200
        private const val MAX_MEGA_FOLDER_FILES = 200

        /** Mega serves its API from mega.co.nz only; g.api.mega.nz does not exist in DNS. */
        internal const val DEFAULT_MEGA_API_URL = "https://g.api.mega.co.nz/cs"
        private const val MAX_PIXELDRAIN_LIST_FILES = 200

        private val PIXELDRAIN_DOMAINS = setOf(
            "pixeldrain.com",
            "pixeldrain.net",
            "pixeldrain.dev",
            "pixeldrain.eu"
        )
        private val PIXELDRAIN_FILE_PAGE_REGEX =
            Regex("""^/u/([A-Za-z0-9_-]+)/?$""", RegexOption.IGNORE_CASE)
        private val PIXELDRAIN_API_FILE_REGEX =
            Regex("""^/api/file/([A-Za-z0-9_-]+)/?$""", RegexOption.IGNORE_CASE)
        private val PIXELDRAIN_LIST_PAGE_REGEX =
            Regex("""^/l/([A-Za-z0-9_-]+)/?$""", RegexOption.IGNORE_CASE)
        private val PIXELDRAIN_FILESYSTEM_REGEX =
            Regex("""^/(?:d|api/filesystem)/([A-Za-z0-9_-]+)(?:/(.*))?$""", RegexOption.IGNORE_CASE)
        private val PIXELDRAIN_ITEM_FRAGMENT_REGEX =
            Regex("""(?:^|[&#])item=(\d+)""", RegexOption.IGNORE_CASE)
        private const val GOOGLE_DRIVE_LABEL = "Google Drive"
        private const val MAX_GOOGLE_DRIVE_PAGE_BYTES = 512L * 1024L
        private val GOOGLE_DRIVE_HOSTS = setOf(
            "drive.google.com",
            "docs.google.com",
            "drive.usercontent.google.com"
        )
        private val GOOGLE_DRIVE_ID_REGEX = Regex("""[A-Za-z0-9_-]{10,}""")
        private val GOOGLE_DRIVE_FILE_PATH_REGEX =
            Regex("""/file/(?:u/(\d+)/)?d/([A-Za-z0-9_-]{10,})(?:/|$)""")
        private val GOOGLE_DRIVE_FOLDER_PATH_REGEX =
            Regex("""/drive/(?:u/\d+/)?(?:mobile/)?folders/([A-Za-z0-9_-]{10,})(?:/|$)""")
        private val GOOGLE_DRIVE_USER_PATH_REGEX = Regex("""/u/(\d+)/""")
        private val GOOGLE_DRIVE_QUOTA_REGEX =
            Regex("""quota exceeded|too many users have viewed or downloaded""", RegexOption.IGNORE_CASE)
        private val HTML_FORM_REGEX =
            Regex("""<form\b([^>]*)>(.*?)</form>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val HTML_INPUT_REGEX = Regex("""<input\b([^>]*)>""", RegexOption.IGNORE_CASE)

        private val WEBVIEW_WV_TOKEN_REGEX = Regex(""";\s*wv\b""", RegexOption.IGNORE_CASE)
        private val WEBVIEW_VERSION_TOKEN_REGEX = Regex("""\bVersion/\d+(?:\.\d+)?\s+""", RegexOption.IGNORE_CASE)

        private val GOOGLE_DRIVE_KEY_REGEX = Regex("""[A-Za-z0-9_-]+""")

        private val GOFILE_AUTH_RETRY_STATUSES = setOf(
            "error-notPremium",
            "error-token",
            "error-wrongToken",
            "error-accountId"
        )

        private val MEGA_FILE_REGEX =
            Regex("""mega(?:\.co)?\.nz/(?:file|embed)/([A-Za-z0-9_-]+)#([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
        private val MEGA_LEGACY_REGEX =
            Regex("""mega(?:\.co)?\.nz/#!([A-Za-z0-9_-]+)!([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
        private val MEGA_FOLDER_REGEX =
            Regex(
                """mega(?:\.co)?\.nz/folder/([A-Za-z0-9_-]+)#([A-Za-z0-9_-]+)(?:/(file|folder)/([A-Za-z0-9_-]+))?""",
                RegexOption.IGNORE_CASE
            )
        private val MEGA_LEGACY_FOLDER_REGEX =
            Regex(
                """mega(?:\.co)?\.nz/#F!([A-Za-z0-9_-]+)!([A-Za-z0-9_-]+)(?:!([A-Za-z0-9_-]+))?""",
                RegexOption.IGNORE_CASE
            )
        private val GOFILE_REGEX =
            Regex("""(?:^|://|[/.])gofile\.io/d/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
        private val GOFILE_ACCOUNT_TOKEN_COOKIE =
            Regex("""(?:^|;\s*)accountToken=([A-Za-z0-9_-]+)""")
        private val CONTENT_DISP_UTF8 =
            Regex("""filename\*\s*=\s*UTF-8''([^;\r\n]+)""", RegexOption.IGNORE_CASE)
        private val CONTENT_DISP_PLAIN =
            Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)

        private val YOUTUBE_HOSTS = setOf(
            "youtube.com",
            "youtu.be",
            "youtube-nocookie.com"
        )

        private val BILIBILI_HOSTS = setOf(
            "bilibili.com",
            "bilibili.tv",
            "biliintl.com",
            "b23.tv",
            "bili2233.cn"
        )

        private val FACEBOOK_HOSTS = setOf(
            "facebook.com",
            "fb.watch",
            "fb.com"
        )

        private val INSTAGRAM_HOSTS = setOf(
            "instagram.com",
            "instagr.am"
        )

        private val TIKTOK_HOSTS = setOf(
            "tiktok.com"
        )

        private val TIKTOK_EXACT_HOSTS = setOf(
            "tiktokv.com"
        )

        private val YTDLP_HOSTS = YOUTUBE_HOSTS + BILIBILI_HOSTS + FACEBOOK_HOSTS + INSTAGRAM_HOSTS + TIKTOK_HOSTS

        data class ParsedMegaLink(val fileId: String, val key: String)

        sealed class ParsedPixeldrainTarget {
            abstract val host: String

            data class File(
                override val host: String,
                val fileId: String,
                val rawQuery: String? = null
            ) : ParsedPixeldrainTarget()

            data class FileList(
                override val host: String,
                val listId: String,
                val itemIndex: Int? = null
            ) : ParsedPixeldrainTarget()

            data class Filesystem(
                override val host: String,
                val fsId: String,
                val subPath: String? = null
            ) : ParsedPixeldrainTarget()
        }

        sealed class ParsedGoogleDriveTarget {
            data class File(
                val fileId: String,
                val resourceKey: String? = null,
                val authUser: String? = null
            ) : ParsedGoogleDriveTarget() {
                fun toShareUrl(): String {
                    val query = listOfNotNull(
                        resourceKey?.let { "resourcekey=$it" },
                        authUser?.let { "authuser=$it" }
                    ).joinToString("&")
                    val base = "https://drive.google.com/file/d/$fileId/view"
                    return if (query.isEmpty()) base else "$base?$query"
                }
            }

            data class Folder(val folderId: String) : ParsedGoogleDriveTarget()
        }

        sealed class ParsedMegaTarget {
            data class File(val fileId: String, val key: String) : ParsedMegaTarget()
            data class Folder(
                val folderId: String,
                val key: String,
                val targetFileId: String? = null,
                val targetSubFolderId: String? = null
            ) : ParsedMegaTarget()
        }

        fun isMegaUrl(url: String): Boolean = parseMegaLink(url) != null

        fun isGoFileUrl(url: String): Boolean = extractGoFileContentId(url) != null

        fun isPixeldrainHost(host: String?): Boolean {
            val normalized = host?.trim()?.lowercase()?.removePrefix("www.") ?: return false
            return PIXELDRAIN_DOMAINS.any { domain -> normalized == domain || normalized.endsWith(".$domain") }
        }

        fun isPixeldrainUrl(url: String): Boolean = parsePixeldrainLink(url) != null

        fun isGoogleDriveUrl(url: String): Boolean = parseGoogleDriveLink(url) != null

        fun parseGoogleDriveLink(url: String): ParsedGoogleDriveTarget? {
            val trimmed = url.trim()
            val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            val parsed = candidate.toHttpUrlOrNull() ?: return null
            if (parsed.host !in GOOGLE_DRIVE_HOSTS) return null

            val path = parsed.encodedPath
            GOOGLE_DRIVE_FOLDER_PATH_REGEX.find(path)?.let {
                return ParsedGoogleDriveTarget.Folder(it.groupValues[1])
            }
            val queryId = parsed.queryParameter("id")?.takeIf { GOOGLE_DRIVE_ID_REGEX.matches(it) }
            val action = path.trimEnd('/').substringAfterLast('/')
            if (queryId != null && (action == "folderview" || action == "embeddedfolderview")) {
                return ParsedGoogleDriveTarget.Folder(queryId)
            }

            val fileMatch = GOOGLE_DRIVE_FILE_PATH_REGEX.find(path)
            val fileId = fileMatch?.groupValues?.get(2)
                ?: queryId?.takeIf { action == "uc" || action == "open" || action == "download" }
                ?: return null
            val authUser = parsed.queryParameter("authuser")
                ?: fileMatch?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
                ?: GOOGLE_DRIVE_USER_PATH_REGEX.find(path)?.groupValues?.get(1)
            return ParsedGoogleDriveTarget.File(
                fileId = fileId,
                resourceKey = parsed.queryParameter("resourcekey")?.takeIf { GOOGLE_DRIVE_KEY_REGEX.matches(it) },
                authUser = authUser?.takeIf { user -> user != "0" && user.isNotEmpty() && user.all { it.isDigit() } }
            )
        }

        /** Rebuilds the URL behind the "Download anyway" button of Drive's virus-scan warning page. */
        internal fun parseGoogleDriveConfirmUrl(pageUrl: HttpUrl, html: String): HttpUrl? {
            val form = HTML_FORM_REGEX.findAll(html)
                .firstOrNull { htmlAttribute(it.groupValues[1], "id") == "download-form" }
                ?: return null
            val action = htmlAttribute(form.groupValues[1], "action") ?: return null
            // The request carries Google cookies, so never follow the form to another host
            val base = pageUrl.resolve(action)
                ?.takeIf { it.host == pageUrl.host || it.host in GOOGLE_DRIVE_HOSTS }
                ?: return null
            val builder = base.newBuilder()
            HTML_INPUT_REGEX.findAll(form.groupValues[2]).forEach { input ->
                val name = htmlAttribute(input.groupValues[1], "name")?.takeIf { it.isNotBlank() } ?: return@forEach
                builder.setQueryParameter(name, htmlAttribute(input.groupValues[1], "value").orEmpty())
            }
            return builder.build()
        }

        private fun htmlAttribute(attributes: String, name: String): String? =
            Regex("""(?:^|\s)$name\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
                .find(attributes)
                ?.let { match -> match.groupValues[1].ifEmpty { match.groupValues[2] } }
                ?.replace("&amp;", "&")

        fun isPixeldrainDirectFileUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return false
            val host = extractNormalizedHost(trimmed) ?: return false
            if (!isPixeldrainHost(host)) return false
            val path = trimmed.substringAfter("://", trimmed)
                .substringAfter('/', "")
                .substringBefore('?')
                .substringBefore('#')
                .let { "/$it" }
            return PIXELDRAIN_API_FILE_REGEX.matches(path)
        }

        fun buildPixeldrainViewerUrl(url: String): String? {
            return when (val target = parsePixeldrainLink(url)) {
                is ParsedPixeldrainTarget.File -> "https://${target.host}/u/${target.fileId}"
                is ParsedPixeldrainTarget.FileList -> "https://${target.host}/l/${target.listId}"
                is ParsedPixeldrainTarget.Filesystem -> {
                    val sub = target.subPath?.trimStart('/')?.takeIf { it.isNotBlank() }
                    if (sub != null) "https://${target.host}/d/${target.fsId}/$sub" else "https://${target.host}/d/${target.fsId}"
                }
                null -> null
            }
        }

        fun parsePixeldrainLink(url: String): ParsedPixeldrainTarget? {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return null
            val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            val host = extractNormalizedHost(candidate) ?: return null
            if (!isPixeldrainHost(host)) return null

            val afterHost = candidate.substringAfter("://", "")
                .substringAfter('/', "")
            val rawFragment = afterHost.substringAfter('#', "").takeIf { afterHost.contains('#') }
            val beforeFragment = afterHost.substringBefore('#')
            val rawQuery = beforeFragment.substringAfter('?', "").takeIf { beforeFragment.contains('?') }
            val path = "/${beforeFragment.substringBefore('?')}"

            PIXELDRAIN_FILE_PAGE_REGEX.matchEntire(path)?.let { match ->
                return ParsedPixeldrainTarget.File(host = host, fileId = match.groupValues[1])
            }
            PIXELDRAIN_API_FILE_REGEX.matchEntire(path)?.let { match ->
                return ParsedPixeldrainTarget.File(
                    host = host,
                    fileId = match.groupValues[1],
                    rawQuery = rawQuery
                )
            }
            PIXELDRAIN_LIST_PAGE_REGEX.matchEntire(path)?.let { match ->
                val itemIdx = rawFragment?.let { frag ->
                    PIXELDRAIN_ITEM_FRAGMENT_REGEX.find(frag)?.groupValues?.getOrNull(1)?.toIntOrNull()
                }
                return ParsedPixeldrainTarget.FileList(
                    host = host,
                    listId = match.groupValues[1],
                    itemIndex = itemIdx
                )
            }
            PIXELDRAIN_FILESYSTEM_REGEX.matchEntire(path)?.let { match ->
                val sub = match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
                return ParsedPixeldrainTarget.Filesystem(
                    host = host,
                    fsId = match.groupValues[1],
                    subPath = sub
                )
            }
            return null
        }

        fun buildPixeldrainHeaders(
            host: String,
            refererPath: String,
            userAgent: String,
            cookie: String? = null,
            isApiMetadata: Boolean = false
        ): Map<String, String> = buildMap {
            val normalizedHost = host.trim().lowercase().removePrefix("www.").ifBlank { "pixeldrain.com" }
            val normalizedRefererPath = if (refererPath.startsWith("/")) refererPath else "/$refererPath"
            put("User-Agent", sanitizeWebViewUserAgent(userAgent))
            put("Referer", "https://$normalizedHost$normalizedRefererPath")
            put("Sec-Fetch-Site", "same-origin")
            if (isApiMetadata) {
                put("Accept", "application/json, text/plain, */*")
                put("Sec-Fetch-Mode", "cors")
                put("Sec-Fetch-Dest", "empty")
            } else {
                put("Accept", "*/*")
                put("Sec-Fetch-Mode", "navigate")
                put("Sec-Fetch-Dest", "document")
                put("Sec-Fetch-User", "?1")
            }
            if (!cookie.isNullOrBlank()) {
                put("Cookie", cookie)
            }
        }

        fun sanitizeWebViewUserAgent(rawUa: String?): String {
            val trimmed = rawUa?.trim().orEmpty()
            if (trimmed.isBlank()) return AppSettings.DEFAULT_USER_AGENT
            return trimmed
                .replace(WEBVIEW_WV_TOKEN_REGEX, "")
                .replace(WEBVIEW_VERSION_TOKEN_REGEX, "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
                .ifBlank { AppSettings.DEFAULT_USER_AGENT }
        }

        internal fun mergeCookieHeaderValues(vararg cookieStrings: String?): String? {
            val merged = LinkedHashMap<String, String>()
            cookieStrings.forEach { raw ->
                if (raw.isNullOrBlank()) return@forEach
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
            return merged.entries
                .joinToString("; ") { (k, v) -> "$k=$v" }
                .takeIf { it.isNotBlank() }
        }

        fun isGoFileDirectDownloadUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            if (host != "gofile.io" && !host.endsWith(".gofile.io")) return false
            val path = url.substringAfter("://", url)
                .substringAfter('/', "")
                .substringBefore('?')
                .substringBefore('#')
                .lowercase()
            return path.startsWith("download/") || path == "download"
        }

        internal fun extractGoFileAccountToken(headers: Map<String, String>): String? {
            val cookieHeader = findHeaderIgnoreCase(headers, "Cookie") ?: return null
            return GOFILE_ACCOUNT_TOKEN_COOKIE.find(cookieHeader)
                ?.groupValues
                ?.getOrNull(1)
                ?.takeIf { it.isNotBlank() }
        }

        private fun findHeaderIgnoreCase(headers: Map<String, String>, name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        internal fun extractNormalizedHost(url: String): String? {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return null
            val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            val uriHost = runCatching { URI(candidate).host }.getOrNull()
            if (!uriHost.isNullOrBlank()) {
                return uriHost.lowercase().removePrefix("www.")
            }
            val afterScheme = candidate.substringAfter("://", "")
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val hostPart = authority.substringAfterLast('@').substringBefore(':')
            return hostPart.lowercase().removePrefix("www.").takeIf { it.isNotBlank() && !it.contains(' ') }
        }

        private fun hostMatchesDomains(host: String, domains: Set<String>): Boolean =
            domains.any { domain -> host == domain || host.endsWith(".$domain") }

        fun isYouTubeUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            return hostMatchesDomains(host, YOUTUBE_HOSTS)
        }

        fun isYouTubeShortsUrl(url: String): Boolean {
            if (!isYouTubeUrl(url)) return false
            val path = runCatching {
                val trimmed = url.trim()
                val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
                URI(candidate).rawPath.orEmpty()
            }.getOrElse {
                url.substringAfter("://", url).substringAfter('/', "").let { "/$it" }
            }.lowercase()
            return path.startsWith("/shorts/") ||
                path == "/shorts" ||
                path.startsWith("/reel/") ||
                path.startsWith("/reels/")
        }

        fun isBilibiliUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            return hostMatchesDomains(host, BILIBILI_HOSTS)
        }

        fun isFacebookUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            return hostMatchesDomains(host, FACEBOOK_HOSTS)
        }

        fun isInstagramUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            return hostMatchesDomains(host, INSTAGRAM_HOSTS)
        }

        fun isTikTokUrl(url: String): Boolean {
            val host = extractNormalizedHost(url) ?: return false
            return hostMatchesDomains(host, TIKTOK_HOSTS) || host in TIKTOK_EXACT_HOSTS
        }

        fun detectVideoPlatformLabel(url: String): String? = when {
            isYouTubeShortsUrl(url) -> "YouTube Shorts"
            isYouTubeUrl(url) -> "YouTube"
            isTikTokUrl(url) -> "TikTok"
            isInstagramUrl(url) -> "Instagram"
            isFacebookUrl(url) -> "Facebook"
            isBilibiliUrl(url) -> "Bilibili"
            else -> null
        }

        fun isYtDlpUrl(url: String): Boolean {
            val host = extractNormalizedHost(url)
            if (!host.isNullOrBlank()) {
                return hostMatchesDomains(host, YTDLP_HOSTS) || host in TIKTOK_EXACT_HOSTS
            }
            val lower = url.trim().lowercase()
            val allDomains = YTDLP_HOSTS + TIKTOK_EXACT_HOSTS
            return allDomains.any { domain ->
                lower.contains("://$domain") ||
                    lower.contains(".$domain") ||
                    lower.startsWith("$domain/")
            }
        }

        fun parseMegaUrl(url: String): ParsedMegaLink? {
            return when (val target = parseMegaLink(url)) {
                is ParsedMegaTarget.File -> ParsedMegaLink(target.fileId, target.key)
                else -> null
            }
        }

        fun parseMegaLink(url: String): ParsedMegaTarget? {
            MEGA_FILE_REGEX.find(url)?.let {
                return ParsedMegaTarget.File(it.groupValues[1], it.groupValues[2])
            }
            MEGA_LEGACY_REGEX.find(url)?.let {
                return ParsedMegaTarget.File(it.groupValues[1], it.groupValues[2])
            }
            MEGA_FOLDER_REGEX.find(url)?.let {
                val subType = it.groupValues[3].lowercase()
                val subId = it.groupValues[4].takeIf { s -> s.isNotBlank() }
                return ParsedMegaTarget.Folder(
                    folderId = it.groupValues[1],
                    key = it.groupValues[2],
                    targetFileId = if (subType == "file") subId else null,
                    targetSubFolderId = if (subType == "folder") subId else null
                )
            }
            MEGA_LEGACY_FOLDER_REGEX.find(url)?.let {
                val subId = it.groupValues[3].takeIf { s -> s.isNotBlank() }
                return ParsedMegaTarget.Folder(
                    folderId = it.groupValues[1],
                    key = it.groupValues[2],
                    targetFileId = subId
                )
            }
            return null
        }

        fun extractGoFileContentId(url: String): String? =
            GOFILE_REGEX.find(url)?.groupValues?.getOrNull(1)

        fun extractFileName(
            contentDisposition: String?,
            url: String,
            mimeType: String?
        ): String {
            if (!contentDisposition.isNullOrBlank()) {
                CONTENT_DISP_UTF8.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { encoded ->
                    return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
                }
                CONTENT_DISP_PLAIN.find(contentDisposition)?.groupValues?.getOrNull(1)?.let { plain ->
                    return plain.trim()
                }
            }
            val pathSegment = url.substringBefore('?').substringBefore('#')
                .substringAfterLast('/')
                .let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                .trim()

            if (pathSegment.isNotBlank() && pathSegment.contains('.')) {
                return pathSegment
            }
            val ext = mimeToExtension(mimeType)
            return if (pathSegment.isNotBlank()) "$pathSegment.$ext" else "download_${System.currentTimeMillis()}.$ext"
        }

        fun sanitizeFileName(name: String): String {
            val cleaned = name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
            return cleaned.ifBlank { "download_${System.currentTimeMillis()}.bin" }
        }

        fun mimeToExtension(mimeType: String?): String = when (mimeType?.lowercase()) {
            "video/mp4" -> "mp4"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-msvideo" -> "avi"
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "audio/ogg", "audio/opus" -> "opus"
            "audio/flac" -> "flac"
            "audio/wav", "audio/x-wav" -> "wav"
            "application/zip", "application/x-zip-compressed" -> "zip"
            "application/vnd.rar", "application/x-rar-compressed" -> "rar"
            "application/x-7z-compressed" -> "7z"
            "application/x-tar" -> "tar"
            "application/gzip", "application/x-gzip" -> "gz"
            "application/x-bzip2" -> "bz2"
            "application/x-xz" -> "xz"
            "application/zstd" -> "zst"
            else -> "bin"
        }

        fun guessMimeFromFileName(name: String): String? {
            return when (name.substringAfterLast('.', "").lowercase()) {
                "mp4", "m4v" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "avi" -> "video/x-msvideo"
                "flv" -> "video/x-flv"
                "ts" -> "video/mp2t"
                "mp3" -> "audio/mpeg"
                "m4a", "aac" -> "audio/mp4"
                "opus" -> "audio/opus"
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "zip" -> "application/zip"
                "rar" -> "application/vnd.rar"
                "7z" -> "application/x-7z-compressed"
                "tar" -> "application/x-tar"
                "gz", "tgz" -> "application/gzip"
                "bz2", "tbz2" -> "application/x-bzip2"
                "xz", "txz" -> "application/x-xz"
                "zst" -> "application/zstd"
                "vtt" -> "text/vtt"
                "srt" -> "application/x-subrip"
                "ass", "ssa" -> "text/x-ssa"
                "lrc" -> "text/plain"
                "ttml" -> "application/ttml+xml"
                else -> null
            }
        }

        fun isLikelyVideoFile(name: String, mimeType: String?): Boolean {
            if (mimeType?.startsWith("video/", ignoreCase = true) == true) return true
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in setOf("mp4", "mkv", "webm", "mov", "avi", "flv", "wmv", "ts", "m4v", "3gp")
        }

        fun isLikelyAudioFile(name: String, mimeType: String?): Boolean {
            if (mimeType?.startsWith("audio/", ignoreCase = true) == true) return true
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "mka", "wma")
        }

        private val COMPRESSED_EXTENSIONS = setOf(
            "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "cab", "lzma"
        )

        private val COMPRESSED_MIME_TYPES = setOf(
            "application/zip",
            "application/x-zip-compressed",
            "application/x-rar-compressed",
            "application/vnd.rar",
            "application/x-7z-compressed",
            "application/gzip",
            "application/x-gzip",
            "application/x-tar",
            "application/x-bzip2",
            "application/x-xz",
            "application/zstd",
            "application/x-compressed"
        )

        fun isLikelyCompressedFile(name: String, mimeType: String?): Boolean {
            val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase()
            if (normalizedMime != null && normalizedMime in COMPRESSED_MIME_TYPES) return true
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in COMPRESSED_EXTENSIONS
        }

        fun classifyCategory(name: String, mimeType: String?): DownloadCategory = when {
            isLikelyVideoFile(name, mimeType) -> DownloadCategory.VIDEOS
            isLikelyAudioFile(name, mimeType) -> DownloadCategory.MUSICS
            isLikelyCompressedFile(name, mimeType) -> DownloadCategory.COMPRESSED
            else -> DownloadCategory.OTHERS
        }

        fun parseHeadersText(raw: String): Map<String, String> = buildMap {
            raw.lineSequence().forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        put(key, value)
                    }
                }
            }
        }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun describeMegaError(code: Int): String = when (code) {
            -2 -> "Invalid arguments"
            -9 -> "File or folder not found"
            -11 -> "Access denied"
            -16 -> "Account blocked"
            -17 -> "Bandwidth quota exceeded"
            -18 -> "Resource temporarily unavailable"
            else -> "API failure"
        }
    }
}
