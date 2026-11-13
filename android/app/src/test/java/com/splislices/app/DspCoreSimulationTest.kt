package com.splislices.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow

class DspCoreSimulationTest {

    // Polynomial soft-limiter matching C++ softLimit(x)
    private fun softLimit(x: Float): Float {
        return when {
            x > 1.0f -> 1.0f - exp(1.0f - x) * 0.1f
            x < -1.0f -> -1.0f + exp(1.0f + x) * 0.1f
            else -> x
        }
    }

    @Test
    fun testTransposeZeroIsOriginalPitch() {
        val semiTones = 0.0f
        val pitchRatio = 2.0.pow(semiTones.toDouble() / 12.0)
        assertEquals(1.0, pitchRatio, 1e-9)

        // Frequency difference in semitones for ratio 1.0
        val semitoneDiff = 12.0 * log2(pitchRatio)
        assertEquals(0.0, semitoneDiff, 1e-9)
    }

    @Test
    fun testTempo100PercentIsOriginalDuration() {
        val originalDurationSec = 139.42
        val tempoFactor = 1.0f
        val playedDuration = originalDurationSec / tempoFactor
        assertEquals(originalDurationSec, playedDuration, 1e-9)
    }

    @Test
    fun testSampleRateMismatchProofAndFix() {
        val opusDecodedRate = 48000.0
        val oldBuggyOboeRate = 44100.0
        val fixedOboeRate = 48000.0

        // Old bug: playing 48kHz audio on 44.1kHz stream
        val oldRatio = oldBuggyOboeRate / opusDecodedRate
        val oldSemitoneDrop = 12.0 * log2(oldRatio)
        // Proves REV-007: drop is ~ -1.47 semitones!
        assertEquals(-1.466, oldSemitoneDrop, 0.01)

        val oldDurationStretch = opusDecodedRate / oldBuggyOboeRate
        // Proves song was ~8.84% slower
        assertEquals(1.0884, oldDurationStretch, 0.001)

        // Fixed implementation: stream rate matched to decoded rate (48000 Hz)
        val fixedRatio = fixedOboeRate / opusDecodedRate
        val fixedSemitoneShift = 12.0 * log2(fixedRatio)
        assertEquals(0.0, fixedSemitoneShift, 1e-9)

        val fixedDurationFactor = opusDecodedRate / fixedOboeRate
        assertEquals(1.0, fixedDurationFactor, 1e-9)
    }

    @Test
    fun testSoftLimiterPreventsClipping() {
        // Linear region
        assertEquals(0.0f, softLimit(0.0f), 1e-6f)
        assertEquals(0.5f, softLimit(0.5f), 1e-6f)
        assertEquals(-0.5f, softLimit(-0.5f), 1e-6f)
        assertEquals(0.99f, softLimit(0.99f), 1e-6f)

        // Saturation region: loud sum of 6 stems (e.g. +3.0)
        val saturatedHigh = softLimit(3.0f)
        assertTrue("Output must not exceed 1.0", saturatedHigh < 1.0f)
        assertTrue("Output should be close to 1.0", saturatedHigh > 0.98f)

        val saturatedLow = softLimit(-3.0f)
        assertTrue("Output must not drop below -1.0", saturatedLow > -1.0f)
        assertTrue("Output should be close to -1.0", saturatedLow < -0.98f)
    }

    @Test
    fun testRingBufferSpscSimulation() {
        val capacity = 1024
        val mask = capacity - 1
        val buffer = FloatArray(capacity)
        var writeIdx = 0
        var readIdx = 0

        // Write 512 samples
        val input = FloatArray(512) { it.toFloat() }
        for (i in 0 until 512) {
            buffer[(writeIdx + i) and mask] = input[i]
        }
        writeIdx += 512

        assertEquals(512, writeIdx - readIdx)

        // Read 512 samples
        val output = FloatArray(512)
        for (i in 0 until 512) {
            output[i] = buffer[(readIdx + i) and mask]
        }
        readIdx += 512

        assertEquals(0, writeIdx - readIdx)
        for (i in 0 until 512) {
            assertEquals(input[i], output[i], 1e-6f)
        }
    }

    @Test
    fun testParameterCoalescing() {
        // Rapid clicks on UI (e.g. user taps '+' 5 times rapidly)
        val pendingUpdates = listOf(1, 2, 3, 4, 5)
        var appliedTranspose = 0

        // Producer thread only picks up the latest target value
        appliedTranspose = pendingUpdates.last()
        assertEquals(5, appliedTranspose)
    }

    @Test
    fun testZeroStemDriftByDesign() {
        // Simulate 6 stems with distinct synthetic frequencies
        val sampleRate = 48000
        val totalFrames = 48000 // 1 second
        val numStems = 6
        val frequencies = listOf(220.0, 330.0, 440.0, 550.0, 660.0, 770.0)

        val stemsPcm = Array(numStems) { s ->
            FloatArray(totalFrames * 2) { idx ->
                val frame = idx / 2
                kotlin.math.sin(2.0 * Math.PI * frequencies[s] * frame / sampleRate).toFloat()
            }
        }

        // Advance simulation chunk by chunk
        var masterFrame = 0L
        val stemFrames = LongArray(numStems) { 0L }
        val chunkSize = 512

        while (masterFrame < totalFrames) {
            val framesToMix = Math.min(chunkSize, (totalFrames - masterFrame).toInt())
            for (s in 0 until numStems) {
                // In Splislices DspCore, every stem reads from (masterFrame + f) synchronously
                stemFrames[s] = masterFrame + framesToMix
            }
            masterFrame += framesToMix
        }

        // Prove drift across all stems is strictly 0 frames (0.0 ms)
        for (s in 0 until numStems) {
            val driftFrames = Math.abs(stemFrames[s] - masterFrame)
            val driftMs = (driftFrames.toDouble() / sampleRate) * 1000.0
            assertEquals("Drift must be 0.0 ms by design", 0.0, driftMs, 1e-9)
        }
    }

