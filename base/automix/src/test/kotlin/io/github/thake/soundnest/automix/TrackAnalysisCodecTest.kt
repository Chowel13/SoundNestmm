/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.automix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class TrackAnalysisCodecTest {

    @Test
    fun `round-trips TrackAnalysis through binary codec`() {
        val analysis = TrackAnalysis(
            duration = 180.5,
            contentStart = 0.2,
            contentEnd = 179.8,
            loudnessDb = -9.5,
            key = 0,
            keyStrength = 0.85,
            bpm = 124.0,
            steady = true,
            head = Grid(0.2, 0.48387, 32, 0.95, 2.1, 0.8),
            tail = Grid(160.0, 0.48387, 32, 0.92, 3.0, 0.75),
            beats = doubleArrayOf(0.2, 0.68, 1.16),
            barStarts = doubleArrayOf(0.2, 2.13),
            barDb = floatArrayOf(-10f, -8f),
            barLowDb = floatArrayOf(-12f, -11f),
            barHighDb = floatArrayOf(-14f, -13f),
            barCentre = floatArrayOf(0.5f, 0.6f),
            barNovelty = floatArrayOf(0.1f, 0.7f),
            phraseOffset = 0,
            stereo = true,
            headDown = 0.2,
            tailDown = 160.0,
            note = "test-note",
            barVocalRisk = floatArrayOf(0.1f, 0.9f),
            audioKey = "abc123",
            barBassDb = floatArrayOf(-15f, -14f),
            headPhase = PhaseStats(1000L, 4000L),
            tailPhase = null,
            headMetre = 4f,
            tailMetre = 4f,
            modelBeats = doubleArrayOf(0.2, 0.68),
            barDownConfidence = floatArrayOf(0.9f, 0.8f),
        )

        val bytes = ByteArrayOutputStream().use { out ->
            TrackAnalysisCodec.write(analysis, out)
            out.toByteArray()
        }
        val decoded = TrackAnalysisCodec.read(ByteArrayInputStream(bytes))!!
        assertEquals(analysis.duration, decoded.duration, 1e-9)
        assertEquals(analysis.bpm, decoded.bpm, 1e-9)
        assertEquals(analysis.audioKey, decoded.audioKey)
        assertEquals(analysis.note, decoded.note)
        assertEquals(analysis.headPhase?.medianUs, decoded.headPhase?.medianUs)
        assertNull(decoded.tailPhase)
        assertEquals(2, decoded.bars)
    }

    @Test
    fun `returns null on mismatched version`() {
        val bytes = ByteArrayOutputStream().use { out ->
            DataOutputStream(out).writeInt(999_999)
            out.toByteArray()
        }
        assertNull(TrackAnalysisCodec.read(ByteArrayInputStream(bytes)))
    }
}
