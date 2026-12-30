package com.vertdl.downloader.engine.ffmpeg

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StreamInformation
import com.vertdl.downloader.data.model.AddAudioMode
import com.vertdl.downloader.data.model.AddAudioRequest
import com.vertdl.downloader.data.model.AudioConversionRequest
import com.vertdl.downloader.data.model.AudioFormat
import com.vertdl.downloader.data.model.CombineAudioInput
import com.vertdl.downloader.data.model.CombineAudioMode
import com.vertdl.downloader.data.model.CombineAudioRequest
import com.vertdl.downloader.data.model.MediaProbeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

class FfmpegAudioConverter {

    suspend fun probeMedia(inputPath: String): MediaProbeInfo? = withContext(Dispatchers.IO) {
        val session = FFprobeKit.getMediaInformation(inputPath)
        val info = session.mediaInformation ?: return@withContext null

        val durationMs = ((info.duration?.toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
        val streams = info.streams.orEmpty()
        val videoStream = streams.firstOrNull { it.type == "video" }
        val audioStream = streams.firstOrNull { it.type == "audio" }
        val width = videoStream?.width?.toInt()?.takeIf { it > 0 }
        val height = videoStream?.height?.toInt()?.takeIf { it > 0 }
        val isSideways = abs(videoStream?.rotationDegrees() ?: 0) % 180 == 90

        MediaProbeInfo(
            durationMs = durationMs,
            videoCodec = videoStream?.codec,
            audioCodec = audioStream?.codec,
            audioSampleRate = audioStream?.sampleRate?.toIntOrNull(),
            audioChannels = audioStream?.allProperties?.optInt("channels", 0)?.takeIf { it > 0 },
            bitrateBps = info.bitrate?.toLongOrNull(),
            videoWidth = if (isSideways) height else width,
            videoHeight = if (isSideways) width else height,
            audioBitDepth = audioStream?.allProperties?.let { properties ->
                listOf("bits_per_raw_sample", "bits_per_sample")
                    .map { properties.optInt(it, 0) }
                    .firstOrNull { it > 0 }
            }
        )
    }

    /** Phones store portrait videos sideways plus a rotation to apply when playing them. */
    private fun StreamInformation.rotationDegrees(): Int {
        val sideData = allProperties?.optJSONArray("side_data_list") ?: return 0
        return (0 until sideData.length())
            .mapNotNull { sideData.optJSONObject(it) }
            .firstOrNull { it.has("rotation") }
            ?.optInt("rotation", 0)
            ?: 0
    }

    suspend fun convertToAudio(
        request: AudioConversionRequest,
        onProgress: (progress: Float, statusText: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val inputFile = File(request.inputPath)
        if (!inputFile.exists() || inputFile.length() == 0L) {
            return@withContext Result.failure(IOException("Input file not found or empty: ${request.inputPath}"))
        }

        // Reuse already-probed metadata when available instead of probing the file twice
        val probe = request.knownProbeInfo ?: probeMedia(request.inputPath)
        if (probe != null && probe.audioCodec == null) {
            return@withContext Result.failure(IOException("Input media contains no audio stream"))
        }

        val resolvedExtension = resolveOutputExtension(request.format, probe?.audioCodec)
        val outputDir = File(request.outputDir).apply { mkdirs() }
        val outputFile = uniqueOutputFile(outputDir, request.outputBaseName, resolvedExtension)

        val args = buildFfmpegArgs(request, outputFile.absolutePath, probe?.audioCodec)
        val durationMs = probe?.durationMs ?: 0L

        onProgress(0.01f, "Starting FFmpeg (${request.format.label})...")

        val session = runSession(args, durationMs, onProgress)

        val returnCode = session.returnCode
        if (ReturnCode.isSuccess(returnCode) && outputFile.exists() && outputFile.length() > 0L) {
            if (request.deleteOriginalVideo && outputFile.absolutePath != inputFile.absolutePath) {
                runCatching { inputFile.delete() }
            }
            onProgress(1.0f, "Converted to ${outputFile.name}")
            Result.success(outputFile)
        } else {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            Result.failure(IOException("FFmpeg failed: ${session.tailLog()}"))
        }
    }

    /**
     * Adds an audio file to a video without re-encoding the picture. Cancelling the calling coroutine
     * stops FFmpeg. Whenever no complete file comes out, the partial one is deleted and this throws.
     *
     * Call it from a background dispatcher. It doesn't switch by itself, because withContext may drop
     * a finished result when cancelled at the last moment, and the file would be left behind.
     */
    suspend fun addAudioToVideo(
        request: AddAudioRequest,
        onProgress: (progress: Float, statusText: String) -> Unit
    ): File {
        requireReadable(request.videoPath, request.audioPath)
        val outputFile = uniqueOutputFile(
            File(request.outputDir).apply { mkdirs() },
            request.outputBaseName,
            "mp4"
        )
        return runToFile(
            args = buildAddAudioArgs(request, outputFile.absolutePath),
            outputFile = outputFile,
            durationMs = request.videoDurationMs,
            onProgress = onProgress,
            describeFailure = ::describeAddAudioFailure
        )
    }

    /** Makes one audio file out of two. Cancels, cleans up and has to be called like [addAudioToVideo]. */
    suspend fun combineAudio(
        request: CombineAudioRequest,
        onProgress: (progress: Float, statusText: String) -> Unit
    ): File {
        requireReadable(request.first.path, request.second.path)
        val outputFile = uniqueOutputFile(
            File(request.outputDir).apply { mkdirs() },
            request.outputBaseName,
            request.format.extension
        )
        return runToFile(
            args = buildCombineAudioArgs(request, outputFile.absolutePath),
            outputFile = outputFile,
            durationMs = request.durationMs,
            onProgress = onProgress,
            describeFailure = { _, tail -> "FFmpeg failed: $tail" }
        )
    }

    private fun requireReadable(vararg paths: String) {
        paths.map(::File).forEach { input ->
            if (!input.exists() || input.length() == 0L) {
                throw IOException("File not found or empty: ${input.name}")
            }
        }
    }

    private suspend fun runToFile(
        args: List<String>,
        outputFile: File,
        durationMs: Long,
        onProgress: (progress: Float, statusText: String) -> Unit,
        describeFailure: (log: String?, tail: String) -> String
    ): File {
        var completed = false
        try {
            val session = runSession(args, durationMs, onProgress)
            completed = ReturnCode.isSuccess(session.returnCode) && outputFile.length() > 0L
            if (!completed) {
                throw IOException(describeFailure(session.allLogsAsString, session.tailLog()))
            }
            return outputFile
        } finally {
            if (!completed) runCatching { outputFile.delete() }
        }
    }

    /** Runs FFmpeg and only returns or throws once it has really stopped, so its files can be deleted. */
    private suspend fun runSession(
        args: List<String>,
        durationMs: Long,
        onProgress: (progress: Float, statusText: String) -> Unit
    ): FFmpegSession {
        val finished = CompletableDeferred<FFmpegSession>()
        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession -> finished.complete(completedSession) },
            { /* log callback intentionally quiet; full logs available via session.allLogsAsString */ },
            { statistics ->
                val timeMs = statistics.time
                val pct = if (durationMs > 0L) {
                    (timeMs.toFloat() / durationMs.toFloat()).coerceIn(0.01f, 0.99f)
                } else {
                    0.5f
                }
                val speedStr = if (statistics.speed > 0) "%.1fx".format(statistics.speed) else "..."
                val bitrateStr = if (statistics.bitrate > 0) "${statistics.bitrate.toInt()} kbps" else ""
                val msg = buildString {
                    append("${(pct * 100).toInt()}%")
                    if (bitrateStr.isNotEmpty()) append(" • $bitrateStr")
                    append(" • $speedStr")
                }
                onProgress(pct, msg)
            }
        )
        try {
            return finished.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                // cancel() does nothing until the session is running, so repeat it until FFmpeg stops
                withTimeoutOrNull(CANCEL_TIMEOUT_MS) {
                    while (!finished.isCompleted) {
                        session.cancel()
                        withTimeoutOrNull(CANCEL_RETRY_MS) { finished.await() }
                    }
                }
            }
            throw e
        }
    }

