package com.vertdl.downloader.engine.ffmpeg

import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.AddAudioRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class AddAudioCommandTest {

    private lateinit var defaultLocale: Locale

    @Before
    fun setUp() {
        defaultLocale = Locale.getDefault()
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
    }

    private fun args(
        mode: AddAudioMode,
        originalVolume: Int = 100,
        newVolume: Int = 100,
        offsetMs: Long = 0L
    ) = FfmpegAudioConverter.buildAddAudioArgs(
        AddAudioRequest(
            videoPath = "/in/my clip.mp4",
            audioPath = "/in/song.mp3",
            outputDir = "/out",
            outputBaseName = "my clip_audio",
            mode = mode,
            originalVolumePercent = originalVolume,
            newVolumePercent = newVolume,
            offsetMs = offsetMs
        ),
        "/out/my clip_audio.mp4"
    )

    private fun List<String>.valueOf(option: String): String = this[indexOf(option) + 1]

    @Test
    fun `mix keeps both sounds and copies the picture`() {
        assertEquals(
            listOf(
                "-y",
                "-i", "/in/my clip.mp4",
                "-i", "/in/song.mp3",
                "-filter_complex",
                "[0:a]volume=1.00[a0];[1:a]adelay=0|0:all=1,volume=1.00[a1];" +
                    "[a0][a1]amix=inputs=2:duration=first:normalize=0[a]",
                "-map", "0:V",
                "-map", "[a]",
                "-c:v", "copy",
                "-c:a", "aac",
                "/out/my clip_audio.mp4"
            ),
            args(AddAudioMode.MIX)
        )
    }

    @Test
    fun `mix applies each volume to its own track and delays only the new audio`() {
        assertEquals(
            "[0:a]volume=0.35[a0];[1:a]adelay=2500|2500:all=1,volume=2.00[a1];" +
                "[a0][a1]amix=inputs=2:duration=first:normalize=0[a]",
            args(AddAudioMode.MIX, originalVolume = 35, newVolume = 200, offsetMs = 2500L).valueOf("-filter_complex")
        )
    }

    @Test
    fun `replace drops the original sound and pads short audio to the video length`() {
        assertEquals(
            listOf(
                "-y",
                "-i", "/in/my clip.mp4",
                "-i", "/in/song.mp3",
                "-map", "0:V",
                "-map", "1:a",
                "-c:v", "copy",
                "-c:a", "aac",
                "-af", "apad",
                "-shortest",
                "/out/my clip_audio.mp4"
            ),
            args(AddAudioMode.REPLACE)
        )
    }

    @Test
    fun `replace adds delay and volume only when they were changed`() {
        assertEquals(
            "adelay=1500|1500:all=1,apad",
            args(AddAudioMode.REPLACE, offsetMs = 1500L).valueOf("-af")
        )
        assertEquals("volume=0.50,apad", args(AddAudioMode.REPLACE, newVolume = 50).valueOf("-af"))
        assertEquals(
            "adelay=1500|1500:all=1,volume=0.00,apad",
            args(AddAudioMode.REPLACE, newVolume = 0, offsetMs = 1500L).valueOf("-af")
        )
    }

    @Test
    fun `replace ignores the original volume`() {
        assertEquals(args(AddAudioMode.REPLACE), args(AddAudioMode.REPLACE, originalVolume = 20))
    }

    @Test
    fun `volumes use a decimal point on phones set to a decimal comma`() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("volume=1.25,apad", args(AddAudioMode.REPLACE, newVolume = 125).valueOf("-af"))
    }

    @Test
    fun `video formats that MP4 can't hold get a readable message`() {
        val log = "[mp4] Could not find tag for codec vp8 in stream #0, codec not currently supported in container"
        assertTrue(FfmpegAudioConverter.describeAddAudioFailure(log, "tail").contains("MP4 without re-encoding"))
        assertEquals("FFmpeg failed: tail", FfmpegAudioConverter.describeAddAudioFailure("other", "tail"))
        assertFalse(FfmpegAudioConverter.describeAddAudioFailure(null, "tail").contains("MP4"))
    }
}
