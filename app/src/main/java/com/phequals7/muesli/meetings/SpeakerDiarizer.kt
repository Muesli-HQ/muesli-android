package com.phequals7.muesli.meetings

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin merger that stitches overlapping diarization windows into a
 * single globally consistent speaker timeline.
 *
 * Each subsequent window re-clusters speaker IDs independently, so speaker `0`
 * in window 2 may correspond to speaker `1` in window 1. Matching uses maximum
 * temporal overlap inside the shared overlap region, with a midpoint cut so no
 * speech is duplicated or dropped at window boundaries.
 */
object WindowedSpeakerMerger {
    data class DiarizationWindow(
        val startSec: Float,
        val endSec: Float,
        val segments: List<SpeakerLabeler.SpeakerSegment>,
    )

    private const val MIN_MATCH_OVERLAP_SEC = 0.25f
    private const val MERGE_GAP_SEC = 0.25f

    fun merge(
        windows: List<DiarizationWindow>,
        overlapSec: Float,
    ): List<SpeakerLabeler.SpeakerSegment> {
        if (windows.isEmpty()) return emptyList()
        if (windows.size == 1) {
            return coalesce(windows.first().segments.sortedBy { it.startSec })
        }

        val merged = mutableListOf<SpeakerLabeler.SpeakerSegment>()
        var nextGlobalSpeakerId = 0

        val first = windows.first()
        val firstSpeakerMap = mutableMapOf<Int, Int>()
        for (seg in first.segments.sortedBy { it.startSec }) {
            if (seg.endSec <= seg.startSec) continue
            val globalId = firstSpeakerMap.getOrPut(seg.speaker) { nextGlobalSpeakerId++ }
            merged.add(seg.copy(speaker = globalId))
        }

        for (windowIdx in 1 until windows.size) {
            val window = windows[windowIdx]
            if (window.segments.isEmpty()) continue

            val overlapStart = window.startSec
            val overlapEnd = min(window.endSec, overlapStart + max(0f, overlapSec))
            val cutSec = (overlapStart + overlapEnd) / 2f

            // Compute total temporal overlap between each (localSpeaker, globalSpeaker) pair
            // inside the shared overlap region [overlapStart, overlapEnd].
            val overlapScores = mutableMapOf<Pair<Int, Int>, Float>()
            if (overlapEnd > overlapStart) {
                val prevOverlap = merged.filter { it.endSec > overlapStart && it.startSec < overlapEnd }
                val currOverlap = window.segments.filter { it.endSec > overlapStart && it.startSec < overlapEnd }
                for (curr in currOverlap) {
                    val cStart = max(curr.startSec, overlapStart)
                    val cEnd = min(curr.endSec, overlapEnd)
                    for (prev in prevOverlap) {
                        val start = max(cStart, max(prev.startSec, overlapStart))
                        val end = min(cEnd, min(prev.endSec, overlapEnd))
                        if (end > start) {
                            val key = curr.speaker to prev.speaker
                            overlapScores[key] = (overlapScores[key] ?: 0f) + (end - start)
                        }
                    }
                }
            }

            // Greedy one-to-one matching ordered by highest total overlap duration.
            val speakerMap = mutableMapOf<Int, Int>()
            val usedGlobalIds = mutableSetOf<Int>()
            val sortedPairs = overlapScores.entries.sortedByDescending { it.value }
            for ((pair, score) in sortedPairs) {
                if (score <= MIN_MATCH_OVERLAP_SEC) break
                val (localId, globalId) = pair
                if (localId !in speakerMap && globalId !in usedGlobalIds) {
                    speakerMap[localId] = globalId
                    usedGlobalIds.add(globalId)
                }
            }

            // Assign fresh global IDs for any new speakers appearing in this window.
            for (seg in window.segments) {
                if (seg.speaker !in speakerMap) {
                    speakerMap[seg.speaker] = nextGlobalSpeakerId++
                }
            }

            // Trim previously merged segments past the midpoint cut.
            val trimmedPrev = mutableListOf<SpeakerLabeler.SpeakerSegment>()
            for (seg in merged) {
                if (seg.startSec >= cutSec) continue
                val clampedEnd = min(seg.endSec, cutSec)
                if (clampedEnd > seg.startSec) {
                    trimmedPrev.add(seg.copy(endSec = clampedEnd))
                }
            }
            merged.clear()
            merged.addAll(trimmedPrev)

            // Append this window's remapped segments starting at the midpoint cut.
            for (seg in window.segments.sortedBy { it.startSec }) {
                if (seg.endSec <= cutSec) continue
                val clampedStart = max(seg.startSec, cutSec)
                if (seg.endSec > clampedStart) {
                    val globalId = speakerMap[seg.speaker] ?: nextGlobalSpeakerId++
                    merged.add(seg.copy(startSec = clampedStart, speaker = globalId))
                }
            }
        }

        return coalesce(merged)
    }

