/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.spotify

import io.github.thake.soundnest.engine.NativeEngine
import io.github.thake.soundnest.spotify.bridge.Bridge
import io.github.thake.soundnest.spotify.bridge.BridgeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpotifyPlayerResumeAfterEngineDropTest {

    private class RecordingHost : BridgeHost {
        private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        override val messages: SharedFlow<String> = _messages
        val commands = mutableListOf<String>()

        fun emitReady() {
            _messages.tryEmit("""{"type":"ready"}""")
        }

        override suspend fun evaluate(script: String) {}

        override suspend fun evaluateValue(script: String): String {
            val match = Regex("""Myspoti\.call\((\d+), "([^"]+)"""").find(script) ?: return "true"
            val id = match.groupValues[1]
            val cmd = match.groupValues[2]
            commands += cmd
            when (cmd) {
                "media.info" -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":{"active":false,"paused":true,"pos":112526,"own":1.0}}""")
                "bridge.version" -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":"1"}""")
                else -> _messages.tryEmit("""{"type":"result","id":$id,"ok":true,"value":null}""")
            }
            return "true"
        }
    }

    private class FakeAudio(
        override val on: Boolean = true,
        override var holdsPlayback: Boolean = false,
    ) : AccountAudio {
        var resumeCount = 0
        override val deviceId: String? = null
        override val mirrors: Boolean = false
        override val now: StateFlow<NativeEngine.Now?> = MutableStateFlow(null)

        override suspend fun play(contextUri: String, trackUri: String?, index: Int?, positionMs: Long?, order: List<String>?, shuffle: Boolean?) {}
        override suspend fun pause() {}
        override suspend fun resume() { resumeCount++ }
        override suspend fun seek(positionMs: Long) {}
        override suspend fun next() {}
        override suspend fun previous() {}
        override suspend fun transferTo(deviceId: String, play: Boolean, aliasId: String?): Boolean = false
        override suspend fun yieldPlayback() {}
        override suspend fun pullHere(play: Boolean): Boolean = false
    }

    @Test
    fun `resume wakes NativeAudio when engine was dropped after dealer disconnect and no remote device is selected`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = RecordingHost()
            val bridge = Bridge(host, scope)
            host.emitReady()
            val player = SpotifyPlayer(bridge, scope)
            val audio = FakeAudio(on = true, holdsPlayback = false)
            player.audio = audio
            player.remoteSelected = { false }

            player.resume()

            assertEquals(1, audio.resumeCount, "NativeAudio.resume() must be called to wake the dropped engine")
            assertFalse("player.resume" in host.commands, "Inactive WebView player.resume must NOT be called")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resume routes to WebView when a remote Connect speaker is selected`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = RecordingHost()
            val bridge = Bridge(host, scope)
            host.emitReady()
            val player = SpotifyPlayer(bridge, scope)
            val audio = FakeAudio(on = true, holdsPlayback = false)
            player.audio = audio
            player.remoteSelected = { true }

            player.resume()

            assertEquals(0, audio.resumeCount, "NativeAudio.resume() must NOT steal playback from a selected remote speaker")
            assertTrue("player.resume" in host.commands, "Remote speaker resume must go through the page")
        } finally {
            scope.cancel()
        }
    }
}
