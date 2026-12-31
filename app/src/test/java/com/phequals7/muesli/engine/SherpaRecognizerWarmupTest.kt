package com.phequals7.muesli.engine

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaRecognizerWarmupTest {

    @After
    fun tearDown() {
        repeat(10) { SherpaRecognizerHolder.endCapture() }
        SherpaRecognizerHolder.reset()
    }

    @Test
    fun `capture counting tracks active captures and enables model switching when idle`() {
        assertFalse(SherpaRecognizerHolder.isCaptureActive)
        assertTrue(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.beginCapture()
        assertTrue(SherpaRecognizerHolder.isCaptureActive)
        assertFalse(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.beginCapture()
        assertTrue(SherpaRecognizerHolder.isCaptureActive)
        assertFalse(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.endCapture()
        assertTrue(SherpaRecognizerHolder.isCaptureActive)
        assertFalse(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.endCapture()
        assertFalse(SherpaRecognizerHolder.isCaptureActive)
        assertTrue(SherpaRecognizerHolder.canSwitchOrDeleteModel())
    }

    @Test
    fun `extra endCapture calls clamp counter at zero`() {
        SherpaRecognizerHolder.endCapture()
        SherpaRecognizerHolder.endCapture()
        assertFalse(SherpaRecognizerHolder.isCaptureActive)
        assertTrue(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.beginCapture()
        assertTrue(SherpaRecognizerHolder.isCaptureActive)
        assertFalse(SherpaRecognizerHolder.canSwitchOrDeleteModel())

        SherpaRecognizerHolder.endCapture()
        assertFalse(SherpaRecognizerHolder.isCaptureActive)
        assertTrue(SherpaRecognizerHolder.canSwitchOrDeleteModel())
    }

    @Test
    fun `reset returns false while capture is active and true when idle`() {
        assertTrue(SherpaRecognizerHolder.reset())

        SherpaRecognizerHolder.beginCapture()
        assertFalse(SherpaRecognizerHolder.reset())
        assertTrue(SherpaRecognizerHolder.isCaptureActive)

        SherpaRecognizerHolder.endCapture()
        assertTrue(SherpaRecognizerHolder.reset())
    }
}
