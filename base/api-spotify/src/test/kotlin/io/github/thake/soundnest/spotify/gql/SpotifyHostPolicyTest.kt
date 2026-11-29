/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify.gql

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SpotifyHostPolicyTest {

    @Test
    fun `requireAccountUrl allows https spotify hosts and rejects others`() {
        assertEquals("spclient.wg.spotify.com", SpotifyHostPolicy.requireAccountUrl("https://spclient.wg.spotify.com/test").host)
        assertEquals("spotify.com", SpotifyHostPolicy.requireAccountUrl("https://spotify.com/").host)
        assertThrows(IllegalArgumentException::class.java) {
            SpotifyHostPolicy.requireAccountUrl("http://spclient.wg.spotify.com/test")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpotifyHostPolicy.requireAccountUrl("https://evil-spotify.com/test")
        }
    }

    @Test
    fun `rawTarget classifies account vs public cdn vs untrusted`() {
        assertEquals(SpotifyHttp.RawTarget.ACCOUNT, SpotifyHostPolicy.rawTarget("https", "api-partner.spotify.com"))
        assertEquals(SpotifyHttp.RawTarget.PUBLIC, SpotifyHostPolicy.rawTarget("https", "i.scdn.spotifycdn.com"))
        assertNull(SpotifyHostPolicy.rawTarget("http", "api-partner.spotify.com"))
        assertNull(SpotifyHostPolicy.rawTarget("https", "example.com"))
    }

    @Test
    fun `filterRawHeaders strips credentials and transport headers case-insensitively`() {
        val filtered = SpotifyHostPolicy.filterRawHeaders(
            mapOf(
                "Authorization" to "Bearer evil",
                "Client-Token" to "spoof",
                "Cookie" to "a=b",
                "X-Custom" to "ok",
                "Content-Type" to "application/json",
            ),
        )
        assertEquals(mapOf("X-Custom" to "ok", "Content-Type" to "application/json"), filtered)
    }
}
