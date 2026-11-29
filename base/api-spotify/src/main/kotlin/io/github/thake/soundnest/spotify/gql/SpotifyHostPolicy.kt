/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify.gql

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Host allowlisting, HTTPS enforcement, and caller-header sanitization for [SpotifyHttp].
 *
 * Extracted from [SpotifyHttp] (SRP) so security policy is defined once and tested directly.
 */
object SpotifyHostPolicy {
    val RAW_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")

    /** Credentials and transport headers never accepted from raw callers. */
    val RAW_DROPPED = setOf(
        "authorization",
        "client-token",
        "cookie",
        "host",
        "content-length",
        "connection",
        "transfer-encoding",
        "x-requested-with",
        "origin",
        "referer",
        "app-platform",
        "spotify-app-version",
    )

    /** Ensures [url] uses HTTPS on `spotify.com` or `*.spotify.com`, returning the parsed [HttpUrl]. */
    fun requireAccountUrl(url: String): HttpUrl {
        val parsed = url.toHttpUrl()
        require(parsed.scheme == "https") { "HTTPS required: ${parsed.scheme}" }
        val host = parsed.host
        require(host == "spotify.com" || host.endsWith(".spotify.com")) { "not a Spotify host: $host" }
        return parsed
    }

    /** [SpotifyHttp.RawTarget] for https on `spotify.com` / `*.spotify.com` / `spotifycdn.com` / `*.spotifycdn.com`; null otherwise. */
    fun rawTarget(scheme: String, host: String): SpotifyHttp.RawTarget? {
        if (scheme != "https") return null
        val h = host.lowercase()
        return when {
            h == "spotify.com" || h.endsWith(".spotify.com") -> SpotifyHttp.RawTarget.ACCOUNT
            h == "spotifycdn.com" || h.endsWith(".spotifycdn.com") -> SpotifyHttp.RawTarget.PUBLIC
            else -> null
        }
    }

    /** Filters out security-sensitive headers that only the transport may set. */
    fun filterRawHeaders(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { it.lowercase() !in RAW_DROPPED }
}