    private fun coalesce(
        segments: List<SpeakerLabeler.SpeakerSegment>,
    ): List<SpeakerLabeler.SpeakerSegment> {
        if (segments.isEmpty()) return emptyList()
        val out = mutableListOf<SpeakerLabeler.SpeakerSegment>()
        for (seg in segments) {
            if (seg.endSec <= seg.startSec) continue
            val last = out.lastOrNull()
            if (last != null && last.speaker == seg.speaker && seg.startSec - last.endSec <= MERGE_GAP_SEC) {
                out[out.lastIndex] = last.copy(endSec = max(last.endSec, seg.endSec))
            } else {
                out.add(seg)
            }
        }
        return out
    }
}

/**
 * On-device speaker diarization (who spoke when) for finished meetings —
 * the Android counterpart of the FluidAudio diarizer in muesli-ios.
 *
 * Both models are bundled in assets (no download):
 *   - pyannote segmentation 3.0 (int8, ~1.5 MB) finds speech turns
 *   - NeMo TitaNet-S (~40 MB) extracts speaker embeddings for clustering
 *
 * For long recordings (> 15 min), [diarizeWavFile] streams overlapping 10-minute
 * windows (~38 MB float PCM each) directly from disk and stitches speaker IDs
 * across boundaries via [WindowedSpeakerMerger], keeping memory bounded even
 * for multi-hour meetings.
 */
class SpeakerDiarizer(private val context: Context) {

    companion object {
        private const val TAG = "SpeakerDiarizer"
        private const val SAMPLE_RATE = 16_000
        private const val BYTES_PER_SAMPLE = 2
        private const val IO_BUFFER_BYTES = 64 * 1024

        const val SEGMENTATION_MODEL = "models/pyannote_segmentation_3_0.int8.onnx"
        const val EMBEDDING_MODEL = "models/nemo_en_titanet_small.onnx"

        const val SINGLE_PASS_MAX_SECONDS = 15 * 60
        const val WINDOW_SECONDS = 10 * 60
        const val WINDOW_OVERLAP_SECONDS = 30
    }

