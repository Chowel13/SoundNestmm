/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.Jam
import io.github.thake.soundnest.api.JamAvailability
import io.github.thake.soundnest.api.JamMember
import io.github.thake.soundnest.api.JamSession
import io.github.thake.soundnest.api.Uri
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.service
import io.github.thake.soundnest.spotify.gql.GqlException
import io.github.thake.soundnest.spotify.gql.SpotifyHttp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun idOf(uri: Uri) = uri.substringAfterLast(':')

/** Jam goes through the page's SocialConnectAPI. Free accounts get RESTRICTED from Spotify. */
class SpotifyJam(private val bridge: Bridge, private val http: SpotifyHttp) : Jam {
    private companion object { const val SOCIAL = "https://spclient.wg.spotify.com/social-connect" }
    private val _session = MutableStateFlow<JamSession?>(null)
    override val session: StateFlow<JamSession?> = _session

    override suspend fun availability(): JamAvailability =
        when ((bridge.service("SocialConnectAPI", "getEnabled") as? JsonPrimitive)?.content) {
            "ENABLED", "AVAILABLE" -> JamAvailability.AVAILABLE
            "RESTRICTED", "DISABLED" -> JamAvailability.RESTRICTED
            else -> JamAvailability.UNKNOWN
        }

    private fun parse(s: JsonElement?): JamSession? {
        val id = s.str("session_id") ?: s.str("sessionId") ?: return null
        val members = (s.list("session_members").ifEmpty { s.list("sessionMembers") }).map { m ->
            JamMember(
                userUri = "spotify:user:" + (m.str("username") ?: m.str("id") ?: ""),
                name = m.str("display_name") ?: m.str("displayName") ?: m.str("username") ?: "",
                imageUrl = m.str("image_url") ?: m.str("imageUrl") ?: m.str("large_image_url"),
                // session_owner_id is the member's id (hex), not its username.
                host = m.bool("is_host") ?: m.bool("isHost")
                    ?: ((s.str("session_owner_id") ?: s.str("sessionOwnerId")).let { o -> o != null && (m.str("id") == o || m.str("username") == o) }),
            )
        }
        return JamSession(
            id = id,
            joinToken = s.str("join_session_token") ?: s.str("joinSessionToken"),
            inviteLink = null,
            members = members,
            isHost = s.bool("is_session_owner") ?: s.bool("isSessionOwner") ?: false,
            queueOnly = s.bool("queue_only_mode") ?: s.bool("queueOnlyMode") ?: false,
        )
    }

    /** The session this account is in, read from Spotify (404: none): also a Jam joined in the room, which the page does not know. */
    override suspend fun refresh() {
        val (code, body) = http.send("GET", "$SOCIAL/v2/sessions/current")
        val read = if (code in 200..299) parse(runCatching { Json.parseToJsonElement(body) }.getOrNull()) else if (code == 404) null
            else parse(bridge.service("SocialConnectAPI", "fetchCurrentSession"))
        // How this phone joined is not in the session read again: kept from the join.
        _session.value = read?.copy(listensHere = read.id == listeningIn)
    }

    /** The session this phone joined as a listener (REMOTE), null when it joined to control the host. */
    @Volatile private var listeningIn: String? = null

    override suspend fun start(): JamSession {
        if (availability() == JamAvailability.RESTRICTED) throw UnsupportedOperationException("Jam is restricted on this account")
        // GET social-connect/v2/sessions/current_or_new?activate=true, as the official apps. Its answer is
        // the short form (no members, no owner flag): the session is read again in full.
        val created = parse(bridge.service("SocialConnectAPI", "createSession")) ?: throw GqlException("jam", "no session")
        runCatching { refresh() }
        return _session.value ?: created.copy(isHost = true).also { _session.value = it }
    }

