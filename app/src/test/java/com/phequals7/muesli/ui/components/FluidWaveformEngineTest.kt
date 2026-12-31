package com.phequals7.muesli.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class FluidWaveformEngineTest {

    @Test
    fun `MuesliAudioLevel maps silence, quiet, normal, and loud speech`() {
        assertEquals(0f, MuesliAudioLevel.fromRms(0f), 0.0001f)
        assertEquals(0f, MuesliAudioLevel.fromRms(Float.NaN), 0.0001f)
        assertEquals(0f, MuesliAudioLevel.fromRms(-0.5f), 0.0001f)

        val quietRms = 10f.pow(-45f / 20f) // -45 dB
        assertTrue(
            "Expected quiet speech (-45 dB) > 0.05f, got ${MuesliAudioLevel.fromRms(quietRms)}",
            MuesliAudioLevel.fromRms(quietRms) > 0.05f,
        )

        val normalRms = 10f.pow(-28f / 20f) // -28 dB
        val normalLevel = MuesliAudioLevel.fromRms(normalRms)
        assertTrue(
            "Expected normal speech (-28 dB) in 0.35f..0.75f, got $normalLevel",
            normalLevel in 0.35f..0.75f,
        )

        assertTrue(
            "Expected loud speech (rms = 0.5f) > 0.9f, got ${MuesliAudioLevel.fromRms(0.5f)}",
            MuesliAudioLevel.fromRms(0.5f) > 0.9f,
        )
    }

    @Test
    fun `level mode scrolls a loud pulse from right bars toward left bars over time`() {
        val barCount = 24
        val engine = FluidWaveformEngine(barCount)
        val dt = 1f / 60f

        // Warm silence briefly, then inject a strong pulse for ~0.25s.
        repeat(6) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f) }
        repeat(15) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0.95f) }

        val peakAfterPulse = peakBarIndex(engine)
        assertTrue(
            "Expected pulse peak near right edge, got index $peakAfterPulse",
            peakAfterPulse >= barCount / 2,
        )

        // Advance in silence so the pulse scrolls toward the left.
        repeat(60) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f) }
        val peakLater = peakBarIndex(engine)
        assertTrue(
            "Expected pulse peak to shift left over time ($peakAfterPulse -> $peakLater)",
            peakLater < peakAfterPulse,
        )

        // Advance further so it moves even closer to index 0.
        repeat(45) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f) }
        val peakEvenLater = peakBarIndex(engine)
        assertTrue(
            "Expected pulse peak to continue scrolling left ($peakLater -> $peakEvenLater)",
            peakEvenLater <= peakLater,
        )
    }

    @Test
    fun `attack and release smooth transitions across multiple frames`() {
        val engine = FluidWaveformEngine(24)
        val dt = 1f / 60f

        // Ramp up with loud input.
        repeat(30) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 1f) }
        val peakHeight = (0 until engine.barCount).maxOf { engine.barHeightFraction(it) }
        assertTrue("Expected elevated bars after loud input, got $peakHeight", peakHeight > 0.5f)

        // Drop abruptly to silence — must NOT snap to zero on frame 1.
        engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f)
        val afterOneSilentFrame = (0 until engine.barCount).maxOf { engine.barHeightFraction(it) }
        assertTrue(
            "Expected smooth decay after 1 silent frame, got $afterOneSilentFrame",
            afterOneSilentFrame > 0.4f,
        )

        // Over time, sustained silence settles back toward zero.
        repeat(180) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f) }
        val settledMax = (0 until engine.barCount).maxOf { engine.barHeightFraction(it) }
        assertTrue("Expected settled silence near 0, got $settledMax", settledMax < 0.02f)
    }

    @Test
    fun `silence resting state stays near zero height with resting alpha`() {
        val engine = FluidWaveformEngine(24)
        val dt = 1f / 60f

        repeat(60) { engine.step(dt, MuesliWaveformMode.Level, rawLevel = 0f) }

        for (i in 0 until engine.barCount) {
            assertEquals("Bar $i resting height", 0f, engine.barHeightFraction(i), 0.01f)
            assertEquals("Bar $i resting alpha", 0.42f, engine.barAlpha(i), 0.02f)
        }
    }

    @Test
    fun `waiting mode glides highlight peak and reduceMotion holds heights steady`() {
        val engine = FluidWaveformEngine(24)
        val dt = 1f / 60f

        repeat(12) { engine.step(dt, MuesliWaveformMode.Waiting, rawLevel = null) }
        val firstPeak = peakBarIndex(engine)

        repeat(28) { engine.step(dt, MuesliWaveformMode.Waiting, rawLevel = null) }
        val secondPeak = peakBarIndex(engine)

        assertTrue(
            "Expected waiting highlight peak to glide across bars ($firstPeak -> $secondPeak)",
            firstPeak != secondPeak,
        )

        val reducedEngine = FluidWaveformEngine(24)
        repeat(30) { reducedEngine.step(dt, MuesliWaveformMode.Waiting, rawLevel = null, reduceMotion = true) }
        val baseline = FloatArray(reducedEngine.barCount) { reducedEngine.barHeightFraction(it) }

        repeat(30) { reducedEngine.step(dt, MuesliWaveformMode.Waiting, rawLevel = null, reduceMotion = true) }
        for (i in 0 until reducedEngine.barCount) {
            assertEquals(baseline[i], reducedEngine.barHeightFraction(i), 0.005f)
            assertEquals(0.14f, reducedEngine.barHeightFraction(i), 0.01f)
            assertEquals(0.55f, reducedEngine.barAlpha(i), 0.01f)
        }
    }

    private fun peakBarIndex(engine: FluidWaveformEngine): Int {
        var bestIdx = 0
        var bestVal = -1f
        for (i in 0 until engine.barCount) {
            val v = engine.barHeightFraction(i)
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }
}
