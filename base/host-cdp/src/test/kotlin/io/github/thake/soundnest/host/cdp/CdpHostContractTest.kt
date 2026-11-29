/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.host.cdp

import io.github.thake.soundnest.spotify.bridge.BridgeException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CdpHostContractTest {

    private class FakeWebSocket(private val onSend: (String) -> Unit = {}) : WebSocket {
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            onSend(text)
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() {}
    }

    @Test
    fun `messages flow drops oldest on overflow rather than newest`() = runBlocking {
        val listener = CdpHost.Listener()
        val ws = FakeWebSocket()

        // Emit 300 messages (capacity is 256) with no active collector.
        for (i in 1..300) {
            val payload = """{"method":"Runtime.bindingCalled","params":{"name":"${CdpHost.BINDING}","payload":"msg-$i"}}"""
            listener.onMessage(ws, payload)
        }

        // With DROP_OLDEST, emitting one more message succeeds and does not drop the newest message.
        val newest = """{"method":"Runtime.bindingCalled","params":{"name":"${CdpHost.BINDING}","payload":"msg-301"}}"""
        val collector = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000) { listener.messages.first() }
        }
        listener.onMessage(ws, newest)
        val received = collector.await()
        assertEquals("msg-301", received)
    }

    @Test
    fun `evaluateValue wraps CDP error and exceptionDetails in BridgeException`() {
        val listener = CdpHost.Listener()
        val ws = FakeWebSocket { sent ->
            val id = Regex(""""id":(\d+)""").find(sent)!!.groupValues[1].toInt()
            // Simulate a JS runtime exceptionDetails payload from CDP.
            val reply = buildJsonObject {
                put("id", id)
                put(
                    "result",
                    buildJsonObject {
                        put("exceptionDetails", buildJsonObject { put("text", "ReferenceError: x is not defined") })
                    },
                )
            }
            listener.onMessage(FakeWebSocket(), reply.toString())
        }

        val ctor = CdpHost::class.java.getDeclaredConstructor(WebSocket::class.java, CdpHost.Listener::class.java)
        ctor.isAccessible = true
        val host = ctor.newInstance(ws, listener)

        val ex = assertThrows(BridgeException::class.java) {
            runBlocking { host.evaluateValue("x.y") }
        }
        assertTrue(ex.message.orEmpty().contains("exceptionDetails") || ex.message.orEmpty().contains("ReferenceError"))
    }
}
