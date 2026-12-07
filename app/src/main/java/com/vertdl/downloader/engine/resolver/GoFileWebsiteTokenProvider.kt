package com.vertdl.downloader.engine.resolver

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class GoFileWtSignature(
    val websiteToken: String,
    val userAgent: String,
    val browserLanguage: String
)

interface GoFileWebsiteTokenProvider {
    suspend fun generateWebsiteToken(
        accountToken: String,
        userAgent: String,
        httpClient: OkHttpClient
    ): GoFileWtSignature

    fun invalidateCache() {}
}

/**
 * Pure-JVM fallback token generator matching GoFile's `wt.obf.js` SHA-256 formula.
 * Used in unit tests and as a resilience fallback if Android WebView is unavailable.
 */
class FallbackGoFileWebsiteTokenProvider(
    private val salt: String = DEFAULT_WT_SALT,
    private val languageProvider: () -> String = { Locale.getDefault().toLanguageTag().ifBlank { "en-US" } },
    private val epochSecondsProvider: () -> Long = { System.currentTimeMillis() / 1000L }
) : GoFileWebsiteTokenProvider {

    override suspend fun generateWebsiteToken(
        accountToken: String,
        userAgent: String,
        httpClient: OkHttpClient
    ): GoFileWtSignature {
        val lang = languageProvider().ifBlank { "en-US" }
        val wt = computeWebsiteToken(
            userAgent = userAgent,
            language = lang,
            accountToken = accountToken,
            epochSeconds = epochSecondsProvider(),
            salt = salt
        )
        return GoFileWtSignature(
            websiteToken = wt,
            userAgent = userAgent,
            browserLanguage = lang
        )
    }

    companion object {
        const val DEFAULT_WT_SALT: String = "12af056dacea0b"
        const val WINDOW_SECONDS: Long = 14_400L

        fun computeWebsiteToken(
            userAgent: String,
            language: String,
            accountToken: String,
            epochSeconds: Long,
            salt: String = DEFAULT_WT_SALT
        ): String {
            val window = epochSeconds / WINDOW_SECONDS
            val raw = "$userAgent::$language::$accountToken::$window::$salt"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Fetches GoFile's live `/js/wt.obf.js` script and evaluates its `generateWT(token)` inside
 * an isolated offscreen Android WebView so rotating server-side secrets never go stale.
 */
class WebViewGoFileTokenProvider(
    private val context: Context,
    private val fallback: GoFileWebsiteTokenProvider = FallbackGoFileWebsiteTokenProvider()
) : GoFileWebsiteTokenProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    @Volatile
    private var cachedScript: String? = null

    @Volatile
    private var cachedScriptAtMs: Long = 0L

    @Volatile
    private var scriptVersion: Long = 0L

    private var webView: WebView? = null
    private var loadedScriptVersion: Long = -1L
    private var loadedUserAgent: String? = null

    override fun invalidateCache() {
        cachedScript = null
        cachedScriptAtMs = 0L
    }

    override suspend fun generateWebsiteToken(
        accountToken: String,
        userAgent: String,
        httpClient: OkHttpClient
    ): GoFileWtSignature = mutex.withLock {
        val (script, version) = loadFreshScript(userAgent, httpClient)
        runCatching {
            evaluateInWebView(
                script = script,
                version = version,
                accountToken = accountToken,
                userAgent = userAgent
            )
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            Log.w(LOG_TAG, "WebView wt.obf.js evaluation failed; falling back to local hash", err)
            fallback.generateWebsiteToken(accountToken, userAgent, httpClient)
        }
    }

    private suspend fun loadFreshScript(
        userAgent: String,
        httpClient: OkHttpClient
    ): Pair<String, Long> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = cachedScript
        if (!existing.isNullOrBlank() && now - cachedScriptAtMs < SCRIPT_CACHE_TTL_MS) {
            return@withContext existing to scriptVersion
        }

        val req = Request.Builder()
            .url(WT_SCRIPT_URL)
            .header("User-Agent", userAgent)
            .header("Referer", "https://gofile.io/")
            .header("Accept", "*/*")
            .get()
            .build()

        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Failed to fetch GoFile wt.obf.js (HTTP ${resp.code})")
            }
            resp.body?.string()?.takeIf { it.isNotBlank() }
                ?: throw IOException("Empty GoFile wt.obf.js response")
        }

        val nextVersion = scriptVersion + 1L
        cachedScript = body
        cachedScriptAtMs = now
        scriptVersion = nextVersion
        body to nextVersion
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun evaluateInWebView(
        script: String,
        version: Long,
        accountToken: String,
        userAgent: String
    ): GoFileWtSignature = withTimeout(EVAL_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            val wv = webView ?: WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                webView = this
            }

            if (loadedScriptVersion != version || loadedUserAgent != userAgent) {
                val pageReady = CompletableDeferred<Unit>()
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!pageReady.isCompleted) {
                            pageReady.complete(Unit)
                        }
                    }
                }
                wv.settings.userAgentString = userAgent
                wv.loadDataWithBaseURL(
                    "https://gofile.io/",
                    BLANK_HTML,
                    "text/html",
                    "UTF-8",
                    null
                )
                pageReady.await()
                evalJs(wv, script)
                loadedScriptVersion = version
                loadedUserAgent = userAgent
            }

            val encodedToken = json.encodeToString(accountToken)
            val invokeJs = """
                (function() {
                    try {
                        if (typeof generateWT !== 'function') {
                            return JSON.stringify({ error: 'generateWT not defined' });
                        }
                        var wt = generateWT($encodedToken);
                        return JSON.stringify({
                            wt: String(wt || ''),
                            ua: String((navigator && navigator.userAgent) || ''),
                            bl: String((navigator && navigator.language) || '')
                        });
                    } catch (e) {
                        return JSON.stringify({ error: String(e && e.message ? e.message : e) });
                    }
                })();
            """.trimIndent()

            val raw = evalJs(wv, invokeJs)
            parseEvalResult(raw, fallbackUa = userAgent)
        }
    }

    private suspend fun evalJs(webView: WebView, script: String): String {
        val deferred = CompletableDeferred<String>()
        webView.evaluateJavascript(script) { result ->
            if (!deferred.isCompleted) {
                deferred.complete(result ?: "null")
            }
        }
        return deferred.await()
    }

    private fun parseEvalResult(raw: String, fallbackUa: String): GoFileWtSignature {
        val unwrapped = runCatching {
            val elem = json.parseToJsonElement(raw)
            elem.jsonPrimitive.contentOrNull
        }.getOrNull() ?: throw IOException("Unexpected WebView evaluation result")

        val obj = json.parseToJsonElement(unwrapped).jsonObject
        val error = obj["error"]?.jsonPrimitive?.contentOrNull
        if (!error.isNullOrBlank()) {
            throw IOException("GoFile wt.obf.js error: $error")
        }
        val wt = obj["wt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("GoFile wt.obf.js returned empty token")
        val ua = obj["ua"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackUa
        val bl = obj["bl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "en-US"
        return GoFileWtSignature(
            websiteToken = wt,
            userAgent = ua,
            browserLanguage = bl
        )
    }

    companion object {
        private const val LOG_TAG = "VertDlGoFileWt"
        const val WT_SCRIPT_URL = "https://gofile.io/js/wt.obf.js"
        private const val SCRIPT_CACHE_TTL_MS = 30 * 60 * 1000L // 30 min (well under GoFile's 6h gate)
        private const val EVAL_TIMEOUT_MS = 12_000L
        private const val BLANK_HTML = "<!doctype html><html><head><meta charset=\"utf-8\"></head><body></body></html>"
    }
}
