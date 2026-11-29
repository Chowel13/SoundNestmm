/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.lyrics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsProviderRegistryTest {

    private fun testRegistry() = LyricsProviderRegistry(
        listOf(
            DelegateLyricsProvider(
                id = "spotify",
                displayName = "Spotify",
                supportsWordSync = true,
                isExtraSource = false,
                requiresTrackId = true,
                healthIds = emptyList(),
                labelMatcher = { p, hasColors -> p == "spotify" || hasColors },
                manualFetcher = { null },
            ),
            DelegateLyricsProvider(
                id = "lyricsplus",
                displayName = "LyricsPlus",
                supportsWordSync = true,
                isExtraSource = true,
                labelMatcher = { p, _ -> "lyricsplus" in p },
                manualFetcher = { null },
            ),
            DelegateLyricsProvider(
                id = "lrclib",
                displayName = "LRCLIB",
                supportsWordSync = false,
                isExtraSource = false,
                labelMatcher = { p, _ -> "lrclib" in p },
                manualFetcher = { null },
            ),
            DelegateLyricsProvider(
                id = "genius",
                displayName = "Genius",
                supportsWordSync = false,
                isExtraSource = false,
                requiresGenius = true,
                labelMatcher = { p, _ -> "genius" in p },
                manualFetcher = { null },
            ),
        ),
    )

    @Test
    fun `filters available sources by parental gates and trackId`() {
        val registry = testRegistry()
        val withId = LyricsApi.Track("abc", "Song", "Artist", "Album", 180_000)
        val withoutId = LyricsApi.Track("", "Song", "Artist", "Album", 180_000)

        assertTrue(registry.availableSources(withId, canShowLyrics = false, canUseExtraSources = true, geniusOn = true) { null }.isEmpty())

        val restricted = registry.availableSources(withId, canShowLyrics = true, canUseExtraSources = false, geniusOn = false) { null }
        assertEquals(listOf("spotify", "lrclib"), restricted.map { it.id })

        val noId = registry.availableSources(withoutId, canShowLyrics = true, canUseExtraSources = true, geniusOn = true) { null }
        assertEquals(listOf("lyricsplus", "lrclib", "genius"), noId.map { it.id })
    }

    @Test
    fun `sourceIdOf prefers explicit provider match over Spotify color fallback`() {
        val registry = testRegistry()
        val lyricsPlusWithSpotifyColors = Lyrics(
            lines = listOf(LyricLine(1000, "Hi")),
            synced = true,
            provider = "Apple Music · LyricsPlus",
            colors = LyricsColors(1, 2, 3),
        )
        val spotifyMusixmatch = Lyrics(
            lines = listOf(LyricLine(1000, "Hi")),
            synced = true,
            provider = "Musixmatch",
            colors = LyricsColors(1, 2, 3),
        )

        assertEquals("lyricsplus", registry.sourceIdOf(lyricsPlusWithSpotifyColors))
        assertEquals("spotify", registry.sourceIdOf(spotifyMusixmatch))
        assertFalse(registry.find("spotify")!!.alignToSpotifyWhenManual)
        assertTrue(registry.find("lyricsplus")!!.alignToSpotifyWhenManual)
    }
}
