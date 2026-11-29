/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.BrowsePage
import io.github.thake.soundnest.api.Category
import io.github.thake.soundnest.api.Home
import io.github.thake.soundnest.api.HomeFeed
import io.github.thake.soundnest.api.HomeFilter
import io.github.thake.soundnest.api.Page
import io.github.thake.soundnest.api.Shelf
import io.github.thake.soundnest.api.Uri
import io.github.thake.soundnest.api.WhatsNewContent
import io.github.thake.soundnest.api.WhatsNewItem
import io.github.thake.soundnest.spotify.gql.Gql
import kotlinx.serialization.json.JsonElement
import java.util.TimeZone

/** Promotions and ads (HomePromotionShelf, sponsored cards…): never shown as content. */
internal fun isPromotion(typename: String?): Boolean =
    typename != null && Regex("Promotion|Sponsor|Advert|(^|[a-z])Ad([A-Z]|$)").containsMatchIn(typename)

private fun shelf(section: JsonElement): Shelf? {
    if (isPromotion(section.at("data").typename()) || isPromotion(section.typename())) return null
    val items = section.list("sectionItems.items")
        .filterNot { isPromotion(it.at("content").typename()) || isPromotion(it.at("content.data").typename()) }
        .mapNotNull { card(it.at("content")) }
    if (items.isEmpty()) return null
    return Shelf(
        uri = section.str("uri"),
        title = section.str("data.title.transformedLabel") ?: section.str("data.title.text"),
        items = items,
        total = section.int("sectionItems.totalCount") ?: items.size,
    )
}

class SpotifyHome(private val gql: Gql) : Home {
    override suspend fun feed(filter: HomeFilter, itemsPerShelf: Int): HomeFeed = feed(filter.facet, itemsPerShelf)

    override suspend fun feed(facet: String, itemsPerShelf: Int): HomeFeed {
        val home = gql.query("home", vars(
            "timeZone" to TimeZone.getDefault().id, "sp_t" to "", "facet" to facet,
            "sectionItemsLimit" to itemsPerShelf, "homeEndUserIntegration" to "INTEGRATION_WEB_PLAYER",
            "includeEpisodeContentRatingsV2" to true, "includeHomeChapterVideoCards" to false,
        )).entity("data.home", "home")
        val filters = home.list("homeChips").mapNotNull { chip -> HomeFilter.entries.firstOrNull { it.facet == chip.str("id") } }
        return HomeFeed(
            greeting = home.str("greeting.transformedLabel") ?: "",
            filters = listOf(HomeFilter.ALL) + filters,
            shelves = home.list("sectionContainer.sections.items").mapNotNull(::shelf),
            chips = home.list("homeChips").mapNotNull(::homeChip),
        )
    }

    /** {id, label.transformedLabel, subChips[]}, as the Web Player reads it (a chip with no label is not shown there). */
    private fun homeChip(c: JsonElement): io.github.thake.soundnest.api.HomeChip? {
        val id = c.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val label = c.str("label.transformedLabel")?.takeIf { it.isNotBlank() } ?: return null
        return io.github.thake.soundnest.api.HomeChip(id, label, c.list("subChips").mapNotNull(::homeChip))
    }

    override suspend fun categories(): List<Category> =
        gql.query("browseAll", vars(
            "pagePagination" to mapOf("offset" to 0, "limit" to 10),
            "sectionPagination" to mapOf("offset" to 0, "limit" to 99),
            "browseEndUserIntegration" to "INTEGRATION_WEB_PLAYER",
        )).list("data.browseStart.sections.items").flatMap { it.list("sectionItems.items") }.mapNotNull { item ->
            val c = item.obj("content.data.data.cardRepresentation") ?: item.obj("content.data.cardRepresentation") ?: return@mapNotNull null
            val uri = item.str("uri") ?: return@mapNotNull null
            Category(uri, c.str("title.transformedLabel") ?: "", images(c.list("artwork.sources")), c.str("backgroundColor.hex"))
        }

    override suspend fun whatsNew(offset: Int, limit: Int): Page<io.github.thake.soundnest.api.Album> {
        val feed = gql.query("queryWhatsNewFeed", vars("offset" to offset, "limit" to limit, "onlyUnPlayedItems" to false))
            .at("data.whatsNewFeedItems")
        return page(feed, offset) { item ->
            val d = item.at("content.data")
            album(d)?.let { a -> if (a.type == "ALBUM" && d.str("albumType") != null) a.copy(type = d.str("albumType")!!) else a }
        }
    }

    // The Web Player's own page: 50 entries, the pill as `includedContentTypes` (none: both).
    override suspend fun whatsNewFeed(offset: Int, limit: Int, content: WhatsNewContent): Page<WhatsNewItem> {
        val feed = gql.query("queryWhatsNewFeed", vars(
            "offset" to offset, "limit" to limit, "onlyUnPlayedItems" to false,
            "includedContentTypes" to when (content) {
                WhatsNewContent.ALL -> emptyList()
                WhatsNewContent.MUSIC -> listOf("ALBUM")
                WhatsNewContent.PODCASTS -> listOf("EPISODE")
            },
            "includeEpisodeContentRatingsV2" to true,
        )).at("data.whatsNewFeedItems")
        return page(feed, offset, ::whatsNewItem)
    }

    // `$items` is an input object holding the list (a bare list is refused with 400), as the Web
    // Player sends it: {items: {items: [{id, state}]}}.
    override suspend fun markWhatsNewSeen(ids: List<String>) {
        if (ids.isEmpty()) return
        gql.query("SetItemsStateInWhatsNewFeed", vars("items" to mapOf("items" to ids.map { mapOf("id" to it, "state" to "SEEN") })))
    }

    override suspend fun category(uri: Uri): BrowsePage {
        val page = gql.query("browsePage", vars(
            "uri" to uri, "pagePagination" to mapOf("offset" to 0, "limit" to 10),
            "sectionPagination" to mapOf("offset" to 0, "limit" to 20),
            "browseEndUserIntegration" to "INTEGRATION_WEB_PLAYER", "includeEpisodeContentRatingsV2" to true,
        )).entity("data.browse", "browsePage")
        return BrowsePage(uri, page.str("header.title.transformedLabel") ?: "", page.list("sections.items").mapNotNull(::shelf))
    }
}
