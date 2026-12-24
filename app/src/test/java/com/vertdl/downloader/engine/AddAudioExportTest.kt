package com.vertdl.downloader.engine

import android.content.Context
import android.net.Uri
import com.vertdl.downloader.data.db.DownloadDao
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.AddAudioRequest
import com.vertdl.downloader.data.model.MediaProbeInfo
import com.vertdl.downloader.data.settings.AppSettings
import com.vertdl.downloader.data.settings.SettingsRepository
import com.vertdl.downloader.engine.ffmpeg.FfmpegAudioConverter
import com.vertdl.downloader.util.MediaStoreHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Covers when an Add Audio export may delete the original video, and what cancelling leaves behind. */
class AddAudioExportTest {

    private lateinit var tmpDir: File
    private lateinit var output: File
    private val converter = mockk<FfmpegAudioConverter>()
    private val publishedUri = mockk<Uri>(relaxed = true) {
        every { scheme } returns "content"
        every { this@mockk.toString() } returns PUBLISHED
    }

    @Before
    fun setUp() {
        tmpDir = Files.createTempDirectory("vertdl_add_audio").toFile()
        output = File(tmpDir, "clip_audio.mp4")
        coEvery { converter.addAudioToVideo(any(), any()) } coAnswers { output.apply { writeBytes(ByteArray(500)) } }
        coEvery { converter.probeMedia(any()) } returns probe(durationMs = 10_000L)
        mockkObject(MediaStoreHelper)
        every { MediaStoreHelper.getAddAudioOutputDir(any()) } returns tmpDir
        every {
            MediaStoreHelper.publishToMediaStore(any(), any(), any(), any(), any(), any(), any())
        } returns publishedUri
        every { MediaStoreHelper.publishedDisplayName(any(), any()) } returns "clip_audio.mp4"
        every { MediaStoreHelper.publishedSizeBytes(any(), any()) } returns 500L
        every {
            MediaStoreHelper.deleteOriginalMedia(any(), any(), any())
        } returns MediaStoreHelper.DeleteMediaResult.Deleted
    }

    @After
    fun tearDown() {
        unmockkAll()
        tmpDir.deleteRecursively()
    }

    @Test
    fun `original is kept unless deleting was asked for`() = runBlocking<Unit> {
        val state = export(deleteOriginal = false)
        assertEquals(PUBLISHED, state.outputFilePath)
        assertFalse("Working copy left behind", output.exists())
        verifyDeletes(0)
        verify(exactly = 1) {
            MediaStoreHelper.publishToMediaStore(any(), any(), "video/mp4", false, any(), any(), "Download/vert-dl")
        }
    }

    @Test
    fun `original is deleted after a verified export`() = runBlocking<Unit> {
        val state = export(deleteOriginal = true)
        assertTrue(state.statusText, state.statusText.endsWith("Original deleted"))
        verifyDeletes(1)
    }

    @Test
    fun `original is kept when the saved file is empty or incomplete`() = runBlocking<Unit> {
        listOf(0L, 499L).forEach { savedBytes ->
            every { MediaStoreHelper.publishedSizeBytes(any(), any()) } returns savedBytes
            val state = export(deleteOriginal = true)
            assertEquals(PUBLISHED, state.outputFilePath)
        }
        verifyDeletes(0)
    }

    @Test
    fun `original is kept when the export is shorter or lost its picture`() = runBlocking<Unit> {
        listOf(probe(durationMs = 40L), probe(durationMs = 10_000L, videoCodec = null), null).forEach { result ->
            coEvery { converter.probeMedia(any()) } returns result
            export(deleteOriginal = true)
        }
        verifyDeletes(0)
    }

    @Test
    fun `failed export or save reports the error and keeps the original`() = runBlocking<Unit> {
        every {
            MediaStoreHelper.publishToMediaStore(any(), any(), any(), any(), any(), any(), any())
        } returns null
        val unsaved = export(deleteOriginal = true)
        assertNull(unsaved.outputFilePath)
        assertTrue(unsaved.error.orEmpty().contains("Couldn't save"))
        assertFalse("Working copy left behind", output.exists())

        coEvery { converter.addAudioToVideo(any(), any()) } throws IOException("FFmpeg failed: x")
        assertEquals("FFmpeg failed: x", export(deleteOriginal = true).error)
        verifyDeletes(0)
    }

    @Test
    fun `cancelling stops the export and keeps the original`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        coEvery { converter.addAudioToVideo(any(), any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }
        val orchestrator = orchestrator()
        orchestrator.start(deleteOriginal = true)
        withTimeout(TIMEOUT_MS) { started.await() }
        orchestrator.cancelAddAudioExport()
        val state = orchestrator.awaitEnd()
        assertEquals("Export cancelled", state.statusText)
        assertNull(state.outputFilePath)
        assertNull(state.error)
        verifyDeletes(0)
    }

    @Test
    fun `cancelling right after starting never gets stuck`() = runBlocking<Unit> {
        val orchestrator = orchestrator()
        repeat(50) {
            orchestrator.start(deleteOriginal = false)
            orchestrator.cancelAddAudioExport()
            assertNull(orchestrator.awaitEnd().error)
        }
    }

    private suspend fun export(deleteOriginal: Boolean): StandaloneConversionState {
        val orchestrator = orchestrator()
        orchestrator.start(deleteOriginal)
        return orchestrator.awaitEnd()
    }

    private fun DownloadOrchestrator.start(deleteOriginal: Boolean) = startAddAudioExport(
        request = AddAudioRequest(
            videoPath = File(tmpDir, "clip.mp4").absolutePath,
            audioPath = File(tmpDir, "song.mp3").absolutePath,
            outputDir = "",
            outputBaseName = "clip_audio",
            mode = AddAudioMode.REPLACE,
            videoDurationMs = 10_000L
        ),
        deleteOriginal = deleteOriginal,
        sourceUri = null,
        isTempInputCopy = false
    )

    private suspend fun DownloadOrchestrator.awaitEnd(): StandaloneConversionState =
        withTimeout(TIMEOUT_MS) { addAudioExport.first { !it.isRunning } }

    private fun verifyDeletes(count: Int) =
        verify(exactly = count) { MediaStoreHelper.deleteOriginalMedia(any(), any(), any()) }

    private fun probe(durationMs: Long, videoCodec: String? = "h264") = MediaProbeInfo(
        durationMs = durationMs,
        videoCodec = videoCodec,
        audioCodec = "aac",
        audioSampleRate = 44_100,
        audioChannels = 2,
        bitrateBps = null
    )

    private fun orchestrator(): DownloadOrchestrator {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns tmpDir
        every { context.cacheDir } returns tmpDir
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.settings } returns flowOf(AppSettings())
        return DownloadOrchestrator(
            context = context,
            dao = mockk<DownloadDao>(relaxed = true),
            settingsRepository = settings,
            linkResolver = mockk(relaxed = true),
            downloadEngine = mockk(relaxed = true),
            ffmpegConverter = converter
        )
    }

    private companion object {
        const val PUBLISHED = "content://media/external/downloads/7"
        const val TIMEOUT_MS = 15_000L
    }
}