    private fun buildConfig(): OfflineSpeakerDiarizationConfig = OfflineSpeakerDiarizationConfig(
        segmentation = OfflineSpeakerSegmentationModelConfig(
            pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = SEGMENTATION_MODEL),
            numThreads = 2,
            provider = "cpu",
            debug = false,
        ),
        embedding = SpeakerEmbeddingExtractorConfig(
            model = EMBEDDING_MODEL,
            numThreads = 2,
            provider = "cpu",
            debug = false,
        ),
        // Unknown speaker count: let fast-clustering decide by threshold.
        clustering = FastClusteringConfig(numClusters = -1, threshold = 0.5f),
        minDurationOn = 0.3f,
        minDurationOff = 0.5f,
    )

    /** Diarizes an in-memory 16 kHz mono float PCM array into speaker segments. */
    fun diarize(pcm: FloatArray): List<SpeakerLabeler.SpeakerSegment> {
        Log.i(TAG, "Diarizing ${"%.1f".format(pcm.size / 16000f)}s of audio")
        val start = System.currentTimeMillis()
        val sd = OfflineSpeakerDiarization(assetManager = context.assets, config = buildConfig())
        try {
            val segments = sd.process(pcm)
            Log.i(
                TAG,
                "Diarization produced ${segments.size} segments " +
                    "(${segments.map { it.speaker }.toSet().size} speakers) " +
                    "in ${System.currentTimeMillis() - start} ms",
            )
            return segments.map {
                SpeakerLabeler.SpeakerSegment(startSec = it.start, endSec = it.end, speaker = it.speaker)
            }
        } finally {
            sd.release()
        }
    }

    /**
     * Memory-bounded diarization directly from a 16 kHz mono 16-bit PCM WAV file.
     *
     * Uses a single pass for recordings <= [SINGLE_PASS_MAX_SECONDS], and overlapping
     * [WINDOW_SECONDS] windows (step = `WINDOW_SECONDS - WINDOW_OVERLAP_SECONDS`) for
     * longer meetings so multi-hour recordings never allocate a whole-file float buffer.
     * Catches [OutOfMemoryError] and other failures gracefully, returning an empty list.
     */
    fun diarizeWavFile(wav: File): List<SpeakerLabeler.SpeakerSegment> {
        return try {
            val (dataOffset, dataSize) = CheckpointingAudioWriter.readWavDataOffsetAndSize(
                wav,
                trustActualLength = true,
            ) ?: return emptyList()
            val totalSamples = (dataSize / BYTES_PER_SAMPLE).coerceAtLeast(0L)
            if (totalSamples < SAMPLE_RATE) return emptyList()

            val totalSeconds = totalSamples.toDouble() / SAMPLE_RATE.toDouble()
            if (totalSeconds <= SINGLE_PASS_MAX_SECONDS) {
                val pcm = CheckpointingAudioWriter.readWavToFloatArray(wav)
                if (pcm.size < SAMPLE_RATE) return emptyList()
                return diarize(pcm)
            }

            val windowSamples = WINDOW_SECONDS.toLong() * SAMPLE_RATE
            val overlapSamples = WINDOW_OVERLAP_SECONDS.toLong() * SAMPLE_RATE
            val stepSamples = windowSamples - overlapSamples

            Log.i(
                TAG,
                "Windowed diarization for ${"%.1f".format(totalSeconds)}s WAV " +
                    "(${WINDOW_SECONDS}s windows, ${WINDOW_OVERLAP_SECONDS}s overlap)",
            )
            val totalStart = System.currentTimeMillis()
            val sd = OfflineSpeakerDiarization(assetManager = context.assets, config = buildConfig())
            try {
                val windows = mutableListOf<WindowedSpeakerMerger.DiarizationWindow>()
                RandomAccessFile(wav, "r").use { raf ->
                    var windowStartSample = 0L
                    while (windowStartSample < totalSamples) {
                        val remaining = totalSamples - windowStartSample
                        if (remaining < SAMPLE_RATE && windows.isNotEmpty()) break
                        val readSamples = min(windowSamples, remaining).toInt()
                        val pcm = readWavWindow(raf, dataOffset, windowStartSample, readSamples)
                        if (pcm.size >= SAMPLE_RATE) {
                            val startSec = windowStartSample.toFloat() / SAMPLE_RATE
                            val endSec = (windowStartSample + pcm.size).toFloat() / SAMPLE_RATE
                            val segments = sd.process(pcm).map {
                                SpeakerLabeler.SpeakerSegment(
                                    startSec = startSec + it.start,
                                    endSec = startSec + it.end,
                                    speaker = it.speaker,
                                )
                            }
                            windows.add(
                                WindowedSpeakerMerger.DiarizationWindow(
                                    startSec = startSec,
                                    endSec = endSec,
                                    segments = segments,
                                ),
                            )
                        }
                        if (windowStartSample + windowSamples >= totalSamples) break
                        windowStartSample += stepSamples
                    }
                }
                val merged = WindowedSpeakerMerger.merge(windows, WINDOW_OVERLAP_SECONDS.toFloat())
                Log.i(
                    TAG,
                    "Windowed diarization merged ${windows.size} windows into ${merged.size} segments " +
                        "(${merged.map { it.speaker }.toSet().size} speakers) " +
                        "in ${System.currentTimeMillis() - totalStart} ms",
                )
                merged
            } finally {
                sd.release()
            }
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Diarization ran out of memory for ${wav.name}: ${oom.message}")
            emptyList()
        } catch (t: Throwable) {
            Log.w(TAG, "Diarization failed for ${wav.name}: ${t.message}")
            emptyList()
        }
    }

    private fun readWavWindow(
        raf: RandomAccessFile,
        dataOffset: Long,
        startSample: Long,
        sampleCount: Int,
    ): FloatArray {
        val out = FloatArray(sampleCount)
        val buf = ByteArray(IO_BUFFER_BYTES)
        raf.seek(dataOffset + startSample * BYTES_PER_SAMPLE)
        var sampleIdx = 0
        var remainingBytes = sampleCount.toLong() * BYTES_PER_SAMPLE
        while (remainingBytes > 0L && sampleIdx < sampleCount) {
            val toRead = min(buf.size.toLong(), remainingBytes).toInt()
            val read = raf.read(buf, 0, toRead)
            if (read <= 1) break
            val pairs = read / BYTES_PER_SAMPLE
            var b = 0
            while (b < pairs && sampleIdx < sampleCount) {
                val lo = buf[b * 2].toInt() and 0xFF
                val hi = buf[b * 2 + 1].toInt()
                out[sampleIdx++] = ((hi shl 8) or lo).toShort() / 32768f
                b++
            }
            remainingBytes -= pairs * BYTES_PER_SAMPLE
        }
        return if (sampleIdx == sampleCount) out else out.copyOf(sampleIdx)
    }
}
