/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.parental.filter

import io.github.thake.soundnest.core.catalog.Api
import io.github.thake.soundnest.core.model.HomeItem
import io.github.thake.soundnest.core.model.LibraryEntry
import io.github.thake.soundnest.core.model.SearchResults
import io.github.thake.soundnest.core.model.SongsModel
import io.github.thake.soundnest.feature.parental.settings.ParentalPolicy
import io.github.thake.soundnest.feature.parental.settings.ParentalPolicyStore
import io.github.thake.soundnest.feature.parental.ui.ParentBlockTarget
import io.github.thake.soundnest.feature.parental.ui.ParentRuleKind
import io.github.thake.soundnest.feature.radio.settings.RadioSettings
import io.github.thake.soundnest.feature.recap.settings.RecentItem
import io.github.thake.soundnest.feature.recap.settings.toSong

/**
 * Pure domain logic for parental quick-block/pick target resolution, policy queries,
 * and UI collection re-filtering.
 *
 * Extracted from `ParentQuickBlockUi.kt` (SRP/DIP) so domain rules are decoupled from
 * Compose UI and Android `Toast`/`Context` and can be unit-tested on the JVM.
 */
object ParentalRuleActions {

    fun kindNoun(kind: ParentRuleKind): String = when (kind) {
        ParentRuleKind.TRACK -> "Song"
        ParentRuleKind.EPISODE -> "Episode"
        ParentRuleKind.ARTIST -> "Artist"
        ParentRuleKind.PLAYLIST -> "Playlist"
        ParentRuleKind.ALBUM -> "Album"
        ParentRuleKind.SHOW -> "Podcast Show"
    }

