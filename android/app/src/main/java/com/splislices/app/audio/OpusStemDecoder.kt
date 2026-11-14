package com.splislices.app.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DecodeResult(
    val pcmFile: File,
    val totalFrames: Long,
    val sampleRate: Int,
    val channels: Int,
    val decodeTimeMs: Long
)

object OpusStemDecoder {
    private const val TAG = "OpusStemDecoder"
    private const val TIMEOUT_US = 10000L
    private const val STALL_MS = 15_000L

    /**
     * Decode an Opus audio file into a raw 32-bit Float PCM stereo file.
     * Uses Android platform MediaCodec for hardware-accelerated/low-overhead decoding.
     */
    fun decodeToRawPcm(
        opusFile: File,
        targetPcmFile: File,
        targetSampleRate: Int = 48000,
        expectedSeconds: Double? = null,
        checkCancelled: () -> Unit = {},
        onFrames: (Long) -> Unit = {},
    ): DecodeResult {
        val startTime = System.currentTimeMillis()
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(opusFile.absolutePath)

            var audioTrackIndex = -1
            var format: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = trackFormat
                    break
                }
            }

            if (audioTrackIndex < 0 || format == null) {
                throw IllegalArgumentException("No audio track found in ${opusFile.name}")
            }

            extractor.selectTrack(audioTrackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/opus"
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                targetSampleRate
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }

            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var sawInputEOS = false
            var sawOutputEOS = false
            var totalFrames = 0L
            var lastOutput = SystemClock.elapsedRealtime()
            val maxFrames = expectedSeconds?.let { ((it + 1) * targetSampleRate).toLong() }

            targetPcmFile.parentFile?.mkdirs()

            // Reusable float buffer to write bytes
            val byteBuffer = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)

            BufferedOutputStream(FileOutputStream(targetPcmFile), 65536).use { bos ->
                while (!sawOutputEOS) {
                    checkCancelled()
                    check(SystemClock.elapsedRealtime() - lastOutput < STALL_MS) {
                        "Audio decoder stalled on ${opusFile.name}. Please retry."
                    }
                    if (!sawInputEOS) {
                        val inputBufferId = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inputBufferId >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputBufferId)
                            if (inputBuffer != null) {
                                val sampleSize = extractor.readSampleData(inputBuffer, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inputBufferId, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    sawInputEOS = true
                                } else {
                                    val pts = extractor.sampleTime
                                    codec.queueInputBuffer(inputBufferId, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outputBufferId = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (outputBufferId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val newFormat = codec.outputFormat
                        if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        Log.i(TAG, "Decoder output format changed: sampleRate=$sampleRate, channels=$channels")
                    } else if (outputBufferId >= 0) {
                        val outputBuffer = codec.getOutputBuffer(outputBufferId)
                        if (outputBuffer != null && info.size > 0) {
                            lastOutput = SystemClock.elapsedRealtime()
                            outputBuffer.position(info.offset)
                            outputBuffer.limit(info.offset + info.size)

                            val pcmFormat = if (codec.outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else {
                                AudioFormat.ENCODING_PCM_16BIT
                            }
                            check(pcmFormat == AudioFormat.ENCODING_PCM_FLOAT ||
                                pcmFormat == AudioFormat.ENCODING_PCM_16BIT) { "Unsupported decoded PCM encoding" }
                            val frameBytes = channels * if (pcmFormat == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            check(frameBytes > 0 && info.size % frameBytes == 0) { "Invalid decoded PCM frame size" }
                            val chunkFrames = info.size / frameBytes
                            check(maxFrames == null || totalFrames + chunkFrames <= maxFrames) {
                                "Decoded audio exceeds package duration: ${opusFile.name}"
                            }

                            if (pcmFormat == AudioFormat.ENCODING_PCM_FLOAT) {
                                while (outputBuffer.hasRemaining()) {
                                    val bytesToWrite = Math.min(outputBuffer.remaining(), byteBuffer.capacity())
                                    outputBuffer.get(byteBuffer.array(), 0, bytesToWrite)
                                    bos.write(byteBuffer.array(), 0, bytesToWrite)
                                }
                            } else {
                                val shortBuffer = outputBuffer.asShortBuffer()
                                val numSamples = shortBuffer.remaining()

                                byteBuffer.clear()
                                for (s in 0 until numSamples) {
                                    if (byteBuffer.remaining() < 4) {
                                        bos.write(byteBuffer.array(), 0, byteBuffer.position())
                                        byteBuffer.clear()
                                    }
                                    val sampleFloat = shortBuffer.get() / 32768.0f
                                    byteBuffer.putFloat(sampleFloat)
                                }
                                if (byteBuffer.position() > 0) {
                                    bos.write(byteBuffer.array(), 0, byteBuffer.position())
                                    byteBuffer.clear()
                                }
                            }
                            totalFrames += chunkFrames
                            onFrames(totalFrames)
                        }

                        codec.releaseOutputBuffer(outputBufferId, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEOS = true
                        }
                    }
                }
            }

            val decodeDuration = System.currentTimeMillis() - startTime
            Log.i(
                TAG,
                "Decoded ${opusFile.name} to ${targetPcmFile.name}: $totalFrames frames at ${sampleRate}Hz in ${decodeDuration}ms (${targetPcmFile.length() / (1024 * 1024)} MB)"
            )

            return DecodeResult(
                pcmFile = targetPcmFile,
                totalFrames = totalFrames,
                sampleRate = sampleRate,
                channels = channels,
                decodeTimeMs = decodeDuration
            )
        } finally {
            try { decoder?.release() } finally { extractor.release() }
        }
    }

    fun requireCacheSpace(directory: File, expectedSeconds: Double, stems: Int) {
        val bytes = ((expectedSeconds + 1) * 48_000 * 8 * stems).toLong()
        val available = directory.usableSpace
        check(available >= bytes) {
            "Not enough free storage for audio. Need ${(bytes + 1_048_575) / 1_048_576} MiB, " +
                "${available / 1_048_576} MiB available."
        }
    }
}
