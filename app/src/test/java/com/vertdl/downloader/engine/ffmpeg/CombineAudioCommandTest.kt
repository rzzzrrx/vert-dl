package com.vertdl.downloader.engine.ffmpeg

import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.CombineAudioInput
import com.vertdl.downloader.data.model.CombineAudioMode
import com.vertdl.downloader.data.model.CombineAudioRequest
import com.vertdl.downloader.data.model.MediaProbeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombineAudioCommandTest {

    private fun input(
        path: String,
        sampleRate: Int = 44_100,
        channels: Int = 2,
        bitDepth: Int? = null,
        volume: Int = 100,
        durationMs: Long = 1000L
    ) = CombineAudioInput(
        path = path,
        probe = MediaProbeInfo(
            durationMs = durationMs,
            videoCodec = null,
            audioCodec = "x",
            audioSampleRate = sampleRate,
            audioChannels = channels,
            bitrateBps = null,
            audioBitDepth = bitDepth
        ),
        volumePercent = volume
    )

    private fun request(
        first: CombineAudioInput = input("/in/a.m4a"),
        second: CombineAudioInput = input("/in/b.opus"),
        mode: CombineAudioMode = CombineAudioMode.JOIN,
        format: AudioFormat = AudioFormat.M4A,
        bitrateKbps: Int = 320
    ) = CombineAudioRequest(first, second, "/out", "a_combined", mode, format, bitrateKbps)

    private fun args(request: CombineAudioRequest) =
        FfmpegAudioConverter.buildCombineAudioArgs(request, "/out/a_combined.x")

    private fun List<String>.valueOf(option: String): String = this[indexOf(option) + 1]

    @Test
    fun `join plays one file after the other`() {
        assertEquals(
            listOf(
                "-y",
                "-i", "/in/a.m4a",
                "-i", "/in/b.opus",
                "-filter_complex",
                "[0:a:0]aresample=44100,aformat=channel_layouts=stereo[a0];" +
                    "[1:a:0]aresample=44100,aformat=channel_layouts=stereo[a1];" +
                    "[a0][a1]concat=n=2:v=0:a=1[a]",
                "-map", "[a]",
                "-map_metadata", "-1",
                "-map_chapters", "-1",
                "-ar", "44100",
                "-c:a", "aac",
                "-b:a", "320k",
                "/out/a_combined.x"
            ),
            args(request())
        )
    }

    @Test
    fun `mix plays both to the end of the longer one without clipping`() {
        val filter = args(request(mode = CombineAudioMode.MIX)).valueOf("-filter_complex")
        assertTrue(
            filter,
            filter.endsWith(
                "[a0][a1]amix=inputs=2:duration=longest:normalize=0,alimiter=limit=0.97:level=0:latency=1[a]"
            )
        )
    }

    @Test
    fun `only a raised volume makes join limit the peaks`() {
        val quieter = args(request(first = input("/in/a.m4a", volume = 50))).valueOf("-filter_complex")
        assertTrue(quieter, quieter.contains("stereo,volume=0.50[a0]"))
        assertFalse(quieter, quieter.contains("alimiter"))

        val louder = args(request(second = input("/in/b.opus", volume = 150))).valueOf("-filter_complex")
        assertTrue(louder, louder.contains("stereo,volume=1.50[a1]"))
        assertTrue(louder, louder.contains("alimiter"))
    }

    @Test
    fun `output keeps the higher sample rate that the format can store`() {
        fun rate(format: AudioFormat, first: Int, second: Int) = args(
            request(input("/in/a", sampleRate = first), input("/in/b", sampleRate = second), format = format)
        ).valueOf("-ar")

        assertEquals("48000", rate(AudioFormat.M4A, 44_100, 48_000))
        assertEquals("44100", rate(AudioFormat.M4A, 22_050, 8_000))
        assertEquals("96000", rate(AudioFormat.M4A, 192_000, 44_100))
        assertEquals("48000", rate(AudioFormat.MP3, 96_000, 44_100))
        assertEquals("48000", rate(AudioFormat.OPUS, 44_100, 44_100))
        assertEquals("192000", rate(AudioFormat.FLAC, 192_000, 44_100))
    }

    @Test
    fun `lossless output keeps 24 bits when a file has them`() {
        val hiRes = request(first = input("/in/a.flac", bitDepth = 24))
        assertEquals("s32", args(hiRes.copy(format = AudioFormat.FLAC)).valueOf("-sample_fmt"))
        assertEquals("pcm_s24le", args(hiRes.copy(format = AudioFormat.WAV)).valueOf("-c:a"))

        val cd = request(first = input("/in/a.flac", bitDepth = 16))
        assertEquals("s16", args(cd.copy(format = AudioFormat.FLAC)).valueOf("-sample_fmt"))
        assertEquals("pcm_s16le", args(cd.copy(format = AudioFormat.WAV)).valueOf("-c:a"))
    }

    @Test
    fun `a mono file keeps its loudness next to a stereo one`() {
        val filter = args(request(first = input("/in/a.mp3", channels = 1))).valueOf("-filter_complex")
        assertTrue(filter, filter.startsWith("[0:a:0]aresample=44100,pan=stereo|c0=c0|c1=c0[a0]"))
    }

    @Test
    fun `two mono files stay mono within the bitrate that opus allows`() {
        val mono = request(
            first = input("/in/a.mp3", channels = 1),
            second = input("/in/b.mp3", channels = 1),
            format = AudioFormat.OPUS
        )
        assertFalse(args(mono).valueOf("-filter_complex").contains("stereo"))
        assertEquals("256k", args(mono).valueOf("-b:a"))
        assertEquals("320k", args(request(format = AudioFormat.OPUS)).valueOf("-b:a"))
    }

    @Test
    fun `duration follows the mode`() {
        val both = request(input("/in/a", durationMs = 2000L), input("/in/b", durationMs = 3000L))
        assertEquals(5000L, both.durationMs)
        assertEquals(3000L, both.copy(mode = CombineAudioMode.MIX).durationMs)
    }
}
