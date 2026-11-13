package com.splislices.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

class AudioMathTest {

    private fun semitoneToPitchRatio(semitone: Int): Double {
        val clamped = semitone.coerceIn(-6, 6)
        return 2.0.pow(clamped / 12.0)
    }

    private fun bpmToTempoFactor(targetBpm: Int, originalBpm: Double): Float {
        val minBpm = (originalBpm * 0.50).roundToInt()
        val maxBpm = (originalBpm * 1.50).roundToInt()
        val clampedBpm = targetBpm.coerceIn(minBpm, maxBpm)
        return (clampedBpm / originalBpm).toFloat()
    }

    private fun tempoFactorToPercent(factor: Float): Int {
        return (factor * 100f).roundToInt()
    }

    @Test
    fun testTransposeSemitoneToPitchRatio() {
        assertEquals(1.0, semitoneToPitchRatio(0), 1e-6)

        // +1 semitone ~ 1.059463
        assertEquals(1.059463, semitoneToPitchRatio(1), 1e-4)

        // -1 semitone ~ 0.943874
        assertEquals(0.943874, semitoneToPitchRatio(-1), 1e-4)

        // +6 semitones (tritone) ~ 1.414213 (sqrt(2))
        assertEquals(Math.sqrt(2.0), semitoneToPitchRatio(6), 1e-5)

        // -6 semitones ~ 0.707106 (1 / sqrt(2))
        assertEquals(1.0 / Math.sqrt(2.0), semitoneToPitchRatio(-6), 1e-5)

        // Clamping check (> 6 clamped to 6)
        assertEquals(semitoneToPitchRatio(6), semitoneToPitchRatio(8), 1e-6)
        assertEquals(semitoneToPitchRatio(-6), semitoneToPitchRatio(-10), 1e-6)
    }

    @Test
    fun testBpmToTempoConversion() {
        val baseBpm = 120.0

        // 100% tempo
        val factor100 = bpmToTempoFactor(120, baseBpm)
        assertEquals(1.0f, factor100, 1e-4f)
        assertEquals(100, tempoFactorToPercent(factor100))

        // 50% min tempo (60 BPM)
        val factor50 = bpmToTempoFactor(60, baseBpm)
        assertEquals(0.5f, factor50, 1e-4f)
        assertEquals(50, tempoFactorToPercent(factor50))

        // 150% max tempo (180 BPM)
        val factor150 = bpmToTempoFactor(180, baseBpm)
        assertEquals(1.5f, factor150, 1e-4f)
        assertEquals(150, tempoFactorToPercent(factor150))

        // Clamping checks
        val factorUnder = bpmToTempoFactor(30, baseBpm)
        assertEquals(0.5f, factorUnder, 1e-4f)

        val factorOver = bpmToTempoFactor(240, baseBpm)
        assertEquals(1.5f, factorOver, 1e-4f)
    }

    @Test
    fun testStepBpmIncrements() {
        val originalBpm = 152.0 // The Jansen tempo
        val minBpm = (originalBpm * 0.50).roundToInt() // 76
        val maxBpm = (originalBpm * 1.50).roundToInt() // 228

        var currentBpm = 152
        currentBpm += 1 // Step +1 BPM
        assertEquals(153, currentBpm)

        val factor = bpmToTempoFactor(currentBpm, originalBpm)
        val percent = tempoFactorToPercent(factor)
        assertEquals(101, percent) // 153 / 152 = 1.00657 -> 101%

        assertTrue(currentBpm in minBpm..maxBpm)
    }
}
