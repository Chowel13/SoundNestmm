/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.automix

import org.junit.Assert.assertEquals
import org.junit.Test

class HarmonicCompatibilityTest {

    private fun stubAnalysis(key: Int, strength: Double = 0.9) = TrackAnalysis(
        duration = 120.0,
        contentStart = 0.0,
        contentEnd = 120.0,
        loudnessDb = -10.0,
        key = key,
        keyStrength = strength,
        bpm = 120.0,
        steady = true,
        head = null,
        tail = null,
        beats = doubleArrayOf(),
        barStarts = doubleArrayOf(),
        barDb = floatArrayOf(),
        barLowDb = floatArrayOf(),
        barHighDb = floatArrayOf(),
        barCentre = floatArrayOf(),
        barNovelty = floatArrayOf(),
        phraseOffset = 0,
        stereo = true,
        headDown = Double.NaN,
        tailDown = Double.NaN,
    )

    @Test
    fun `maps C major and A minor to relative Camelot 8B and 8A`() {
        assertEquals(8 to true, HarmonicCompatibility.camelot(0))
        assertEquals(8 to false, HarmonicCompatibility.camelot(12 + 9))
    }

    @Test
    fun `scores compatible, near, clash, and unknown keys`() {
        val cMaj = stubAnalysis(0)
        val aMin = stubAnalysis(12 + 9) // 8A (1 step from 8B)
        val dMaj = stubAnalysis(2) // 10B (2 steps from 8B)
        val fSharpMaj = stubAnalysis(6) // 2B (6 steps from 8B)
        val unknown = stubAnalysis(-1, strength = 0.0)

        assertEquals(0.0, HarmonicCompatibility.keyDistance(cMaj, aMin), 1e-9)
        assertEquals(1.0, HarmonicCompatibility.keyDistance(cMaj, dMaj), 1e-9)
        assertEquals(2.0, HarmonicCompatibility.keyDistance(cMaj, fSharpMaj), 1e-9)
        assertEquals(0.0, HarmonicCompatibility.keyDistance(cMaj, unknown), 1e-9)
    }
}