    private fun FFmpegSession.tailLog(): String =
        allLogsAsString
            ?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.toList()
            ?.takeLast(4)
            ?.joinToString(" | ")
            ?: "Unknown FFmpeg error (code=${returnCode?.value})"

    companion object {
        private const val CANCEL_TIMEOUT_MS = 10_000L
        private const val CANCEL_RETRY_MS = 250L

        fun resolveOutputExtension(format: AudioFormat, sourceAudioCodec: String? = null): String =
            format.extension

        fun canStreamCopy(format: AudioFormat, sourceAudioCodec: String?): Boolean {
            val codec = sourceAudioCodec?.lowercase()?.trim() ?: return false
            return when (format) {
                AudioFormat.M4A -> codec == "aac"
                AudioFormat.MP3 -> codec == "mp3" || codec == "mp3float"
                AudioFormat.OPUS -> codec == "opus"
                AudioFormat.FLAC -> codec == "flac"
                AudioFormat.WAV -> codec == "pcm_s16le"
            }
        }

        fun buildFfmpegArgs(
            request: AudioConversionRequest,
            outputPath: String,
            sourceAudioCodec: String? = null
        ): List<String> {
            val args = mutableListOf(
                "-y",
                "-threads", "0",
                "-i", request.inputPath,
                "-vn",
                "-sn",
                "-dn"
            )

            if (canStreamCopy(request.format, sourceAudioCodec)) {
                args += listOf("-c:a", "copy")
            } else {
                when (request.format) {
                    AudioFormat.MP3 -> {
                        args += listOf("-c:a", "libmp3lame", "-b:a", "${request.bitrateKbps}k", "-id3v2_version", "3")
                    }
                    AudioFormat.M4A -> {
                        args += listOf("-c:a", "aac", "-b:a", "${request.bitrateKbps}k")
                    }
                    AudioFormat.OPUS -> {
                        args += listOf("-c:a", "libopus", "-b:a", "${request.bitrateKbps}k", "-vbr", "on")
                    }
                    AudioFormat.FLAC -> {
                        args += listOf("-c:a", "flac", "-compression_level", "1")
                    }
                    AudioFormat.WAV -> {
                        args += listOf("-c:a", "pcm_s16le")
                    }
                }
            }

            args += outputPath
            return args
        }

        /**
         * `0:V` rather than `0:v` leaves out embedded cover art: with `-shortest` its single frame
         * would end the export at once and lose the video. `all=1` delays every channel of surround
         * audio instead of only the first two.
         */
        fun buildAddAudioArgs(request: AddAudioRequest, outputPath: String): List<String> {
            val delay = "adelay=${request.offsetMs}|${request.offsetMs}:all=1"
            val newVolume = volumeFilter(request.newVolumePercent)
            val args = mutableListOf("-y", "-i", request.videoPath, "-i", request.audioPath)
            when (request.mode) {
                AddAudioMode.MIX -> {
                    args += listOf(
                        "-filter_complex",
                        "[0:a]${volumeFilter(request.originalVolumePercent)}[a0];" +
                            "[1:a]$delay,$newVolume[a1];" +
                            "[a0][a1]amix=inputs=2:duration=first:normalize=0[a]",
                        "-map", "0:V",
                        "-map", "[a]",
                        "-c:v", "copy",
                        "-c:a", "aac"
                    )
                }
                AddAudioMode.REPLACE -> {
                    // apad adds silence after short audio, -shortest then ends the file with the video
                    val filters = listOfNotNull(
                        delay.takeIf { request.offsetMs > 0L },
                        newVolume.takeIf { request.newVolumePercent != 100 },
                        "apad"
                    )
                    args += listOf(
                        "-map", "0:V",
                        "-map", "1:a",
                        "-c:v", "copy",
                        "-c:a", "aac",
                        "-af", filters.joinToString(","),
                        "-shortest"
                    )
                }
            }
            args += outputPath
            return args
        }

        /**
         * Both files are first brought to the same sample rate and channels, which `concat` needs.
         * Nothing is lowered unless [CombineAudioRequest.format] can't store it. Tags and cover art
         * are left out, because they would describe only one of the two files.
         */
        fun buildCombineAudioArgs(request: CombineAudioRequest, outputPath: String): List<String> {
            val inputs = listOf(request.first, request.second)
            val sampleRate = combinedSampleRate(request)
            val isMono = inputs.all { it.probe.audioChannels == 1 }
            val prepared = inputs.mapIndexed { index, input ->
                val filters = listOfNotNull(
                    "aresample=$sampleRate",
                    channelFilter(input, isMono),
                    volumeFilter(input.volumePercent).takeIf { input.volumePercent != 100 }
                )
                "[$index:a:0]${filters.joinToString(",")}[a$index]"
            }
            val combine = when (request.mode) {
                CombineAudioMode.JOIN -> "concat=n=2:v=0:a=1"
                // normalize=1 would halve both files and get louder once the shorter one ends
                CombineAudioMode.MIX -> "amix=inputs=2:duration=longest:normalize=0"
            }
            // Two loud files together, or a raised volume, can exceed the maximum and would crackle
            val canClip = request.mode == CombineAudioMode.MIX || inputs.any { it.volumePercent > 100 }
            val output = if (canClip) "$combine,alimiter=limit=0.97:level=0:latency=1" else combine

            val args = mutableListOf("-y", "-i", request.first.path, "-i", request.second.path)
            args += listOf(
                "-filter_complex", "${prepared.joinToString(";")};[a0][a1]$output[a]",
                "-map", "[a]",
                "-map_metadata", "-1",
                "-map_chapters", "-1",
                "-ar", "$sampleRate"
            )
            val bitrate = "${request.bitrateKbps}k"
            val is24Bit = inputs.any { (it.probe.audioBitDepth ?: 0) > 16 }
            args += when (request.format) {
                AudioFormat.M4A -> listOf("-c:a", "aac", "-b:a", bitrate)
                AudioFormat.MP3 -> listOf("-c:a", "libmp3lame", "-b:a", bitrate)
                AudioFormat.OPUS -> {
                    // libopus refuses more than 256 kbps per channel
                    val kbps = if (isMono) request.bitrateKbps.coerceAtMost(256) else request.bitrateKbps
                    listOf("-c:a", "libopus", "-b:a", "${kbps}k", "-vbr", "on")
                }
                AudioFormat.FLAC -> listOf("-c:a", "flac", "-sample_fmt", if (is24Bit) "s32" else "s16")
                AudioFormat.WAV -> listOf("-c:a", if (is24Bit) "pcm_s24le" else "pcm_s16le")
            }
            args += outputPath
            return args
        }

        /** The higher of both rates, at least 44.1 kHz because lower ones limit the bitrate. */
        private fun combinedSampleRate(request: CombineAudioRequest): Int {
            val highest = maxOf(
                request.first.probe.audioSampleRate ?: 0,
                request.second.probe.audioSampleRate ?: 0,
                44_100
            )
            return when (request.format) {
                AudioFormat.OPUS -> 48_000
                AudioFormat.MP3 -> highest.coerceAtMost(48_000)
                AudioFormat.M4A -> highest.coerceAtMost(96_000)
                AudioFormat.FLAC, AudioFormat.WAV -> highest
            }
        }

        private fun channelFilter(input: CombineAudioInput, isMono: Boolean): String = when {
            isMono -> "aformat=channel_layouts=mono"
            // aformat would make a mono file 3 dB quieter than the other one
            input.probe.audioChannels == 1 -> "pan=stereo|c0=c0|c1=c0"
            else -> "aformat=channel_layouts=stereo"
        }

        // Locale.US: FFmpeg needs a decimal point even where the phone's language uses a comma
        private fun volumeFilter(percent: Int): String =
            "volume=%.2f".format(Locale.US, percent / 100.0)

        internal fun describeAddAudioFailure(log: String?, fallback: String): String =
            if (log?.contains("codec not currently supported in container") == true) {
                "This video's format can't be saved as MP4 without re-encoding it"
            } else {
                "FFmpeg failed: $fallback"
            }

        private fun uniqueOutputFile(dir: File, baseName: String, ext: String): File {
            val safeBase = baseName.ifBlank { "audio_${System.currentTimeMillis()}" }
            var candidate = File(dir, "$safeBase.$ext")
            var index = 1
            while (candidate.exists()) {
                candidate = File(dir, "${safeBase}_$index.$ext")
                index++
            }
            return candidate
        }
    }
}
