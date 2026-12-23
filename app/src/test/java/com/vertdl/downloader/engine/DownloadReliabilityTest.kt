package com.vertdl.downloader.engine

import android.net.Uri
import com.vertdl.downloader.data.db.DownloadDao
import com.vertdl.downloader.data.db.DownloadTaskEntity
import com.vertdl.downloader.data.model.ChunkSegment
import com.vertdl.downloader.data.model.DownloadStatus
import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.data.settings.AppSettings
import com.vertdl.downloader.data.settings.SettingsRepository
import com.vertdl.downloader.engine.download.SegmentedDownloadEngine
import com.vertdl.downloader.engine.ffmpeg.FfmpegAudioConverter
import com.vertdl.downloader.engine.network.BrowserHeaderInterceptor
import com.vertdl.downloader.engine.resolver.LinkResolver
import com.vertdl.downloader.engine.resolver.LinkResolver.Companion.ParsedGoogleDriveTarget
import com.vertdl.downloader.util.MediaStoreHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Covers Google Drive links, link refresh, corrupt-resume protection, and exporting files exactly once. */
class DownloadReliabilityTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val server = MockWebServer()
    private lateinit var tmpDir: File
    private val fileId = "1AbCdEfGhIjKlMnOpQrStUvWxYz012345"

    @Before
    fun setUp() {
        tmpDir = Files.createTempDirectory("vertdl_reliability").toFile()
        server.start()
    }

    @After
    fun tearDown() {
        unmockkAll()
        server.shutdown()
        tmpDir.deleteRecursively()
    }

    // region Google Drive

    @Test
    fun `google drive links are recognized in all common forms`() {
        val fileUrls = listOf(
            "https://drive.google.com/file/d/$fileId/view?usp=sharing",
            "https://drive.google.com/file/u/0/d/$fileId/edit",
            "https://drive.google.com/open?id=$fileId",
            "https://drive.google.com/uc?export=download&id=$fileId",
            "https://docs.google.com/uc?id=$fileId",
            "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t&uuid=old&at=expired"
        )
        fileUrls.forEach { url ->
            assertEquals(url, fileId, (LinkResolver.parseGoogleDriveLink(url) as? ParsedGoogleDriveTarget.File)?.fileId)
        }
        assertTrue(
            LinkResolver.parseGoogleDriveLink("https://drive.google.com/drive/folders/$fileId")
                is ParsedGoogleDriveTarget.Folder
        )
        assertNull(LinkResolver.parseGoogleDriveLink("https://drive.google.com/drive/my-drive"))
        assertNull(LinkResolver.parseGoogleDriveLink("https://example.com/file/d/$fileId/view"))
    }

    @Test
    fun `google hosts never get the cross-site cors headers that drive answers with 403`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(BrowserHeaderInterceptor())
            .dns(loopbackDns())
            .build()
        server.enqueue(MockResponse())
        server.enqueue(MockResponse())
        listOf("drive.usercontent.google.com", "example.com").forEach { host ->
            val request = okhttp3.Request.Builder()
                .url("http://$host:${server.port}/file")
                .header("Referer", "https://drive.google.com/")
                .build()
            client.newCall(request).execute().close()
        }

        val drive = server.takeRequest()
        assertEquals("none", drive.getHeader("Sec-Fetch-Site"))
        assertEquals("navigate", drive.getHeader("Sec-Fetch-Mode"))
        assertEquals("document", drive.getHeader("Sec-Fetch-Dest"))
        val other = server.takeRequest()
        assertEquals("cross-site", other.getHeader("Sec-Fetch-Site"))
        assertEquals("cors", other.getHeader("Sec-Fetch-Mode"))
    }

    @Test
    fun `google drive scan warning is confirmed and tokens of the captured link are dropped`() = runBlocking<Unit> {
        server.enqueue(
            html(
                """<html><title>Google Drive - Virus scan warning</title>
                <form id="download-form" action="${server.url("/download")}" method="get">
                <input type="submit" value="Download anyway"/>
                <input type="hidden" name="id" value="$fileId"><input type="hidden" name="confirm" value="t">
                <input type="hidden" name="uuid" value="fresh-uuid"><input type="hidden" name="at" value="a&amp;b"></form>"""
            )
        )
        server.enqueue(driveFile("movie.mkv", 13_000_000_000L))

        val media = resolver().resolve(
            "https://drive.usercontent.google.com/download?id=$fileId&uuid=old&at=expired"
        ).single()

        assertEquals("movie.mkv", media.fileName)
        assertEquals(13_000_000_000L, media.totalBytes)
        assertEquals(SourceType.GDRIVE, media.sourceType)
        assertEquals("https://drive.google.com/file/d/$fileId/view", media.originalUrl)
        assertTrue(media.supportsRange)
        assertFalse(server.takeRequest().path!!.contains("expired"))
        val confirmed = server.takeRequest().requestUrl!!
        assertEquals("fresh-uuid", confirmed.queryParameter("uuid"))
        assertEquals("a&b", confirmed.queryParameter("at"))
    }

    @Test
    fun `google drive falls back to anonymous access when the signed-in account is refused`() = runBlocking<Unit> {
        server.enqueue(html("<html>denied</html>").setResponseCode(403))
        server.enqueue(driveFile("public.zip", 1000L))

        val media = resolver(cookies = "SID=wrong-account").resolve("https://drive.google.com/open?id=$fileId").single()

        assertEquals("SID=wrong-account", server.takeRequest().getHeader("Cookie"))
        assertNull(server.takeRequest().getHeader("Cookie"))
        assertFalse(media.headers.containsKey("Cookie"))
    }

    @Test
    fun `google drive quota page is reported instead of downloaded`() = runBlocking<Unit> {
        server.enqueue(
            html(
                "<html><title>Google Drive - Quota exceeded</title>" +
                    "<p>Too many users have viewed or downloaded this file recently.</p></html>"
            )
        )
        try {
            resolver().resolve("https://drive.google.com/open?id=$fileId")
            fail("Expected the quota error")
        } catch (e: LinkResolutionException) {
            assertEquals(FailureCategory.RATE_LIMITED, e.category)
        }
    }

    // endregion

    // region Engine

    @Test
    fun `temporary drive 403 is retried with the saved progress`() = runBlocking<Unit> {
        val content = bytes(400_000)
        val failures = AtomicInteger(2)
        server.dispatcher = rangeDispatcher(content) { if (failures.getAndDecrement() > 0) 403 else null }
        val out = File(tmpDir, "drive.bin")

        engine(OkHttpClient.Builder().dns(loopbackDns()).build()).download(
            directUrl = "http://drive.usercontent.google.com:${server.port}/download",
            headers = emptyMap(),
            outputFile = out,
            totalBytes = content.size.toLong(),
            supportsRange = true,
            threadCount = 1,
            existingChunks = emptyList(),
            onProgress = {}
        )
        assertArrayEquals(content, out.readBytes())
    }

    @Test
    fun `resuming never writes a full 200 response at the resume offset`() = runBlocking<Unit> {
        val content = bytes(400_000)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setResponseCode(200).setBody(Buffer().write(content))
        }
        val out = File(tmpDir, "resume.bin").apply { writeBytes(content.copyOf(200_000) + ByteArray(200_000)) }
        runCatching {
            engine().download(
                directUrl = server.url("/f").toString(),
                headers = emptyMap(),
                outputFile = out,
                totalBytes = content.size.toLong(),
                supportsRange = true,
                threadCount = 1,
                existingChunks = listOf(ChunkSegment(0, 0L, 399_999L, 200_000L, active = false)),
                onProgress = {}
            )
        }.onSuccess { assertArrayEquals(content, out.readBytes()) }
        assertArrayEquals(content.copyOf(200_000), out.readBytes().copyOf(200_000))
        assertFalse(
            "The start of the file was written at the resume offset",
            out.readBytes().copyOfRange(200_000, 200_100).contentEquals(content.copyOf(100))
        )
    }

    @Test
    fun `missing partial file is downloaded again instead of being treated as complete`() = runBlocking<Unit> {
        val content = bytes(300_000)
        server.dispatcher = rangeDispatcher(content)
        val out = File(tmpDir, "gone.bin")
        engine().download(
            directUrl = server.url("/f").toString(),
            headers = emptyMap(),
            outputFile = out,
            totalBytes = content.size.toLong(),
            supportsRange = true,
            threadCount = 1,
            existingChunks = listOf(ChunkSegment(0, 0L, 299_999L, 300_000L, active = false)),
            onProgress = {}
        )
        assertArrayEquals(content, out.readBytes())
    }

    // endregion

    // region Orchestrator

    @Test
    fun `pausing while the finished file is being saved leaves exactly one intact copy`() = runBlocking<Unit> {
        val content = bytes(300_000)
        server.dispatcher = rangeDispatcher(content)
        val exports = FakeExports()
        val copyStarted = CountDownLatch(1)
        val continueCopy = CountDownLatch(1)
        val firstCopy = AtomicBoolean(true)
        exports.duringCopy = {
            if (firstCopy.getAndSet(false)) {
                copyStarted.countDown()
                continueCopy.await(10, TimeUnit.SECONDS)
            }
        }
        val dao = FakeDao()
        dao.upsert(queuedTask("t", content.size.toLong()))
        val orchestrator = orchestrator(dao)

        orchestrator.resumeDownload("t")
        assertTrue(copyStarted.await(10, TimeUnit.SECONDS))
        orchestrator.pauseDownload("t")
        delay(200)
        continueCopy.countDown()
        dao.awaitStatus("t", DownloadStatus.PAUSED, DownloadStatus.COMPLETED)
        orchestrator.resumeDownload("t")
        dao.awaitStatus("t", DownloadStatus.COMPLETED)

        assertEquals(1, exports.files.size)
        assertArrayEquals(content, exports.files.single())
        assertEquals(1, MediaStoreHelper.parseExportedUris(dao.getById("t")!!.exportedUrisJson).size)
    }

    @Test
    fun `failing to save the finished file keeps it and retry saves it`() = runBlocking<Unit> {
        val content = bytes(300_000)
        server.dispatcher = rangeDispatcher(content)
        val exports = FakeExports()
        exports.failNext = true
        val dao = FakeDao()
        dao.upsert(queuedTask("t", content.size.toLong()))
        val orchestrator = orchestrator(dao)

        orchestrator.resumeDownload("t")
        dao.awaitStatus("t", DownloadStatus.FAILED)
        assertTrue(File(dao.getById("t")!!.outputFilePath).exists())
        val requestsBefore = server.requestCount
        orchestrator.resumeDownload("t")
        dao.awaitStatus("t", DownloadStatus.COMPLETED)

        assertArrayEquals(content, exports.files.single())
        assertEquals("Saved bytes were downloaded again", requestsBefore, server.requestCount)
    }

    @Test
    fun `task that was already saved is completed instead of saved again`() = runBlocking<Unit> {
        val exports = FakeExports()
        val dao = FakeDao()
        dao.upsert(
            queuedTask("t", 10L).copy(
                status = DownloadStatus.PAUSED,
                exportedUrisJson = json.encodeToString(listOf("content://media/external/downloads/7"))
            )
        )
        orchestrator(dao).resumeDownload("t")
        dao.awaitStatus("t", DownloadStatus.COMPLETED)
        assertTrue(exports.files.isEmpty())
    }

    @Test
    fun `tasks interrupted by an app kill become resumable or completed at startup`() = runBlocking<Unit> {
        val dao = FakeDao()
        dao.upsert(queuedTask("running", 10L).copy(status = DownloadStatus.DOWNLOADING))
        dao.upsert(
            queuedTask("saved", 10L).copy(
                status = DownloadStatus.DOWNLOADING,
                exportedUrisJson = json.encodeToString(listOf("content://media/external/downloads/7"))
            )
        )
        orchestrator(dao)
        dao.awaitStatus("running", DownloadStatus.PAUSED)
        dao.awaitStatus("saved", DownloadStatus.COMPLETED)
    }

    @Test
    fun `link expiring midway is refreshed and continues from the saved bytes`() = runBlocking<Unit> {
        FakeExports().let { exports ->
            val content = bytes(300_000)
            val resolvedLinks = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when {
                        url.encodedPath == "/start" -> {
                            resolvedLinks.incrementAndGet()
                            MockResponse().setResponseCode(302).setHeader("Location", "/signed?token=fresh")
                        }
                        url.queryParameter("token") == "fresh" -> rangeResponse(request, content)
                        else -> MockResponse().setResponseCode(403)
                    }
                }
            }
            val partial = File(tmpDir, "partial.bin").apply { writeBytes(content.copyOf(100_000) + ByteArray(200_000)) }
            val dao = FakeDao()
            dao.upsert(
                queuedTask("t", content.size.toLong()).copy(
                    originalUrl = server.url("/start").toString(),
                    resolvedUrl = server.url("/signed?token=expired").toString(),
                    outputFilePath = partial.absolutePath,
                    downloadedBytes = 100_000L,
                    chunksJson = json.encodeToString(listOf(ChunkSegment(0, 0L, 299_999L, 100_000L, active = false)))
                )
            )
            orchestrator(dao).resumeDownload("t")
            dao.awaitStatus("t", DownloadStatus.COMPLETED)
            assertArrayEquals(content, exports.files.single())
            assertTrue(resolvedLinks.get() >= 1)
        }
    }

    @Test
    fun `adding the same link twice keeps one download and other links get their own file`() = runBlocking<Unit> {
        server.dispatcher = rangeDispatcher(bytes(1_000))
        mockkObject(MediaStoreHelper)
        every { MediaStoreHelper.getAppDownloadDir(any(), any(), any()) } returns tmpDir
        val dao = FakeDao()
        val orchestrator = orchestrator(dao)
        val settings = AppSettings()
        val url = server.url("/a/video.zip").toString()
        orchestrator.enqueueSingleOptions(EnqueueOptions(url = url, startPaused = true), settings)
        orchestrator.enqueueSingleOptions(EnqueueOptions(url = url, startPaused = true), settings)
        assertEquals(dao.rows.values.joinToString("\n"), 1, dao.rows.size)

        orchestrator.enqueueSingleOptions(
            EnqueueOptions(url = server.url("/b/video.zip").toString(), startPaused = true),
            settings
        )
        val paths = dao.rows.values.map { it.outputFilePath }
        assertEquals(2, paths.size)
        assertNotEquals(paths[0], paths[1])
    }

    // endregion

    /** Stands in for MediaStore: stores each published copy, like the Download folder would. */
    private inner class FakeExports {
        val files = CopyOnWriteArrayList<ByteArray>()
        var duringCopy: () -> Unit = {}
        @Volatile var failNext = false

        init {
            mockkStatic(Uri::class)
            every { Uri.parse(any()) } answers { fakeUri(firstArg()) }
            mockkObject(MediaStoreHelper)
            every { MediaStoreHelper.resolveDirectReadableFile(any(), any()) } returns null
            every { MediaStoreHelper.publishToMediaStore(any(), any(), any(), any(), any(), any()) } answers {
                val source = secondArg<File>()
                val checkActive = arg<() -> Unit>(5)
                if (failNext) {
                    failNext = false
                    null
                } else {
                    checkActive()
                    val copy = source.readBytes()
                    duringCopy()
                    checkActive()
                    files.add(copy)
                    fakeUri("content://media/external/downloads/${files.size}")
                }
            }
        }

        private fun fakeUri(value: String): Uri = mockk(relaxed = true) {
            every { this@mockk.toString() } returns value
            every { scheme } returns value.substringBefore(':')
        }
    }

    private class FakeDao : DownloadDao {
        val rows = ConcurrentHashMap<String, DownloadTaskEntity>()
        private val all = MutableStateFlow<List<DownloadTaskEntity>>(emptyList())

        override fun observeAll(): Flow<List<DownloadTaskEntity>> = all
        override suspend fun getById(id: String) = rows[id]
        override suspend fun getByStatuses(statuses: List<DownloadStatus>) = rows.values.filter { it.status in statuses }
        override suspend fun upsert(task: DownloadTaskEntity) { rows[task.id] = task }

        // Like Room, suspends (and so notices cancellation) before writing
        override suspend fun update(task: DownloadTaskEntity) {
            delay(1)
            rows.computeIfPresent(task.id) { _, _ -> task }
        }

        override suspend fun updateProgress(
            id: String,
            downloadedBytes: Long,
            totalBytes: Long,
            speedBytesPerSec: Long,
            chunksJson: String
        ) {
            rows.computeIfPresent(id) { _, row ->
                row.copy(
                    downloadedBytes = downloadedBytes,
                    totalBytes = if (totalBytes > 0) totalBytes else row.totalBytes,
                    speedBytesPerSec = speedBytesPerSec,
                    chunksJson = chunksJson
                )
            }
        }

        override suspend fun updateConversionState(
            id: String,
            status: DownloadStatus,
            progress: Float,
            message: String?,
            convertedPath: String?
        ) = Unit

        override suspend fun deleteById(id: String) { rows.remove(id) }
        override suspend fun clearFinished() = Unit

        suspend fun awaitStatus(id: String, vararg expected: DownloadStatus) {
            try {
                withTimeout(15_000) { while (rows[id]?.status !in expected) delay(10) }
            } catch (e: Exception) {
                throw AssertionError("Expected ${expected.toList()} but was ${rows[id]}", e)
            }
        }
    }

    private fun orchestrator(dao: DownloadDao): DownloadOrchestrator {
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.filesDir } returns tmpDir
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.settings } returns flowOf(AppSettings())
        return DownloadOrchestrator(
            context = context,
            dao = dao,
            settingsRepository = settings,
            linkResolver = LinkResolver(OkHttpClient()),
            downloadEngine = engine(),
            ffmpegConverter = FfmpegAudioConverter()
        )
    }

    private fun queuedTask(id: String, size: Long) = DownloadTaskEntity(
        id = id,
        originalUrl = server.url("/file.zip").toString(),
        resolvedUrl = server.url("/file.zip").toString(),
        fileName = "file.zip",
        totalBytes = size,
        supportsRange = true,
        threadCount = 1,
        status = DownloadStatus.PAUSED,
        outputFilePath = File(tmpDir, "$id.zip").absolutePath
    )

    private fun engine(client: OkHttpClient = OkHttpClient()) =
        SegmentedDownloadEngine(client, backoffDelayFn = {})

    private fun resolver(cookies: String? = null) = LinkResolver(
        httpClient = OkHttpClient(),
        cookieProvider = { cookies },
        googleDriveDownloadUrl = server.url("/download").toString()
    )

    private fun loopbackDns() = object : Dns {
        override fun lookup(hostname: String) = listOf(InetAddress.getByName(server.hostName))
    }

    private fun bytes(size: Int) = ByteArray(size) { (it * 31 + it / 251 + 7).toByte() }

    private fun html(body: String) =
        MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body)

    private fun driveFile(name: String, size: Long) = MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Type", "application/octet-stream")
        .setHeader("Content-Disposition", "attachment; filename=\"$name\"")
        .setHeader("Content-Range", "bytes 0-0/$size")
        .setBody("x")

    private fun rangeDispatcher(content: ByteArray, failWith: () -> Int? = { null }) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            failWith()?.let { MockResponse().setResponseCode(it) } ?: rangeResponse(request, content)
    }

    private fun rangeResponse(request: RecordedRequest, content: ByteArray): MockResponse {
        if (request.method == "HEAD") {
            return MockResponse().setHeader("Content-Length", content.size).setHeader("Accept-Ranges", "bytes")
        }
        val range = request.getHeader("Range")?.removePrefix("bytes=")
            ?: return MockResponse().setBody(Buffer().write(content))
        val start = range.substringBefore('-').toInt()
        val end = range.substringAfter('-').toIntOrNull()?.coerceAtMost(content.size - 1) ?: (content.size - 1)
        return MockResponse()
            .setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$end/${content.size}")
            .setBody(Buffer().write(content, start, end - start + 1))
    }
}
