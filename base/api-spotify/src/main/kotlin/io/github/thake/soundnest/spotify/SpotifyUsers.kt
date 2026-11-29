/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.Account
import io.github.thake.soundnest.api.FriendActivity
import io.github.thake.soundnest.api.HistoryEntry
import io.github.thake.soundnest.api.Image
import io.github.thake.soundnest.api.MediaKind
import io.github.thake.soundnest.api.TimeRange
import io.github.thake.soundnest.api.TopContent
import io.github.thake.soundnest.api.Uri
import io.github.thake.soundnest.api.UserProfile
import io.github.thake.soundnest.api.UserRef
import io.github.thake.soundnest.api.Users
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.service
import io.github.thake.soundnest.spotify.gql.Gql
import io.github.thake.soundnest.spotify.gql.GqlException
import io.github.thake.soundnest.spotify.gql.SpotifyHttp
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder

private fun idOf(uri: Uri) = uri.substringAfterLast(':')

class SpotifyUsers(private val gql: Gql, private val bridge: Bridge, private val http: SpotifyHttp) : Users {
    internal companion object {
        val BUDDYLIST_HOSTS = listOf("guc-spclient.spotify.com", "spclient.wg.spotify.com")
        const val LISTENING_FEED_URL = "https://spclient.wg.spotify.com/listening-activity/v1/feed"

        /** `/{me}/is-blocking/{user}` on the social graph; both ids are the usernames, never the uris. */
        fun blockUrl(username: String, userUri: Uri): String {
            require(username.isNotEmpty()) { "no username" }
            val me = URLEncoder.encode(username, "UTF-8").replace("+", "%20")
            val target = URLEncoder.encode(idOf(userUri), "UTF-8").replace("+", "%20")
            return "https://spclient.wg.spotify.com/socialgraph/v4/$me/is-blocking/$target"
        }

        /** The protobuf `containsResult` (field 1, varint) of the GET, read from the body text: `08 01` is true, an empty body false. */
        fun blockedAnswer(body: String): Boolean = body.length >= 2 && body[0] == '\u0008' && body[1] == '\u0001'
    }

    override suspend fun me(): Account {
        val p = gql.query("profileAttributes", vars()).at("data.me.profile")
        val a = gql.query("accountAttributes", vars()).at("data.me.account")
        return Account(
            uri = p.str("uri") ?: "",
            username = p.str("username") ?: "",
            name = p.str("name") ?: p.str("username") ?: "",
            images = images(p.list("avatar.sources")),
            premium = a.str("product")?.equals("FREE", ignoreCase = true) == false,
            country = a.str("country"),
        )
    }

    override suspend fun profile(userUri: Uri): UserProfile {
        val id = URLEncoder.encode(idOf(userUri), "UTF-8")
        val p = http.getJson("https://spclient.wg.spotify.com/user-profile-view/v3/profile/$id?playlist_limit=50&artist_limit=10&episode_limit=10&market=from_token")
            ?: throw GqlException("user-profile-view", "not found")
        return UserProfile(
            uri = p.str("uri") ?: userUri,
            name = p.str("name") ?: idOf(userUri),
            images = listOfNotNull(p.str("image_url")?.let { Image(it) }),
            followers = p.int("followers_count"),
            following = p.int("following_count"),
            publicPlaylists = p.list("public_playlists").mapNotNull { pl ->
                val uri = pl.str("uri") ?: return@mapNotNull null
                io.github.thake.soundnest.api.Playlist(uri, pl.str("name") ?: "", null, pl.str("owner_name"),
                    listOfNotNull(pl.str("image_url")?.let { Image(it) }), 0)
            },
        )
    }

    override suspend fun followers(userUri: Uri): List<UserRef> = profileList(userUri, "followers")
    override suspend fun following(userUri: Uri): List<UserRef> = profileList(userUri, "following")

    private suspend fun profileList(userUri: Uri, kind: String): List<UserRef> {
        val id = URLEncoder.encode(idOf(userUri), "UTF-8")
        val r = http.getJson("https://spclient.wg.spotify.com/user-profile-view/v3/profile/$id/$kind?market=from_token") ?: return emptyList()
        return r.list("profiles").mapNotNull { f ->
            val uri = f.str("uri") ?: return@mapNotNull null
            UserRef(uri, f.str("name") ?: idOf(uri), f.str("image_url"))
        }.distinctBy { it.uri }
    }

    override suspend fun top(range: TimeRange, limit: Int): TopContent {
        val input = mapOf("offset" to 0, "limit" to limit, "sortBy" to "AFFINITY", "timeRange" to range.gqlName)
        return topContent(gql.query("userTopContent", vars(
            "includeTopArtists" to true, "topArtistsInput" to input, "includeTopTracks" to true, "topTracksInput" to input,
        )).at("data.me.profile"))
    }