    fun isBlocked(target: ParentBlockTarget, policy: ParentalPolicy): Boolean {
        val norm = target.normalizedId
        if (norm.isEmpty()) return false
        return when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE -> norm in policy.blockedTrackIds
            ParentRuleKind.ARTIST -> norm in policy.blockedArtistIds
            ParentRuleKind.PLAYLIST -> norm in policy.blockedPlaylistIds
            ParentRuleKind.ALBUM -> norm in policy.blockedAlbumIds
            ParentRuleKind.SHOW -> norm in policy.spokenWord.podcasts.blockedShowIds
        }
    }

    fun isPicked(target: ParentBlockTarget, policy: ParentalPolicy): Boolean {
        val norm = target.normalizedId
        if (norm.isEmpty()) return false
        return when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE -> norm in policy.allowedTrackIds
            ParentRuleKind.ARTIST -> norm in policy.allowedArtistIds
            ParentRuleKind.PLAYLIST -> norm in policy.allowedPlaylistIds
            ParentRuleKind.ALBUM -> norm in policy.allowedAlbumIds
            ParentRuleKind.SHOW -> norm in policy.spokenWord.podcasts.allowedShowIds
        }
    }

    fun artistTargetsForSong(song: SongsModel): List<ParentBlockTarget> {
        val rawIds = song.artistIds.map(ParentalPolicyStore::normalizeSpotifyId).filter { it.isNotEmpty() }.distinct()
        if (rawIds.isEmpty()) return emptyList()
        val splitNames = song.singer.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        return rawIds.mapIndexed { idx, id ->
            val name = when {
                rawIds.size == 1 && song.singer.isNotBlank() -> song.singer.trim()
                splitNames.size == rawIds.size -> splitNames[idx]
                idx < splitNames.size -> splitNames[idx]
                else -> ""
            }
            ParentBlockTarget(
                kind = ParentRuleKind.ARTIST,
                id = id,
                title = name,
                subtitle = "Artist",
                coverUri = song.coverUri,
            )
        }
    }

    fun targetsForSong(song: SongsModel): List<ParentBlockTarget> {
        val out = ArrayList<ParentBlockTarget>(4)
        if (song.isEpisode || song.showId.isNotBlank()) {
            val epId = song.url.removePrefix("episode:").substringBefore('|').trim().ifBlank { song.spotifyTrackId }
            val normEp = ParentalPolicyStore.normalizeSpotifyId(epId)
            if (normEp.isNotEmpty()) {
                out += ParentBlockTarget(
                    kind = ParentRuleKind.EPISODE,
                    id = normEp,
                    title = song.title,
                    subtitle = song.album.ifBlank { song.singer },
                    coverUri = song.coverUri,
                )
            }
            val normShow = ParentalPolicyStore.normalizeSpotifyId(song.showId.removePrefix(Api.SHOW_PREFIX))
            if (normShow.isNotEmpty()) {
                out += ParentBlockTarget(
                    kind = ParentRuleKind.SHOW,
                    id = normShow,
                    title = song.album.ifBlank { song.singer },
                    subtitle = song.singer,
                    coverUri = song.coverUri,
                )
            }
            return out
        }
        val normTrack = ParentalPolicyStore.normalizeSpotifyId(song.spotifyTrackId)
        if (normTrack.isNotEmpty()) {
            out += ParentBlockTarget(
                kind = ParentRuleKind.TRACK,
                id = normTrack,
                title = song.title,
                subtitle = song.singer,
                coverUri = song.coverUri,
            )
        }
        out += artistTargetsForSong(song)
        val normAlbum = ParentalPolicyStore.normalizeSpotifyId(song.albumId)
        if (normAlbum.isNotEmpty()) {
            out += ParentBlockTarget(
                kind = ParentRuleKind.ALBUM,
                id = normAlbum,
                title = song.album,
                subtitle = song.singer,
                coverUri = song.coverUri,
            )
        }
        return out
    }

    fun targetForHomeItem(item: HomeItem): ParentBlockTarget? = when (item) {
        is HomeItem.Playlist -> {
            val norm = ParentalPolicyStore.normalizeSpotifyId(item.id)
            if (norm.isEmpty() || norm == Api.HomeCache.LIKED_SONGS_ID || norm == Api.HomeCache.LOCAL_FILES_ID || norm == Api.HomeCache.EPISODES_ID) null
            else ParentBlockTarget(ParentRuleKind.PLAYLIST, norm, item.name, item.subtitle, item.imageUrl)
        }
        is HomeItem.Album -> {
            val norm = ParentalPolicyStore.normalizeSpotifyId(item.id)
            if (norm.isEmpty()) null
            else ParentBlockTarget(ParentRuleKind.ALBUM, norm, item.name, item.artists.ifBlank { item.subtitle }, item.imageUrl)
        }
        is HomeItem.Artist -> {
            val norm = ParentalPolicyStore.normalizeSpotifyId(item.id)
            if (norm.isEmpty()) null
            else ParentBlockTarget(ParentRuleKind.ARTIST, norm, item.name, "Artist", item.imageUrl)
        }
        is HomeItem.Show -> {
            val norm = ParentalPolicyStore.normalizeSpotifyId(item.id)
            if (norm.isEmpty()) null
            else ParentBlockTarget(
                kind = if (item.isEpisode) ParentRuleKind.EPISODE else ParentRuleKind.SHOW,
                id = norm,
                title = item.name,
                subtitle = item.subtitle,
                coverUri = item.imageUrl,
            )
        }
    }

    fun targetForLibraryEntry(entry: LibraryEntry): ParentBlockTarget? {
        if (entry.isFolder) return null
        val uri = entry.uri
        return when {
            uri.startsWith("spotify:playlist:") -> {
                val id = ParentalPolicyStore.normalizeSpotifyId(uri)
                if (id.isEmpty() || id == Api.HomeCache.LIKED_SONGS_ID) null
                else ParentBlockTarget(ParentRuleKind.PLAYLIST, id, entry.name, entry.subtitle, entry.coverUri)
            }
            uri.startsWith("spotify:album:") -> {
                val id = ParentalPolicyStore.normalizeSpotifyId(uri)
                if (id.isEmpty()) null
                else ParentBlockTarget(ParentRuleKind.ALBUM, id, entry.name, entry.subtitle, entry.coverUri)
            }
            uri.startsWith("spotify:artist:") -> {
                val id = ParentalPolicyStore.normalizeSpotifyId(uri)
                if (id.isEmpty()) null
                else ParentBlockTarget(ParentRuleKind.ARTIST, id, entry.name, "Artist", entry.coverUri)
            }
            uri.startsWith("spotify:show:") || entry.spotifyId.startsWith(Api.SHOW_PREFIX) -> {
                val id = ParentalPolicyStore.normalizeSpotifyId(entry.spotifyId.removePrefix(Api.SHOW_PREFIX))
                if (id.isEmpty()) null
                else ParentBlockTarget(ParentRuleKind.SHOW, id, entry.name, entry.subtitle, entry.coverUri)
            }
            else -> null
        }
    }

    fun filterSearchResults(results: SearchResults, policy: ParentalPolicy): SearchResults = results.copy(
        songs = results.songs.filter { ParentalFilterEngine.isTrackAllowed(it, policy) },
        artists = results.artists.filter { ParentalFilterEngine.isArtistAllowed(it, policy) },
        albums = results.albums.filter { ParentalFilterEngine.isAlbumAllowed(it, policy) },
        playlists = results.playlists.filter {
            ParentalFilterEngine.isPlaylistAllowed(it.spotifyId, it.name, it.subtitle, policy = policy)
        },
        shows = results.shows.filter { ParentalFilterEngine.isShowAllowed(it, policy) },
        episodes = results.episodes.filter { ParentalFilterEngine.isTrackAllowed(it, policy) },
    )

    fun isLibraryEntryAllowed(entry: LibraryEntry, policy: ParentalPolicy): Boolean {
        val sid = entry.spotifyId
        if (sid == Api.HomeCache.LOCAL_FILES_ID) return policy.localFiles.enabled
        if (sid == RadioSettings.LIBRARY_ENTRY_ID || sid.startsWith("local-playlist:")) return true
        if (entry.uri.startsWith("spotify:artist:")) {
            return ParentalFilterEngine.isArtistAllowed(sid, entry.name, policy = policy)
        }
        return ParentalFilterEngine.filterLibraryEntry(entry, policy) != null
    }

    fun isRecentItemAllowed(item: RecentItem, policy: ParentalPolicy): Boolean = when (item.type) {
        "song" -> {
            val song = item.toSong() ?: return false
            ParentalFilterEngine.isTrackAllowed(song, policy)
        }
        "artist" -> ParentalFilterEngine.isArtistAllowed(item.key, item.name, policy = policy)
        "album" -> ParentalFilterEngine.isAlbumAllowed(item.key, item.name, item.singer, policy = policy)
        "playlist" -> ParentalFilterEngine.isPlaylistAllowed(item.key, item.name, item.singer, policy = policy)
        "show" -> ParentalFilterEngine.isShowAllowed(item.key, item.name, item.singer, policy = policy)
        else -> true
    }
}
