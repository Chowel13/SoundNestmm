/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LyricsAlignmentTest {

    @Test
    fun `shifts word-synced lines to match Spotify intro offset`() {
        val spotify = Lyrics(
            lines = listOf(
                LyricLine(5_000, "First unique opening line"),
                LyricLine(10_000, "Second unique verse line"),
                LyricLine(15_000, "Third unique bridge line"),
            ),
            synced = true,
            provider = "Spotify",
        )
        val external = Lyrics(
            lines = listOf(
                LyricLine(3_000, "First unique opening line", words = listOf(LyricWord(3_000, 3_500, "First"))),
                LyricLine(8_000, "Second unique verse line", words = listOf(LyricWord(8_000, 8_600, "Second"))),
                LyricLine(13_000, "Third unique bridge line", words = listOf(LyricWord(13_000, 13_700, "Third"))),
            ),
            synced = true,
            provider = "LyricsPlus",
        )

        val aligned = LyricsAlignment.alignTo(external, spotify)!!
        assertEquals(5_000L, aligned.lines[0].timeMs)
        assertEquals(5_000L, aligned.lines[0].words!![0].startMs)
        assertEquals(5_500L, aligned.lines[0].words!![0].endMs)
        assertEquals(15_000L, aligned.lines[2].timeMs)
    }

    @Test
    fun `rejects wildly shifted recordings beyond MAX_ALIGN_SHIFT_MS`() {
        val spotify = Lyrics(
            lines = listOf(
                LyricLine(40_000, "First unique opening line"),
                LyricLine(45_000, "Second unique verse line"),
                LyricLine(50_000, "Third unique bridge line"),
            ),
            synced = true,
            provider = "Spotify",
        )
        val external = Lyrics(
            lines = listOf(
                LyricLine(5_000, "First unique opening line"),
                LyricLine(10_000, "Second unique verse line"),
                LyricLine(15_000, "Third unique bridge line"),
            ),
            synced = true,
            provider = "LyricsPlus",
        )

        assertNull(LyricsAlignment.alignTo(external, spotify))
    }

    @Test
    fun `returns external lyrics unchanged when spotify is unsynced`() {
        val spotify = Lyrics(lines = listOf(LyricLine(0, "Plain text line")), synced = false)
        val external = Lyrics(lines = listOf(LyricLine(1_000, "Plain text line")), synced = true)
        assertSame(external, LyricsAlignment.alignTo(external, spotify))
    }
}
