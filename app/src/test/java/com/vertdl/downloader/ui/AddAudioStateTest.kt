package com.vertdl.downloader.ui

import android.net.Uri
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.MediaProbeInfo
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddAudioStateTest {

    private fun media(audioCodec: String?) = AddAudioMedia(
        path = "/in/file",
        name = "file",
        sourceUri = mockk<Uri>(),
        isTempCopy = false,
        probe = MediaProbeInfo(
            durationMs = 10_000L,
            videoCodec = "h264",
            audioCodec = audioCodec,
            audioSampleRate = null,
            audioChannels = null,
            bitrateBps = null
        )
    )

    private val ready = AddAudioScreenState(video = media("aac"), audio = media("mp3"))

    @Test
    fun `silent video forces replace and another video brings the chosen mode back`() {
        val silent = ready.copy(video = media(null))
        assertFalse(silent.canMix)
        assertEquals(AddAudioMode.REPLACE, silent.mode)
        assertEquals(AddAudioMode.MIX, silent.copy(video = media("aac")).mode)
    }

    @Test
    fun `offset accepts decimals with a point or a comma`() {
        assertEquals(0L, ready.offsetMs)
        assertEquals(0L, ready.copy(offsetText = "").offsetMs)
        assertEquals(2500L, ready.copy(offsetText = "2.5").offsetMs)
        assertEquals(2500L, ready.copy(offsetText = " 2,5 ").offsetMs)
    }

    @Test
    fun `offset that can't be used blocks the export`() {
        listOf("-1", "abc", "1.2.3", "99999999999999999999", "10", "12").forEach { text ->
            val state = ready.copy(offsetText = text)
            assertNotNull(text, state.offsetError)
            assertFalse(text, state.canExport)
        }
        assertNull(ready.copy(offsetText = "9.9").offsetError)
    }

    @Test
    fun `export needs both files`() {
        assertTrue(ready.canExport)
        assertFalse(ready.copy(video = null).canExport)
        assertFalse(ready.copy(audio = null).canExport)
        assertFalse(ready.copy(isReadingAudio = true).canExport)
    }
}
