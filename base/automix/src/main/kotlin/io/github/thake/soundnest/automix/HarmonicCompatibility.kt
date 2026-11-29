/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.automix

import kotlin.math.min

/**
 * Pure Camelot-wheel harmonic key compatibility calculations (extracted from [MixPlanner] for SRP).
 */
object HarmonicCompatibility {
    private const val MIN_KEY_STRENGTH = 0.5

    fun isKnownKey(analysis: TrackAnalysis): Boolean =
        analysis.key >= 0 && analysis.keyStrength >= MIN_KEY_STRENGTH

    /** Same/neighbouring Camelot keys: 0; two steps: 1; further: 2. Unknown carries no clash evidence. */
    fun keyDistance(a: TrackAnalysis, b: TrackAnalysis): Double {
        if (!isKnownKey(a) || !isKnownKey(b)) return 0.0
        val (na, la) = camelot(a.key)
        val (nb, lb) = camelot(b.key)
        val d = min(Math.floorMod(na - nb, 12), Math.floorMod(nb - na, 12)) + if (la != lb) 1 else 0
        return when {
            d <= 1 -> 0.0
            d == 2 -> 1.0
            else -> 2.0
        }
    }

    /** Maps a 0..23 pitch-class/mode key (0..11 major, 12..23 minor) to (Camelot number 1..12, isMajor). */
    fun camelot(key: Int): Pair<Int, Boolean> {
        val major = key < 12
        val tonic = if (major) key else Math.floorMod(key - 12 + 3, 12)
        return (Math.floorMod(tonic * 7 + 7, 12) + 1) to major
    }
}
