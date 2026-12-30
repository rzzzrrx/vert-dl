package com.vertdl.downloader.ui

import android.net.Uri
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.MediaProbeInfo
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombineAudioStateTest {

    private fun slot(audioCodec: String) = CombineAudioSlot(
        media = AddAudioMedia(
            path = "/x",
            name = "x",
            sourceUri = mockk<Uri>(),
            isTempCopy = false,
            probe = MediaProbeInfo(1000L, null, audioCodec, 44_100, 2, null)
        )
    )

    private fun formatFor(first: String, second: String) =
        CombineAudioScreenState(slot(first), slot(second)).format

    @Test
    fun `suggested format holds the quality of the picked files`() {
        assertEquals(AudioFormat.M4A, CombineAudioScreenState().format)
        assertEquals(AudioFormat.MP3, formatFor("mp3", "mp3"))
        assertEquals(AudioFormat.OPUS, formatFor("opus", "opus"))
        assertEquals(AudioFormat.M4A, formatFor("mp3", "opus"))
        assertEquals(AudioFormat.FLAC, formatFor("mp3", "flac"))
        assertEquals(AudioFormat.FLAC, formatFor("pcm_s16le", "aac"))
    }

    @Test
    fun `a format picked by the user stays`() {
        val state = CombineAudioScreenState(slot("flac"), slot("flac"), selectedFormat = AudioFormat.MP3)
        assertEquals(AudioFormat.MP3, state.format)
    }

    @Test
    fun `combining needs two files that are done reading`() {
        val ready = CombineAudioScreenState(slot("mp3"), slot("aac"))
        assertTrue(ready.canCombine)
        assertFalse(ready.copy(second = CombineAudioSlot()).canCombine)
        assertFalse(ready.copy(first = CombineAudioSlot(isReading = true)).canCombine)
    }
}
