/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

/**
 * Aligns word-timed lyrics from an external catalogue (Apple Music, Kugou, NetEase) onto
 * Spotify's line timestamps by computing the median intro offset across uniquely occurring lines.
 *
 * Pure JVM helper extracted from [LyricsApi] for SRP and deterministic unit testing.
 */
internal object LyricsAlignment {
    /** How far a paired line may sit from the usual gap and still agree with it. */
    const val ALIGN_TOLERANCE_MS = 1_500L

    /** The most two recordings' intros are taken to differ by; more is another cut or a wrong pairing. */
    const val MAX_ALIGN_SHIFT_MS = 20_000L

    /** Minimum absolute shift worth applying (sub-60ms shifts are noise). */
    const val MIN_SHIFT_MS = 60L

    fun alignTo(
        words: Lyrics,
        spotify: Lyrics?,
        log: (String) -> Unit = {},
    ): Lyrics? {
        if (spotify == null || !spotify.synced) return words
        fun uniqueKeys(lines: List<LyricLine>) =
            lines.map { LyricsMatch.key(it.text) }
                .filter { it.length >= 6 }
                .groupingBy { it }
                .eachCount()
                .filterValues { it == 1 }
                .keys

        val theirs = spotify.lines.filter { it.timeMs > 0 && LyricsMatch.key(it.text).length >= 6 }
        val shared = uniqueKeys(theirs) intersect uniqueKeys(words.lines)
        val theirAt = theirs.associateBy { LyricsMatch.key(it.text) }
        val gaps = words.lines.mapNotNull { l ->
            val key = LyricsMatch.key(l.text)
            theirAt[key]?.takeIf { key in shared }?.let { it.timeMs - l.timeMs }
        }
        if (gaps.size < 3) {
            if (gaps.isEmpty()) return words
            log("${words.provider}: only ${gaps.size} lines to compare with Spotify's timing, Spotify's lines kept")
            return null
        }
        val shift = gaps.sorted()[gaps.size / 2]
        val agreeing = gaps.count { kotlin.math.abs(it - shift) <= ALIGN_TOLERANCE_MS }
        if (agreeing < maxOf(3, (gaps.size * 0.6).toInt()) || kotlin.math.abs(shift) > MAX_ALIGN_SHIFT_MS) {
            log("${words.provider}: timing off Spotify's by $shift ms, $agreeing of ${gaps.size} lines agree: Spotify's lines kept")
            return null
        }
        if (kotlin.math.abs(shift) < MIN_SHIFT_MS) return words
        log("${words.provider}: moved by $shift ms to Spotify's timing ($agreeing of ${gaps.size} lines)")
        return words.copy(
            lines = words.lines.map { l ->
                l.copy(
                    timeMs = (l.timeMs + shift).coerceAtLeast(0),
                    words = l.words?.map { w ->
                        w.copy(
                            startMs = (w.startMs + shift).coerceAtLeast(0),
                            endMs = if (w.endMs > 0) (w.endMs + shift).coerceAtLeast(0) else 0,
                        )
                    },
                )
            },
        )
    }
}
