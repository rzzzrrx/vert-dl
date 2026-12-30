package com.vertdl.downloader.engine

import android.content.Context
import android.net.Uri
import com.vertdl.downloader.data.db.DownloadDao
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.CombineAudioInput
import com.vertdl.downloader.data.model.CombineAudioMode
import com.vertdl.downloader.data.model.CombineAudioRequest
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

class CombineAudioExportTest {

    private lateinit var tmpDir: File
    private lateinit var output: File
    private val converter = mockk<FfmpegAudioConverter>()
    private val publishedUri = mockk<Uri>(relaxed = true) {
        every { scheme } returns "content"
        every { this@mockk.toString() } returns PUBLISHED
    }

    @Before
    fun setUp() {
        tmpDir = Files.createTempDirectory("vertdl_combine_audio").toFile()
        output = File(tmpDir, "a_combined.flac")
        coEvery { converter.combineAudio(any(), any()) } coAnswers { output.apply { writeBytes(ByteArray(500)) } }
        mockkObject(MediaStoreHelper)
        every { MediaStoreHelper.getCombineAudioOutputDir(any()) } returns tmpDir
        every {
            MediaStoreHelper.publishToMediaStore(any(), any(), any(), any(), any(), any(), any())
        } returns publishedUri
        every { MediaStoreHelper.publishedDisplayName(any(), any()) } returns "a_combined.flac"
    }

    @After
    fun tearDown() {
        unmockkAll()
        tmpDir.deleteRecursively()
    }

    @Test
    fun `combined file is saved to the converted folder`() = runBlocking<Unit> {
        val state = orchestrator().run { start(); finished() }
        assertEquals("Saved a_combined.flac", state.statusText)
        assertEquals(PUBLISHED, state.outputFilePath)
        assertFalse("Working copy left behind", output.exists())
        verify(exactly = 1) {
            MediaStoreHelper.publishToMediaStore(
                any(), any(), "audio/flac", true, any(), any(), "Download/vert-dl/Converted"
            )
        }
    }

    @Test
    fun `failed export or save reports the error`() = runBlocking<Unit> {
        every {
            MediaStoreHelper.publishToMediaStore(any(), any(), any(), any(), any(), any(), any())
        } returns null
        val unsaved = orchestrator().run { start(); finished() }
        assertNull(unsaved.outputFilePath)
        assertTrue(unsaved.error.orEmpty().contains("Couldn't save"))
        assertFalse("Working copy left behind", output.exists())

        coEvery { converter.combineAudio(any(), any()) } throws IOException("FFmpeg failed: x")
        assertEquals("FFmpeg failed: x", orchestrator().run { start(); finished() }.error)
    }

    @Test
    fun `cancelling stops the export`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        coEvery { converter.combineAudio(any(), any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }
        val orchestrator = orchestrator()
        orchestrator.start()
        withTimeout(TIMEOUT_MS) { started.await() }
        orchestrator.cancelCombineAudioExport()
        val state = orchestrator.finished()
        assertEquals("Export cancelled", state.statusText)
        assertNull(state.outputFilePath)
    }

    private fun DownloadOrchestrator.start() {
        val probe = MediaProbeInfo(1000L, null, "mp3", 44_100, 2, null)
        startCombineAudioExport(
            CombineAudioRequest(
                first = CombineAudioInput("/in/a.mp3", probe),
                second = CombineAudioInput("/in/b.m4a", probe),
                outputDir = "",
                outputBaseName = "a_combined",
                mode = CombineAudioMode.JOIN,
                format = AudioFormat.FLAC,
                bitrateKbps = 320
            )
        )
    }

    private suspend fun DownloadOrchestrator.finished(): StandaloneConversionState =
        withTimeout(TIMEOUT_MS) { combineAudioExport.first { !it.isRunning } }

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
        const val PUBLISHED = "content://media/external/downloads/1"
        const val TIMEOUT_MS = 10_000L
    }
}
