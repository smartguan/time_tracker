package com.timetracker.app.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import com.timetracker.app.logging.TelemetryLogger
import java.io.File

data class RecordedAudioClip(
    val bytes: ByteArray,
    val mimeType: String,
    val durationMs: Long
)

/**
 * Lightweight native AAC/M4A audio recorder for direct multimodal audio-to-Gemini inference.
 * Records 16kHz / 32kbps mono AAC (~4 KB/sec) into app cache and deletes the temp file after reading.
 */
class AudioClipRecorder(
    private val context: Context,
    private val logger: TelemetryLogger
) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startTimeMs: Long = 0L

    val isRecording: Boolean
        get() = recorder != null

    fun startRecording(): Result<Unit> = runCatching {
        cancel()
        val file = File(context.cacheDir, "voice_clip_${System.currentTimeMillis()}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        mr.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(16_000)
            setAudioEncodingBitRate(32_000)
            setMaxDuration(30_000) // 30s safety cap
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        recorder = mr
        outputFile = file
        startTimeMs = System.currentTimeMillis()
        logger.trace("AudioClip", "Started multimodal audio recording")
    }.onFailure { ex ->
        logger.error("AudioClip", "Failed to start audio recording", ex)
        cancel()
    }

    fun stopAndRead(): Result<RecordedAudioClip> = runCatching {
        val mr = recorder ?: throw IllegalStateException("Recorder is not active.")
        val file = outputFile ?: throw IllegalStateException("No audio output file.")
        val durationMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)

        try {
            mr.stop()
        } finally {
            runCatching { mr.reset() }
            runCatching { mr.release() }
            recorder = null
            outputFile = null
        }

        val bytes = try {
            if (!file.exists() || file.length() == 0L) {
                throw IllegalStateException("Recorded audio was empty. Hold or speak for at least 1 second.")
            }
            file.readBytes()
        } finally {
            runCatching { file.delete() }
        }

        logger.trace("AudioClip", "Captured audio clip", mapOf("bytes" to bytes.size, "durationMs" to durationMs))
        RecordedAudioClip(bytes = bytes, mimeType = "audio/mp4", durationMs = durationMs)
    }.onFailure { ex ->
        logger.error("AudioClip", "Failed to stop/read audio clip", ex)
        cancel()
    }

    fun cancel() {
        recorder?.let { mr ->
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        recorder = null
        outputFile?.let { runCatching { it.delete() } }
        outputFile = null
    }
}
