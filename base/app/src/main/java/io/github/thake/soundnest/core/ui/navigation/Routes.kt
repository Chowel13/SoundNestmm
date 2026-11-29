package io.github.thake.soundnest.core.ui.navigation

import androidx.annotation.DrawableRes
import io.github.thake.soundnest.R

sealed class Routes(
    val label: String,
    val route: String,
) {
    /**
     * Navigation destinations shown in the bottom bar / navigation rail.
     * Segregated from non-tab [Routes] so non-tab routes never carry dummy `0` resource IDs (ISP/LSP).
     */
    sealed class TabRoute(
        @DrawableRes val icon: Int,
        label: String,
        route: String,
        @androidx.annotation.StringRes val labelRes: Int,
    ) : Routes(label = label, route = route)

    object Home : TabRoute(icon = R.drawable.ic_home_filled, label = "Home", route = "home", labelRes = R.string.navigationbar_musicappitems_home_title)
    object Search : TabRoute(icon = R.drawable.ic_search_big, label = "Search", route = "search", labelRes = R.string.navigationbar_musicappitems_search_title)
    object Library : TabRoute(icon = R.drawable.ic_library_big, label = "Library", route = "library", labelRes = R.string.navigationbar_musicappitems_yourlibrary_title)
    object Album : Routes("Album", "album")
    object Player : Routes("Player", "player")
    object Artist : Routes("Artist", "artist")
    object ArtistReleases : Routes("ArtistReleases", "artistreleases")
    object Playlist : Routes("Playlist", "playlist")
    object Show : Routes("Show", "show")
    object Episode : Routes("Episode", "episode")
    object Queue : Routes("Queue", "queue")
    object Liked : Routes("Liked", "liked")
    object LocalFiles : Routes("LocalFiles", "localfiles")
    /** Live Radio (radio/ module): search radio-browser.info, favorites, playback. */
    object LiveRadio : Routes("LiveRadio", "liveradio")
    object HiddenSongs : Routes("HiddenSongs", "hiddensongs")
    object Equalizer : Routes("Equalizer", "equalizer")
    object Folder : Routes("Folder", "folder")
    object LocalPlaylist : Routes("LocalPlaylist", "localplaylist")
    object Category : Routes("Category", "category")
    object NewReleases : Routes("NewReleases", "newreleases")
    object Episodes : Routes("Episodes", "episodes")
    object NewEpisodes : Routes("NewEpisodes", "newepisodes")
    object Recap : Routes("Recap", "recap")
    object Recent : Routes("Recent", "recent")
    /** The "What's New" feed behind the bell on Home. */
    object WhatsNew : Routes("WhatsNew", "whatsnew")
    object Settings : Routes("Settings", "settings")
    object ParentSettings : Routes("ParentSettings", "parentsettings")
    object ParentHub : Routes("ParentHub", "parenthub")
    object About : Routes("About", "about")
    object Accounts : Routes("Accounts", "accounts")
}

/** Builds a Browse-category route carrying the search genre and a display title. */
fun categoryRoute(genre: String, title: String): String =
    "${Routes.Category.route}/${android.net.Uri.encode(genre)}?title=${android.net.Uri.encode(title)}"

/** An artist's liked songs, their own page (see Api.getLikedByArtistPage). */
const val LIKED_BY_ARTIST_ROUTE = "liked_by_artist"
fun likedByArtistRoute(artistId: String, artistName: String): String =
    "$LIKED_BY_ARTIST_ROUTE/${android.net.Uri.encode("$artistId|$artistName")}"

/** Builds a playlist route carrying the Spotify playlist id (and a display name). */
fun playlistRoute(id: String, name: String = ""): String =
    "${Routes.Playlist.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A Spotify library folder, by its full uri (and name for the header). */
fun folderRoute(uri: String, name: String): String =
    "${Routes.Folder.route}/${android.net.Uri.encode(uri)}?name=${android.net.Uri.encode(name)}"

/** A playlist kept on this phone (LocalPlaylists id). */
fun localPlaylistRoute(id: String): String = "${Routes.LocalPlaylist.route}/${android.net.Uri.encode(id)}"

/** Builds a podcast-show route carrying the Spotify show id (and a display name). */
fun showRoute(id: String, name: String = ""): String =
    "${Routes.Show.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/** A podcast episode (or a book chapter), by raw Spotify id. */
fun episodeRoute(id: String, name: String = ""): String =
    "${Routes.Episode.route}/${android.net.Uri.encode(id)}?name=${android.net.Uri.encode(name)}"

/**
 * Builds an artist route. When the exact Spotify artist id is known it is
 * carried along so the artist page opens the exact artist instead of
 * re-resolving the name via a fuzzy search ("RAM" must not open "Rammstein").
 */
fun artistRoute(name: String, id: String = ""): String {
    val base = "${Routes.Artist.route}/${android.net.Uri.encode(name)}"
    return if (id.isBlank()) base
    else "$base?id=${android.net.Uri.encode(id)}"
}

/**
 * Builds an album route, optionally carrying the artist so same-named albums by
 * different artists resolve to the right one. The artist value is URL-encoded.
 */
fun albumRoute(name: String, artist: String = "", id: String = ""): String =
    "${Routes.Album.route}/${android.net.Uri.encode(name.ifBlank { "album" })}" +
        "?artist=${android.net.Uri.encode(artist)}&id=${android.net.Uri.encode(id)}"

/**
 * Opens a page from outside the page's own UI (a shared link): a second link to the page already
 * on top reuses it instead of stacking a duplicate.
 */
fun androidx.navigation.NavController.navigateSingleTop(route: String) =
    navigate(route) { launchSingleTop = true }
