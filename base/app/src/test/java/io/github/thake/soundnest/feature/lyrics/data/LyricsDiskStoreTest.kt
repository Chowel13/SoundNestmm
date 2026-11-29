/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricsDiskStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `round-trips synced lyrics and respects expiry clock`() {
        var now = 1_000_000L
        val store = LyricsDiskStore(
            dirProvider = { tempFolder.root },
            clockMs = { now },
            maxAgeMs = 10_000L,
        )
        val original = Lyrics(
            lines = listOf(
                LyricLine(
                    timeMs = 1_200L,
                    text = "Hello world",
                    words = listOf(LyricWord(1_200L, 1_500L, "Hello "), LyricWord(1_500L, 1_900L, "world")),
                    translation = "Bonjour le monde",
                    romanization = "hello",
                    voice = 1,
                    background = "ooh",
                    backgroundWords = listOf(LyricWord(1_600L, 1_800L, "ooh")),
                ),
            ),
            synced = true,
            language = "en",
            provider = "LyricsPlus",
            colors = LyricsColors(1, 2, 3),
            translationLanguage = "fr",
        )

        store.write("track-1", original)
        val loaded = store.read("track-1")
        assertEquals(original, loaded)

        // Advance clock past maxAgeMs -> expired entry is dropped.
        now += 10_001L
        assertNull(store.read("track-1"))
    }

    @Test
    fun `does not persist unsynced lyrics`() {
        val store = LyricsDiskStore(dirProvider = { tempFolder.root })
        val unsynced = Lyrics(lines = listOf(LyricLine(0L, "Plain")), synced = false, provider = "Genius")
        store.write("track-unsynced", unsynced)
        assertNull(store.read("track-unsynced"))
    }
}
