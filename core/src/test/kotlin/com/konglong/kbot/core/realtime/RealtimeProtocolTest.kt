package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import kotlin.test.*

class RealtimeProtocolTest {
    @Test fun imageAndFunctionCallsShareSessionAndReturnOutputOnSameSocket() = runBlocking {
        val peer = CompletableDeferred<WebSocket>()
        val incoming = Channel<String>(Channel.UNLIMITED)
        val serverSocket = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { peer.complete(webSocket) }
            override fun onMessage(webSocket: WebSocket, text: String) { incoming.trySend(text) }
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(serverSocket))
            val spec = RealtimeFunction("read_screen", "Read current page", buildJsonObject {
                put("type", "object"); putJsonObject("properties") {}
            })
            val transport = QwenCall(Request.Builder().url(server.url("/realtime")).build(), listOf(spec))
            val open = launch { transport.open() }
            val socket = withTimeout(5_000) { peer.await() }
            socket.send("""{"type":"session.created"}""")
            val update = Json.parseToJsonElement(withTimeout(5_000) { incoming.receive() }).jsonObject
            assertEquals("session.update", update["type"]?.jsonPrimitive?.content)
            val audioConfig = update["session"]!!.jsonObject["audio"]!!.jsonObject
            assertEquals(16_000, audioConfig["input"]!!.jsonObject["format"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)
            assertEquals(24_000, audioConfig["output"]!!.jsonObject["format"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)
            assertEquals("read_screen", update["session"]?.jsonObject?.get("tools")?.jsonArray?.single()
                ?.jsonObject?.get("function")?.jsonObject?.get("name")?.jsonPrimitive?.content)
            socket.send("""{"type":"session.updated"}""")
            open.join()
            val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 4, 5, 0xff.toByte(), 0xd9.toByte())
            transport.sendVisualFrame(jpeg) // retain only the latest frame until the next speech turn
            transport.sendScreenContext(7, "latest page")
            transport.send(ByteArray(CallPcm.INPUT_BYTES))
            val audio = Json.parseToJsonElement(incoming.receive()).jsonObject
            assertEquals("input_audio_buffer.append", audio["type"]?.jsonPrimitive?.content)
            assertTrue(incoming.tryReceive().isFailure)
            var deliveredRevision = -1L
            transport.setScreenContextDeliveredListener { deliveredRevision = it }
            socket.send("""{"type":"input_audio_buffer.speech_started"}""")
            assertEquals(CallEvent.SpeechStarted, transport.receive())
            assertEquals(7L, deliveredRevision)
            val context = Json.parseToJsonElement(incoming.receive()).jsonObject
            val image = Json.parseToJsonElement(incoming.receive()).jsonObject
            assertEquals("conversation.item.create", context["type"]?.jsonPrimitive?.content)
            assertTrue(context.toString().contains("latest page"))
            assertEquals("input_image_buffer.append", image["type"]?.jsonPrimitive?.content)
            assertContentEquals(jpeg, java.util.Base64.getDecoder().decode(image["image"]!!.jsonPrimitive.content))

            socket.send("""{"type":"response.function_call_arguments.done","call_id":"c1","response_id":"resp-tools","name":"read_screen","arguments":"{}"}""")
            assertEquals(CallEvent.ToolCall("c1", "resp-tools", "read_screen", "{}"), transport.receive())
            transport.sendToolOutput("c1", "screen ok")
            transport.requestResponse()
            val output = Json.parseToJsonElement(incoming.receive()).jsonObject
            val response = Json.parseToJsonElement(incoming.receive()).jsonObject
            assertEquals("function_call_output", output["item"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
            assertEquals("c1", output["item"]?.jsonObject?.get("call_id")?.jsonPrimitive?.content)
            assertEquals("response.create", response["type"]?.jsonPrimitive?.content)
            assertEquals(1, server.requestCount)
            transport.close()
        }
    }

    @Test fun visualLimiterRejectsMalformedDuplicateAndFastFrames() {
        val gate = VisualFrameGate(minimumIntervalMs = 1_000, maximumBytes = 16)
        val first = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 0xff.toByte(), 0xd9.toByte())
        val second = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 2, 0xff.toByte(), 0xd9.toByte())
        assertTrue(gate.accept(first, 100))
        assertFalse(gate.accept(first, 1_101))
        assertFalse(gate.accept(second, 500))
        assertTrue(gate.accept(second, 1_100))
        assertFalse(gate.accept(byteArrayOf(1, 2, 3, 4, 5), 3_000))
        assertFalse(gate.accept(ByteArray(17), 3_000))
    }
}
