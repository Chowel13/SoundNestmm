/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.api.Device
import io.github.thake.soundnest.api.Devices
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.service
import io.github.thake.soundnest.spotify.gql.SpotifyHttp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal object ConnectDeviceLabels {
    suspend fun fetchDevicesJson(bridge: Bridge): JsonArray =
        (runCatching { bridge.call("connect.devices") }.getOrNull() as? JsonArray)
            ?: (bridge.service("ConnectDevicesAPI", "getDevices") as? JsonArray)
            ?: JsonArray(emptyList())

    fun resolveName(d: JsonElement, type: String): String {
        val obj = d as? kotlinx.serialization.json.JsonObject ?: return io.github.thake.soundnest.engine.Cluster.humanDeviceType(type)
        for (key in listOf("name", "displayName", "display_name")) {
            obj.str(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        extractAliases(obj).firstOrNull()?.let { return it }
        val brand = (obj.str("brandDisplayName") ?: obj.str("brand_display_name") ?: obj.str("brand"))?.trim().orEmpty()
        val model = (obj.str("modelDisplayName") ?: obj.str("model_display_name") ?: obj.str("model"))?.trim().orEmpty()
        io.github.thake.soundnest.engine.Cluster.combineBrandModel(brand, model)?.let { return it }
        return io.github.thake.soundnest.engine.Cluster.humanDeviceType(type)
    }

    fun extractAliases(obj: kotlinx.serialization.json.JsonObject): List<String> {
        val raw = obj["aliases"] ?: obj["deviceAliases"] ?: obj["device_aliases"] ?: return emptyList()
        val items: Iterable<JsonElement> = when (raw) {
            is JsonArray -> raw
            is kotlinx.serialization.json.JsonObject -> raw.values
            else -> emptyList()
        }
        return items.mapNotNull { entry ->
            when (entry) {
                is JsonPrimitive -> entry.content.takeIf { entry.isString }?.trim()?.takeIf { it.isNotEmpty() }
                is kotlinx.serialization.json.JsonObject -> (entry.str("name") ?: entry.str("displayName") ?: entry.str("display_name"))
                    ?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }.distinct()
    }
}

class SpotifyDevices(
    private val bridge: Bridge,
    private val http: SpotifyHttp? = null,
    private val sender: (suspend (method: String, url: String, body: String?) -> Pair<Int, String>)? = null,
) : Devices {
    /** A device id that is this app too (the native engine's, see [AccountAudio.deviceId]); null: none. */
    @Volatile var ownDeviceId: () -> String? = { null }
    /** All device ids owned by this app (active native engine + any pending-cleanup orphan ids). */
    @Volatile var ownDeviceIds: () -> Set<String> = { ownDeviceId()?.let(::setOf).orEmpty() }
    @Volatile var audio: AccountAudioConnect? = null
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    override val devices: StateFlow<List<Device>> = _devices

    override suspend fun refresh() {
        val ownIds = buildSet {
            ownDeviceId()?.takeIf { it.isNotBlank() }?.let(::add)
            ownDeviceIds().filter { it.isNotBlank() }.forEach(::add)
        }
        val all = ConnectDeviceLabels.fetchDevicesJson(bridge).mapNotNull { d ->
            val id = (d.str("id") ?: d.str("connectStateId") ?: d.str("deviceId"))?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val type = (d.str("type") ?: d.str("deviceType"))?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
            val explicitAlias = (d.str("aliasId") ?: d.str("targetAliasId"))?.trim()?.takeIf { it.isNotEmpty() }
            val parsed = io.github.thake.soundnest.engine.ConnectDeviceId.parse(id, explicitAlias)
            Device(
                id = id,
                name = ConnectDeviceLabels.resolveName(d, type),
                type = type,
                active = d.bool("isActive") ?: false,
                volume = d.double("volume"),
                local = (d.bool("isLocal") ?: false) || id in ownIds,
                aliasId = parsed.aliasId,
            )
        }
        val anyLocalActive = all.any { it.local && it.active }
        var localSeen = false
        _devices.value = all.mapNotNull { dev ->
            if (dev.local) {
                if (localSeen) null else {
                    localSeen = true
                    if (anyLocalActive && !dev.active) dev.copy(active = true) else dev
                }
            } else dev
        }
    }

    override suspend fun transfer(deviceId: String, play: Boolean) {
        transfer(deviceId, play, null)
    }

    override suspend fun transfer(deviceId: String, play: Boolean, aliasId: String?) {
        val targetAlias = aliasId ?: _devices.value.firstOrNull {
            io.github.thake.soundnest.engine.ConnectDeviceId.sameDevice(it.id, deviceId, it.aliasId)
        }?.aliasId
        val a = audio
        val handled = if (a != null && a.holdsPlayback) {
            runCatching { a.transferTo(deviceId, play, targetAlias) }.getOrDefault(false)
        } else false

        if (!handled) {
            val harmonyTarget = io.github.thake.soundnest.engine.ConnectDeviceId.harmonyTargetId(deviceId, targetAlias)
            val args = buildMap<String, Any> {
                put("deviceId", deviceId)
                put("play", play)
                if (targetAlias != null) put("aliasId", targetAlias)
            }
            val result = try {
                bridge.call("connect.transfer", json(args) as kotlinx.serialization.json.JsonObject)
            } catch (e: io.github.thake.soundnest.spotify.bridge.BridgeException) {
                if (e.message?.contains("unknown command", ignoreCase = true) == true) {
                    bridge.service("ConnectTransferAPI", "transferPlayback", JsonPrimitive(harmonyTarget), json(emptyMap<String, Any>()))
                } else {
                    throw e
                }
            }
            if (result.bool("ok") == false) {
                throw IllegalStateException("Spotify Connect transfer rejected for $deviceId")
            }
            if (a != null && a.holdsPlayback) {
                runCatching { a.yieldPlayback() }
            }
        }
        // The transfer is done: a list that cannot be read now is not a failed transfer.
        runCatching { refresh() }
    }

    override suspend fun pullHere() {
        val a = audio
        val handled = if (a != null && a.on) {
            runCatching { a.pullHere(play = true) }.getOrDefault(false)
        } else false

        if (!handled) {
            bridge.service("ConnectTransferAPI", "pullToLocalDevice", json(mapOf<String, Any>()))
        }
        refresh()
    }

    private suspend fun sendHttp(method: String, url: String, body: String): Pair<Int, String>? {
        sender?.let { return it(method, url, body) }
        val h = http ?: return null
        return h.send(method, url, body, contentType = "application/json")
    }

    private suspend fun resolveLocalConnectId(): String? =
        ownDeviceId() ?: _devices.value.firstOrNull { it.local }?.id
            ?: runCatching { refresh(); _devices.value.firstOrNull { it.local }?.id }.getOrNull()

    private fun aliasFieldJson(aliasInt: Int?, aliasRaw: String?): String? = when {
        aliasInt != null -> aliasInt.toString()
        !aliasRaw.isNullOrBlank() -> JsonPrimitive(aliasRaw).toString()
        else -> null
    }

    /**
     * The volume of another device, as the Web Player's own slider sets it while that device plays
     * (connect-state `volume`, 0 to 65535), sent from this app's device. The page's own volume call
     * changed only the page's player: the computer kept its volume (reported on Ko-fi).
     */
    override suspend fun setVolume(deviceId: String, level: Double): Boolean {
        val from = resolveLocalConnectId() ?: return false
        val parsed = io.github.thake.soundnest.engine.ConnectDeviceId.parse(deviceId)
        if (from == parsed.wireDeviceId) return false
        val v = (level.coerceIn(0.0, 1.0) * 65535).toInt()
        suspend fun send(targetId: String, aliasInt: Int?, aliasRaw: String?): Int {
            val aliasVal = aliasFieldJson(aliasInt, aliasRaw)
            val body = if (aliasVal != null) """{"volume":$v,"command_options":{"target_alias_id":$aliasVal}}""" else """{"volume":$v}"""
            return sendHttp("PUT", "https://spclient.wg.spotify.com/connect-state/v1/connect/volume/from/$from/to/$targetId", body)?.first ?: -1
        }
        val code = send(parsed.wireDeviceId, parsed.wireAliasInt, parsed.wireAliasRaw)
        if (code in 200..299) return true
        val alt = parsed.alternateWire ?: return false
        if (code != 404 && code != 410) return false
        return send(alt.first, alt.second, alt.second?.toString()) in 200..299
    }

    override suspend fun pause(deviceId: String): Boolean {
        if (deviceId.isBlank()) return false
        val from = resolveLocalConnectId() ?: return false
        val parsed = io.github.thake.soundnest.engine.ConnectDeviceId.parse(deviceId)
        suspend fun send(targetId: String, aliasInt: Int?, aliasRaw: String?): Int {
            val aliasVal = aliasFieldJson(aliasInt, aliasRaw)
            val body = if (aliasVal != null) """{"command":{"endpoint":"pause"},"target_alias_id":$aliasVal}""" else """{"command":{"endpoint":"pause"}}"""
            return sendHttp("POST", "https://spclient.wg.spotify.com/connect-state/v1/player/command/from/$from/to/$targetId", body)?.first ?: -1
        }
        val code = send(parsed.wireDeviceId, parsed.wireAliasInt, parsed.wireAliasRaw)
        if (code in 200..299) return true
        val alt = parsed.alternateWire ?: return false
        if (code != 404 && code != 410) return false
        return send(alt.first, alt.second, alt.second?.toString()) in 200..299
    }
}
