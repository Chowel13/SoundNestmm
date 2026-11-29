/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.ArtistRef
import io.github.thake.soundnest.api.Canvas
import io.github.thake.soundnest.api.CreditRole
import io.github.thake.soundnest.api.Credits
import io.github.thake.soundnest.api.Lyrics
import io.github.thake.soundnest.api.LyricsLine
import io.github.thake.soundnest.api.LyricsWord
import io.github.thake.soundnest.api.TrackExtras
import io.github.thake.soundnest.api.Uri
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.service
import io.github.thake.soundnest.spotify.gql.Gql
import io.github.thake.soundnest.spotify.gql.GqlException
import io.github.thake.soundnest.spotify.gql.SpotifyHttp
import kotlinx.serialization.json.JsonPrimitive

private fun idOf(uri: Uri) = uri.substringAfterLast(':')

class SpotifyTrackExtras(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : TrackExtras {
    override suspend fun lyrics(trackUri: Uri): Lyrics? {
        val r = http.getJson("https://spclient.wg.spotify.com/color-lyrics/v2/track/${idOf(trackUri)}?format=json&vocalRemoval=false&market=from_token")
            ?: return null
        val l = r.obj("lyrics") ?: return null
        val synced = l.str("syncType") != "UNSYNCED"
        val lines = l.list("lines").map { line ->
            val start = line.long("startTimeMs") ?: 0
            LyricsLine(
                startMs = start,
                endMs = line.long("endTimeMs")?.takeIf { it > 0 },
                text = line.str("words") ?: "",
                words = line.list("syllables").mapNotNull { s -> s.str("words")?.let { LyricsWord(s.long("startTimeMs") ?: start, it) } }.ifEmpty { null },
            )
        }.filter { it.text.isNotBlank() || synced }
        return Lyrics(lines, synced, l.str("language"), l.str("providerDisplayName") ?: l.str("provider"),
            r.int("colors.background"), r.int("colors.text"), r.int("colors.highlightText"))
    }

    override suspend fun canvas(trackUri: Uri): Canvas? {
        val c = gql.query("canvas", vars("trackUri" to trackUri)).obj("data.trackUnion.canvas") ?: return null
        val url = c.str("url") ?: return null
        return Canvas(c.str("uri") ?: "", url, c.str("type") ?: "")
    }

    override suspend fun credits(trackUri: Uri): Credits {
        val contributors = gql.query("queryTrackCreditsGroupedModal", vars("trackUri" to trackUri))
            .list("data.trackUnion.creditsTrait.contributors.items")
        val roles = contributors.groupBy { it.str("role") ?: it.str("roleGroup.name") ?: "" }.map { (role, people) ->
            CreditRole(role, people.map { ArtistRef(it.str("uri") ?: "", it.str("name") ?: "") })
        }
        return Credits(roles)
    }

    override suspend fun radio(seedUri: Uri): Uri? =
        http.getJson("https://spclient.wg.spotify.com/inspiredby-mix/v2/seed_to_playlist/$seedUri?response-format=json")
            ?.list("mediaItems")?.firstOrNull()?.str("uri")

    override suspend fun setExcludedFromTaste(trackUri: Uri, excluded: Boolean) {
        bridge.service("CollectionPlatformAPI", if (excluded) "add" else "remove", JsonPrimitive("ignoreinrecs"), json(listOf(trackUri)))
    }

    override suspend fun isExcludedFromTaste(trackUris: List<Uri>): List<Boolean> = collectionContains("ignoreinrecs", trackUris)

    /** "Don't play this artist" is the `artistban` collection set, written like the taste exclusion. */
    override suspend fun setArtistBanned(artistUri: Uri, banned: Boolean) {
        bridge.service("CollectionPlatformAPI", if (banned) "add" else "remove", JsonPrimitive("artistban"), json(listOf(artistUri)))
    }

    override suspend fun isArtistBanned(artistUris: List<Uri>): List<Boolean> = collectionContains("artistban", artistUris)

    /** Asks the server: the page's own contains() answers from a cache that removals do not clear. */
    private suspend fun collectionContains(set: String, uris: List<Uri>): List<Boolean> {
        if (uris.isEmpty()) return emptyList()
        val username = bridge.service("UserAPI", "getUser").str("username") ?: throw GqlException("collection", "no user")
        val body = json(mapOf("username" to username, "set" to set, "items" to uris.map { mapOf("uri" to it) })).toString()
        val (code, text) = http.send("POST", "https://spclient.wg.spotify.com/collection/v2/contains?market=from_token", body, contentType = "application/json")
        if (code != 200) throw io.github.thake.soundnest.spotify.gql.HttpException(code, text.take(200))
        return Bridge.json.parseToJsonElement(text).list("found").map { (it as? JsonPrimitive)?.content == "true" }
    }
}
