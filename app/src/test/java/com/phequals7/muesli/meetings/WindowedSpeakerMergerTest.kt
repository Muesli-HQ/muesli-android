package com.phequals7.muesli.meetings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowedSpeakerMergerTest {

    @Test
    fun `empty input returns empty list`() {
        assertTrue(WindowedSpeakerMerger.merge(emptyList(), overlapSec = 30f).isEmpty())
    }

    @Test
    fun `single window preserves speakers and coalesces adjacent segments`() {
        val window = WindowedSpeakerMerger.DiarizationWindow(
            startSec = 0f,
            endSec = 600f,
            segments = listOf(
                SpeakerLabeler.SpeakerSegment(0f, 10f, speaker = 0),
                SpeakerLabeler.SpeakerSegment(10.1f, 20f, speaker = 0),
                SpeakerLabeler.SpeakerSegment(21f, 30f, speaker = 1),
            ),
        )
        val merged = WindowedSpeakerMerger.merge(listOf(window), overlapSec = 30f)
        assertEquals(2, merged.size)
        assertEquals(SpeakerLabeler.SpeakerSegment(0f, 20f, speaker = 0), merged[0])
        assertEquals(SpeakerLabeler.SpeakerSegment(21f, 30f, speaker = 1), merged[1])
    }

    @Test
    fun `two windows with flipped local speaker IDs stitch consistently without duplicate overlap`() {
        val w1 = WindowedSpeakerMerger.DiarizationWindow(
            startSec = 0f,
            endSec = 600f,
            segments = listOf(
                SpeakerLabeler.SpeakerSegment(0f, 250f, speaker = 0),
                SpeakerLabeler.SpeakerSegment(255f, 570f, speaker = 1),
                // Overlap [570, 600]: global 0 speaks 570..585, global 1 speaks 585..600.
                SpeakerLabeler.SpeakerSegment(570f, 585f, speaker = 0),
                SpeakerLabeler.SpeakerSegment(585f, 600f, speaker = 1),
            ),
        )
        val w2 = WindowedSpeakerMerger.DiarizationWindow(
            startSec = 570f,
            endSec = 1170f,
            segments = listOf(
                // Local speaker IDs are flipped in window 2 (local 1 == global 0, local 0 == global 1).
                SpeakerLabeler.SpeakerSegment(570f, 585f, speaker = 1),
                SpeakerLabeler.SpeakerSegment(585f, 640f, speaker = 0),
                SpeakerLabeler.SpeakerSegment(642f, 900f, speaker = 1),
            ),
        )

        val merged = WindowedSpeakerMerger.merge(listOf(w1, w2), overlapSec = 30f)
        // Only 2 distinct global speakers should exist.
        assertEquals(setOf(0, 1), merged.map { it.speaker }.toSet())
        // Ensure timeline is strictly non-overlapping and sorted.
        for (i in 1 until merged.size) {
            assertTrue(
                "Overlap at index $i: ${merged[i - 1]} vs ${merged[i]}",
                merged[i].startSec >= merged[i - 1].endSec - 0.001f,
            )
        }
        // Segment 585..640 should be attributed to global speaker 1 (same as 255..570).
        val spanning = merged.first { it.startSec <= 600f && it.endSec >= 630f }
        assertEquals(1, spanning.speaker)
        // Segment 642..900 should be attributed to global speaker 0.
        val tail = merged.last()
        assertEquals(0, tail.speaker)
        assertEquals(642f, tail.startSec, 0.01f)
        assertEquals(900f, tail.endSec, 0.01f)
    }

    @Test
    fun `six windows simulating 65 minute meeting keeps speakers consistent and assigns new ID`() {
        val windowSec = 600f
        val overlapSec = 30f
        val stepSec = windowSec - overlapSec
        val windows = mutableListOf<WindowedSpeakerMerger.DiarizationWindow>()

        for (i in 0 until 7) {
            val start = i * stepSec
            val end = start + windowSec
            val flipped = i % 2 == 1
            val sA = if (flipped) 1 else 0
            val sB = if (flipped) 0 else 1

            val segs = mutableListOf(
                SpeakerLabeler.SpeakerSegment(start, start + 15f, speaker = sA),
                SpeakerLabeler.SpeakerSegment(start + 15f, start + 30f, speaker = sB),
                SpeakerLabeler.SpeakerSegment(start + 35f, start + 300f, speaker = sA),
            )
            // Introduce a 3rd speaker in window 4 well past the overlap zone (non-overlapping).
            if (i == 4) {
                segs.add(SpeakerLabeler.SpeakerSegment(start + 305f, start + 400f, speaker = sB))
                segs.add(SpeakerLabeler.SpeakerSegment(start + 400f, start + 450f, speaker = 2))
                segs.add(SpeakerLabeler.SpeakerSegment(start + 450f, start + 570f, speaker = sB))
            } else {
                segs.add(SpeakerLabeler.SpeakerSegment(start + 305f, start + 570f, speaker = sB))
            }
            segs.add(SpeakerLabeler.SpeakerSegment(start + 570f, start + 585f, speaker = sA))
            segs.add(SpeakerLabeler.SpeakerSegment(start + 585f, end, speaker = sB))
            windows.add(WindowedSpeakerMerger.DiarizationWindow(start, end, segs))
        }

        val merged = WindowedSpeakerMerger.merge(windows, overlapSec)
        assertEquals(setOf(0, 1, 2), merged.map { it.speaker }.toSet())
        for (i in 1 until merged.size) {
            assertTrue(
                "Overlap at index $i: ${merged[i - 1]} vs ${merged[i]}",
                merged[i].startSec >= merged[i - 1].endSec - 0.001f,
            )
        }
        // Final window tail ends at 6*570 + 600 = 4020s (67 min).
        assertEquals(4020f, merged.last().endSec, 0.01f)
    }
}
