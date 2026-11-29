/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.Audiobook
import io.github.thake.soundnest.api.Episode
import io.github.thake.soundnest.api.Page
import io.github.thake.soundnest.api.Podcasts
import io.github.thake.soundnest.api.Show
import io.github.thake.soundnest.api.Uri
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.service
import io.github.thake.soundnest.spotify.gql.Gql
import io.github.thake.soundnest.spotify.gql.GqlException
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

class SpotifyPodcasts(private val gql: Gql, private val bridge: Bridge) : Podcasts {
    private suspend fun showUnion(uri: Uri) = gql.query("queryShowMetadataV2", vars(
        "uri" to uri, "includeContentCapabilityTrait" to true, "includeEpisodeContentRatingsV2" to true,
    )).entity("data.podcastUnionV2", "queryShowMetadataV2")

    override suspend fun show(uri: Uri): Show = show(showUnion(uri)) ?: throw GqlException("queryShowMetadataV2", "bad show")

    override suspend fun episodes(uri: Uri, offset: Int, limit: Int): Page<Episode> {
        val e = gql.query("queryPodcastEpisodes", vars("uri" to uri, "offset" to offset, "limit" to limit, "includeEpisodeContentRatingsV2" to true))
            .entity("data.podcastUnionV2", "queryPodcastEpisodes").at("episodesV2")
        return page(e, offset) { episode(it.at("entity.data")) }
    }

    override suspend fun episode(uri: Uri): Episode =
        episode(gql.query("getEpisodeOrChapter", vars("uri" to uri, "includeEpisodeContentRatingsV2" to true))
            .entity("data.episodeUnionV2", "getEpisodeOrChapter")) ?: throw GqlException("getEpisodeOrChapter", "bad episode")

    override suspend fun audiobook(uri: Uri): Audiobook {
        val d = showUnion(uri)
        return Audiobook(
            uri = d.str("uri") ?: uri,
            name = d.str("name") ?: "",
            authors = d.list("authorsV2").mapNotNull { it.str("name") }.ifEmpty { d.list("authors").mapNotNull { it.str("name") } },
            narrators = d.list("narrators.items").mapNotNull { it.str("name") },
            description = d.str("description"),
            images = images(d.list("coverArt.sources")),
            chapterCount = d.int("chaptersV2.totalCount") ?: d.int("episodesV2.totalCount") ?: 0,
        )
    }

    override suspend fun chapters(uri: Uri, offset: Int, limit: Int): Page<Episode> {
        val d = gql.query("queryBookChapters", vars("uri" to uri, "offset" to offset, "limit" to limit))
            .entity("data.podcastUnionV2", "queryBookChapters")
        val list = d.at("chaptersV2") ?: d.at("episodesV2")
        return page(list, offset) { episode(it.at("entity.data") ?: it.at("data")) }
    }

    /** "Your Episodes" is the `listenlater` collection set; details are loaded in parallel. */
    override suspend fun savedEpisodes(offset: Int, limit: Int): Page<Episode> {
        // The page's own get() throws on an empty set: that means no saved episodes.
        val raw = runCatching { bridge.service("CollectionPlatformAPI", "get", JsonPrimitive("listenlater")) }.getOrNull()
        val saved = (raw as? JsonArray).orEmpty()
            .sortedByDescending { it.long("addTime") ?: 0 }
            .mapNotNull { it.str("uri") }
        val slice = saved.drop(offset).take(limit)
        val items = kotlinx.coroutines.coroutineScope {
            slice.map { uri -> async { runCatching { episode(uri) }.getOrNull() } }.map { it.await() }
        }.filterNotNull()
        return Page(items, offset, saved.size, (offset + slice.size).takeIf { it < saved.size })
    }

    /** Saves or unsaves an episode in the `listenlater` set that [savedEpisodes] reads. */
    override suspend fun setEpisodeSaved(uri: Uri, saved: Boolean) {
        bridge.service("CollectionPlatformAPI", if (saved) "add" else "remove", JsonPrimitive("listenlater"), json(listOf(uri)))
    }
}