    override suspend fun follow(userUris: List<Uri>) { gql.query("followUsers", vars("usernames" to userUris.map(::idOf))) }
    override suspend fun unfollow(userUris: List<Uri>) { gql.query("unfollowUsers", vars("usernames" to userUris.map(::idOf))) }

    override suspend fun isFollowing(userUris: List<Uri>): List<Boolean> {
        val r = gql.query("isFollowingUsers", vars("uris" to userUris))
        val list = r.list("data.users")
        return userUris.map { u -> list.firstOrNull { it.str("uri") == u }?.bool("following") ?: false }
    }

    // The Web Player's "Block" in a profile's menu is a plain spclient call on the social graph, with
    // the account's own username in the path; its answer to the GET is a protobuf `{ bool contains = 1 }`.
    override suspend fun isBlocked(userUri: Uri): Boolean {
        val (code, text) = http.send("GET", blockUrl(ownUsername(), userUri), accept = "application/x-protobuf")
        return when (code) {
            200 -> blockedAnswer(text)
            204, 404 -> false
            else -> throw io.github.thake.soundnest.spotify.gql.HttpException(code, text.take(200))
        }
    }

    @Volatile private var username: String? = null
    private suspend fun ownUsername(): String = username ?: me().username.also { username = it }

    /** Another page load may be another account: the next [ownUsername] asks again. */
    internal fun forgetUsername() { username = null }

    override suspend fun blockUser(userUri: Uri) = writeBlock("POST", userUri)
    override suspend fun unblockUser(userUri: Uri) = writeBlock("DELETE", userUri)

    private suspend fun writeBlock(method: String, userUri: Uri) {
        val (code, text) = http.send(method, blockUrl(ownUsername(), userUri))
        if (code !in 200..299) throw io.github.thake.soundnest.spotify.gql.HttpException(code, text.take(200))
    }

    /**
     * The desktop client's buddylist first (below). Only when it is empty or unanswered, the mobile
     * client's feed, which the page's token reads too: the buddylist came back empty for accounts
     * whose friends show in the phone app. A buddylist that answers costs no more than before.
     */
    override suspend fun friendActivity(): List<FriendActivity> {
        var failure: Exception? = null
        try {
            buddyListActivity().let { if (it.isNotEmpty()) return it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
        val feed = try {
            listeningFeedActivity()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure?.addSuppressed(e)
            null
        }
        // An empty buddylist stays an empty list when the feed does not answer.
        return feed ?: failure?.let { throw it } ?: emptyList()
    }

    /**
     * The mobile client's feed (`listening-activity/v1/feed`, protobuf), or null when it does not
     * answer 200. It sends uris only, so names, covers and avatars are looked up in two calls.
     */
    private suspend fun listeningFeedActivity(): List<FriendActivity>? {
        val (code, body) = http.sendProto("POST", LISTENING_FEED_URL, proto { varint(1, 1) })
        if (code != 200) return null
        val feed = listeningFeed(body)
        if (feed.isEmpty()) return emptyList()
        val (entities, avatars) = kotlinx.coroutines.coroutineScope {
            val names = async { lookupEntities(gql, feed.flatMap { listOfNotNull(it.userUri, it.itemUri, it.contextUri) }) }
            // Avatars are a nicety: the rows show without them.
            val pictures = async {
                try {
                    lookupAvatars(gql, feed.map { it.userUri })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyMap()
                }
            }
            names.await() to pictures.await()
        }
        return feedActivity(feed, entities, avatars)
    }

    /**
     * The Web Player's own friend feed is a stub (its BuddyFeedAPI says `isSupported: false`), so
     * this reads the endpoint the desktop client's feed uses, with the page's token: guc-spclient
     * first (the desktop's host), then the generic spclient host.
     */
    private suspend fun buddyListActivity(): List<FriendActivity> {
        var last: Exception? = null
        for (host in BUDDYLIST_HOSTS) {
            try {
                return buddyList(http.getJson("https://$host/presence-view/v1/buddylist"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("friend activity unavailable")
    }

    override suspend fun history(): List<HistoryEntry> =
        (bridge.service("RecentlyPlayedAPI", "getContexts") as? JsonArray).orEmpty().mapNotNull { c ->
            val uri = c.str("uri") ?: return@mapNotNull null
            HistoryEntry(uri, MediaKind.of(uri), c.str("name") ?: "",
                c.list("images").mapNotNull { i -> i.str("url")?.let { Image(it, i.int("width"), i.int("height")) } },
                c.long("timestampMs"))
        }

    override suspend fun setPrivateSession(on: Boolean) {
        val supported = bridge.service("PrivateSessionAPI", "getCapabilities").bool("isSupported") ?: false
        if (!supported) throw UnsupportedOperationException("private session is not available in the Web Player")
        bridge.service("PrivateSessionAPI", "setPrivateSession", JsonPrimitive(on))
    }
}
