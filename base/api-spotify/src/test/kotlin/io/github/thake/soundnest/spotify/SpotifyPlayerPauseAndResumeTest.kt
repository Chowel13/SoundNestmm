/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.BridgeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class SpotifyPlayerPauseAndResumeTest {

    private class RecordingHost(
        private val hangResume: CompletableDeferred<Unit>? = null,
    ) : BridgeHost {
        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        override val messages: SharedFlow<String> = _messages
        val calls = CopyOnWriteArrayList<Pair<String, String>>()

        fun emit(json: String) {
            _messages.tryEmit(json)
        }

        override suspend fun evaluate(script: String) {
            val match = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            val id = match.groupValues[1]
            val cmd = match.groupValues[2]
            val args = match.groupValues[3]
            calls += cmd to args
            when (cmd) {
                "player.resume" -> {
                    if (hangResume != null) {
                        hangResume.complete(Unit)
                        return // Never reply — simulates stuck resume cancelled by newer tap
                    }
                    _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":null}""")
                }
                "media.info" -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":{"active":true,"paused":true,"pos":1000,"own":1.0}}""")
                "bridge.version" -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":"1"}""")
                else -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":null}""")
            }
        }
    }

    private fun pausedStateJson() =
        """{"type":"state","state":{"track":{"kind":"track","uri":"spotify:track:A","uid":"uA","name":"A","durationMs":180000},"contextUri":"spotify:album:1","next":null,"isPaused":true,"isBuffering":false,"positionMs":1000,"timestamp":1000,"restrictions":{}}}"""

    @Test
    fun `explicit user pause sends player pause even when cached state says paused`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = RecordingHost()
            val bridge = Bridge(host, scope)
            host.emit("""{"type":"ready"}""")
            val player = SpotifyPlayer(bridge, scope)
            host.emit(pausedStateJson())
            delay(50)

            player.pause()

            assertTrue(host.calls.any { it.first == "player.pause" }, "Explicit pause must be sent even if cached state.isPaused is true")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `pause still skips on a fresh page with null state to avoid claiming orphan sessions`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = RecordingHost()
            val bridge = Bridge(host, scope)
            host.emit("""{"type":"ready"}""")
            val player = SpotifyPlayer(bridge, scope)
            delay(50)

            player.pause()

            assertFalse(host.calls.any { it.first == "player.pause" }, "Pause must not be sent on a fresh page with null state")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `sleep timer slow pause skips when cached state is already paused`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = RecordingHost()
            val bridge = Bridge(host, scope)
            host.emit("""{"type":"ready"}""")
            val player = SpotifyPlayer(bridge, scope)
            host.emit(pausedStateJson())
            delay(50)

            player.pauseSlowly(5_000L)

            assertFalse(host.calls.any { it.first == "player.pause" }, "Slow sleep-timer pause should skip when already paused")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cancelling a hung resume still restores media volume under NonCancellable`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val resumeStarted = CompletableDeferred<Unit>()
            val host = RecordingHost(hangResume = resumeStarted)
            val bridge = Bridge(host, scope)
            host.emit("""{"type":"ready"}""")
            val player = SpotifyPlayer(bridge, scope)
            host.emit(pausedStateJson())
            delay(100)

            val job = launch { player.resume() }
            resumeStarted.await()
            job.cancelAndJoin()

            assertTrue(
                host.calls.any { it.first == "media.volume" && "\"restore\":true" in it.second },
                "Cancelled resume must still restore volume under NonCancellable; calls=${host.calls}"
            )
        } finally {
            scope.cancel()
        }
    }
}