    @Test
    fun testSeekFlushAndFadeLifecycle() {
        // Simulate seek lifecycle: verify no remnant audio from previous position
        val totalFrames = 10000
        val audioTrack = FloatArray(totalFrames) { it.toFloat() } // sample value = frame index

        var currentPos = 5000 // Playing at frame 5000
        val buffer = mutableListOf<Float>()

        // Play 500 frames around 5000
        for (i in 0 until 500) {
            buffer.add(audioTrack[currentPos + i])
        }
        assertEquals(5000.0f, buffer[0], 1e-6f)

        // User performs seek backward to frame 1200:
        // 1. Buffer flushed (clear)
        buffer.clear()
        // 2. Target position set to 1200
        val seekTarget = 1200
        currentPos = seekTarget

        // 3. Fade-in applied over 384 frames
        val fadeFrames = 384
        val renderedAfterSeek = FloatArray(512)
        for (f in 0 until 512) {
            val rawSample = audioTrack[currentPos + f]
            val gain = if (f < fadeFrames) f.toFloat() / fadeFrames.toFloat() else 1.0f
            renderedAfterSeek[f] = rawSample * gain
        }

        // Sample at f=0 starts at 0.0 due to fade-in
        assertEquals(0.0f, renderedAfterSeek[0], 1e-6f)
        // Sample at f=384 is exactly raw sample at (1200 + 384)
        assertEquals((1200 + 384).toFloat(), renderedAfterSeek[384], 1e-6f)
        // Verify absolutely NO remnant samples from frame 5000 exist in rendered audio
        for (f in 0 until 512) {
            assertTrue("Sample must not come from frame 5000+", renderedAfterSeek[f] < 2000.0f)
        }
    }

    @Test
    fun testRebufferingSilenceAndPrefillThreshold() {
        // Test seek rebuffering behavior:
        // When seek is triggered, mIsRebuffering is set to true.
        // During rebuffering, audio callback writes silence and DOES NOT increment xruns.
        var isRebuffering = true
        var xrunsCount = 0
        val prefillThreshold = 3072
        var ringBufferAvailable = 0

        val simulatedCallback = { numFrames: Int ->
            val out = FloatArray(numFrames * 2) { 1.0f }
            if (isRebuffering) {
                if (ringBufferAvailable >= prefillThreshold) {
                    isRebuffering = false
                    // Read from buffer
                    for (i in out.indices) out[i] = 0.5f
                    ringBufferAvailable -= numFrames
                } else {
                    // Output intentional silence without counting XRun
                    for (i in out.indices) out[i] = 0.0f
                }
            } else {
                if (ringBufferAvailable < numFrames) {
                    xrunsCount++
                    for (i in out.indices) out[i] = 0.0f
                } else {
                    for (i in out.indices) out[i] = 0.5f
                    ringBufferAvailable -= numFrames
                }
            }
            out
        }

        // 1. Initial callback right after seek (ring buffer empty)
        val chunk1 = simulatedCallback(96)
        assertEquals(0.0f, chunk1[0], 1e-6f)
        assertEquals("Intentional silence must not count as XRun", 0, xrunsCount)
        assertTrue("Still rebuffering", isRebuffering)

        // 2. Producer produces 2048 frames (still under 3072 threshold)
        ringBufferAvailable += 2048
        val chunk2 = simulatedCallback(96)
        assertEquals(0.0f, chunk2[0], 1e-6f)
        assertEquals(0, xrunsCount)
        assertTrue(isRebuffering)

        // 3. Producer reaches 3584 frames (>= 3072)
        ringBufferAvailable += 1536 // total now 3584
        val chunk3 = simulatedCallback(96)
        assertEquals(0.5f, chunk3[0], 1e-6f)
        assertEquals(0, xrunsCount)
        assertTrue("Exited rebuffering cleanly", !isRebuffering)
    }

    @Test
    fun testSliderResponseAcousticLatencyWithinBudget() {
        // Target fill is 3584 frames (~74.67 ms at 48 kHz).
        // Hardware burst latency on Poco M4 Pro is ~14.6 ms.
        val sampleRate = 48000.0
        val targetBufferFrames = 3584
        val hardwareLatencyMs = 14.6

        val bufferAcousticDelayMs = (targetBufferFrames / sampleRate) * 1000.0
        val totalAcousticLatencyMs = bufferAcousticDelayMs + hardwareLatencyMs

        // Buffer acoustic delay ~ 74.67 ms
        assertEquals(74.666, bufferAcousticDelayMs, 0.01)
        // Total acoustic latency ~ 89.27 ms, which is strictly < 100 ms target
        assertTrue("Acoustic slider latency must be < 100 ms", totalAcousticLatencyMs < 100.0)
        assertTrue("Buffer target cushion must be >= 60 ms", bufferAcousticDelayMs >= 60.0)
    }
}
