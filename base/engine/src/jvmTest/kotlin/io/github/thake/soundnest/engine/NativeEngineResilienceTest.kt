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
import org.junit.jupiter.api.Assertions.assertEquals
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
}
