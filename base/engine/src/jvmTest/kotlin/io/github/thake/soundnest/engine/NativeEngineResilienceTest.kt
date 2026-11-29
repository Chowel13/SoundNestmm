/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.engine

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class NativeEngineResilienceTest {

    @Test
    fun `SpClient retries transient IOException once and succeeds`() = runTest {
        var attempts = 0
        val flakyHttp = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                attempts++
                if (attempts == 1) {
                    throw IOException("Exception in CronetUrlRequest: net::ERR_CONNECTION_CLOSED, Retryable=true")
                }
                return HttpResponse(200, emptyMap(), "ok".encodeToByteArray())
            }
        }
        val sp = SpClient(flakyHttp, FakeTokens(), EngineConfig()) {}

        val response = sp.send("PUT", "https://gew4-spclient.spotify.com/track-playback/v1/devices/d/state", HeaderProfile.PLAYER)

        assertEquals(200, response.status)
        assertEquals(2, attempts, "SpClient should retry transient IOException")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `player event loop catches persistent IOException instead of crashing scope`() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, t -> uncaught += t }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engineScope = CoroutineScope(SupervisorJob() + dispatcher + handler)

        try {
            val baseHttp = FakeHttp()
            var failStatePuts = false
            val switchableHttp = object : Http {
                override suspend fun request(request: HttpRequest): HttpResponse {
                    if (failStatePuts && request.url.endsWith("/state")) {
                        throw IOException("Exception in CronetUrlRequest: net::ERR_CONNECTION_CLOSED")
                    }
                    return baseHttp.request(request)
                }
            }
            val player = FakePlayer()
            val env = FakeEnv()
            val sockets = FakeSockets()
            val rigHelper = Rig(engineScope)
            val engine = NativeEngine(switchableHttp, FakeTokens(), sockets, player, env, EngineConfig(), engineScope)
            engine.start()
            engine.handleDealerFrame(rigHelper.replaceState(2, paused = false, seekTo = 0))

            failStatePuts = true
            // Emit events through player.onEvent (routed into the background playerInputs coroutine!)
            player.onEvent!!(PlayerEvent.Loaded(153_889))
            player.onEvent!!(PlayerEvent.Playing(0))
            env.now += 1_500
            player.onEvent!!(PlayerEvent.Position(1_500))
            advanceTimeBy(1_000)
            runCurrent()

            assertTrue(uncaught.isEmpty(), "Uncaught exception crashed engine scope: $uncaught")
            engine.close()
            runCurrent()
        } finally {
            engineScope.cancel()
        }
    }

    @Test
    fun `streamVerification omits next_playback_id when null instead of emitting JsonNull`() = runTest {
        val rig = Rig(backgroundScope)
        rig.start()
        rig.engine.handleDealerFrame(rig.replaceState(2, paused = false, seekTo = 0))
        rig.engine.handlePlayerEvent(PlayerEvent.Loaded(153_889))
        rig.engine.handlePlayerEvent(PlayerEvent.Playing(0))
        rig.engine.handleDealerFrame(
            """{"type":"message","uri":"hm://track-playback/v1/command","payloads":[{"type":"replace_state","state_machine":null,"state_ref":null}]}""",
        )

        val melodyBody = rig.http.requests.last { "/melody/v1/msg/batch" in it.url }.body!!.decodeToString()
        assertFalse(""""next_playback_id":null""" in melodyBody, "next_playback_id must be omitted when null (Spotify Melody rejects JsonNull with 400): $melodyBody")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `state_clear still stops player clears state and sends state_clear when melody returns HTTP 400`() = runTest {
        val rig = Rig(backgroundScope)
        rig.start()
        rig.engine.handleDealerFrame(rig.replaceState(2, paused = false, seekTo = 0))
        rig.engine.handlePlayerEvent(PlayerEvent.Loaded(153_889))
        rig.engine.handlePlayerEvent(PlayerEvent.Playing(0))

        // Simulate Spotify Melody returning 400 Malformed payload on finalize
        rig.http.failNext("/melody/v1/msg/batch", status = 400, times = 5)

        rig.engine.handleDealerFrame(
            """{"type":"message","uri":"hm://track-playback/v1/command","payloads":[{"type":"replace_state","state_machine":null,"state_ref":null}]}""",
        )

        assertTrue("stop" in rig.player.calls, "player.stop() must still be called when finalize melody fails")
        assertNull(rig.engine.now.value, "now playing state must be cleared on state_clear")
        assertTrue(rig.engine.playsElsewhere.value, "playsElsewhere must become true on state_clear")
        assertTrue("state_clear" in rig.http.debugSources(), "state_clear PUT must still be sent even if melody fails")
    }
}
