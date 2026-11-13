package com.splislices.app.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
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

    /**
     * Decode an Opus audio file into a raw 32-bit Float PCM stereo file.
     * Uses Android platform MediaCodec for hardware-accelerated/low-overhead decoding.
     */
    fun decodeToRawPcm(
        opusFile: File,
        targetPcmFile: File,
        targetSampleRate: Int = 48000
    ): DecodeResult {
        val startTime = System.currentTimeMillis()
        val extractor = MediaExtractor()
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
            extractor.release()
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
        codec.configure(format, null, null, 0)
        codec.start()

        val info = MediaCodec.BufferInfo()
        var sawInputEOS = false
        var sawOutputEOS = false
        var totalFrames = 0L

        targetPcmFile.parentFile?.mkdirs()
        val fos = FileOutputStream(targetPcmFile)
        val bos = BufferedOutputStream(fos, 65536)

        // Reusable float buffer to write bytes
        val byteBuffer = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)

        try {
            while (!sawOutputEOS) {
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
                        outputBuffer.position(info.offset)
                        outputBuffer.limit(info.offset + info.size)

                        val pcmFormat = if (codec.outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            codec.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }

                        if (pcmFormat == AudioFormat.ENCODING_PCM_FLOAT) {
                            val chunkFrames = info.size / (channels * 4)
                            totalFrames += chunkFrames
                            while (outputBuffer.hasRemaining()) {
                                val bytesToWrite = Math.min(outputBuffer.remaining(), byteBuffer.capacity())
                                outputBuffer.get(byteBuffer.array(), 0, bytesToWrite)
                                bos.write(byteBuffer.array(), 0, bytesToWrite)
                            }
                        } else {
                            val shortBuffer = outputBuffer.asShortBuffer()
                            val numSamples = shortBuffer.remaining()
                            val chunkFrames = numSamples / channels
                            totalFrames += chunkFrames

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
                    }

                    codec.releaseOutputBuffer(outputBufferId, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEOS = true
                    }
                }
            }
        } finally {
            bos.flush()
            bos.close()
            fos.close()
            codec.stop()
            codec.release()
            extractor.release()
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
    }
}