    override suspend fun join(joinToken: String): JamSession {
        val device = localDevice()
        var last = 0 to ""
        for (control in listOf("LISTEN_AND_CONTROL", "CONTROL")) {
            val body = buildJsonObject {
                put("join_token", joinToken); put("join_type", "deeplinking"); put("playback_control", control)
                device?.let { put("local_device_id", it) }
                put("join_attempt_id", java.util.UUID.randomUUID().toString()); put("permission_mode", "FULL")
            }
            last = http.send("POST", "$SOCIAL/v3/sessions/join", body.toString())
            // What Spotify answered each way of joining: the diagnostic says how this phone is in the Jam.
            bridge.logger?.invoke("jam: join as $control (device ${device?.take(6) ?: "none"}) -> HTTP ${last.first} ${io.github.thake.soundnest.spotify.bridge.LogMask.shown(last.second, 300)}")
            if (last.first in 200..299) parse(runCatching { Json.parseToJsonElement(last.second) }.getOrNull())?.let { joined ->
                val listening = control == "LISTEN_AND_CONTROL"
                listeningIn = joined.id.takeIf { listening }
                val s = joined.copy(listensHere = listening)
                _session.value = s
                // Listening, the page is the Jam's player itself: nothing to wait for. Controlling, the
                // first command waits for the page to see the host's device (else it went to itself).
                if (!listening) awaitJamDevice()
                return s
            }
        }
        throw GqlException("jam", "join failed: HTTP ${last.first} ${last.second.take(200)}")
    }

    /** The page's own Connect device id, or null when the page does not say. */
    private suspend fun localDevice(): String? = runCatching {
        ConnectDeviceLabels.fetchDevicesJson(bridge)
            .firstOrNull { it.bool("isLocal") == true }?.let { it.str("id") ?: it.str("connectStateId") }
    }.getOrNull()

    /**
     * Until the page sees the Jam's device as the active one (its commands then go to the host),
     * 6 s at most: a command sent before that went to the page itself and took it out of the Jam.
     */
    private suspend fun awaitJamDevice() {
        val end = bridge.clock() + 6_000
        while (bridge.clock() < end) {
            val devices = runCatching { ConnectDeviceLabels.fetchDevicesJson(bridge) }.getOrNull()
            if (devices?.any { it.bool("isActive") == true && it.bool("isLocal") != true } == true) return
            kotlinx.coroutines.delay(400)
        }
    }

    /** Another account takes the page: the Jam known is that of the account that left. */
    internal fun forgetSession() { _session.value = null; listeningIn = null }

    /** In a Jam this account joined: its songs are Spotify's (the Jam's), never an extension's. */
    val member: Boolean get() = _session.value?.isHost == false

    override suspend fun leave() {
        _session.value?.let { http.send("POST", "$SOCIAL/v3/sessions/${it.id}/leave") }
        _session.value = null
        listeningIn = null
    }

    override suspend fun end() {
        _session.value?.let { http.send("DELETE", "$SOCIAL/v3/sessions/${it.id}") }
        _session.value = null
    }

    override suspend fun inviteLink(): String? {
        // The page shortens a link from the join token and the session's URI (not its id: that gave nothing).
        val token = _session.value?.joinToken ?: return null
        val r = runCatching { bridge.service("SocialConnectAPI", "getShortInviteLink", JsonPrimitive(token), JsonPrimitive("spotify:socialsession:$token")) }.getOrNull()
        return (r as? JsonPrimitive)?.content ?: r.str("shareableUrl") ?: r.str("shareUrl") ?: r.str("url")
            ?: "https://open.spotify.com/socialsession/$token"
    }

    override suspend fun removeMember(userUri: Uri) { bridge.service("SocialConnectAPI", "removeSessionMember", JsonPrimitive(idOf(userUri))); refresh() }
    override suspend fun setParticipantVolumeControl(on: Boolean) { bridge.service("SocialConnectAPI", "setParticipantVolumeControl", JsonPrimitive(on)) }
}
