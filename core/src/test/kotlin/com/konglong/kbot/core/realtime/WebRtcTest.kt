package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WebRtcTest {
    private val incoming = Channel<String>(32)
    private val sent = mutableListOf<String>()
    private val events = mutableListOf<String>()
    private var tools = 0
    private var signaling = RtcSignaling { _, offer -> assertEquals("offer", offer); "answer" }
    private val runtime = object : RealtimeCallRuntime {
        override val trace: (String) -> Unit = {}
        override val createPcmAudio: (suspend () -> DuplexAudio)? = null
        override val executeTool: suspend (CallEvent.ToolCall) -> String = { tools++; "result" }
    }
    private fun session(share: Boolean = false) = QwenWebRtcProvider(signaling) { _, _ ->
        object : RtcPeer {
            override suspend fun offer(video: Boolean): String { events += "video=$video"; return "offer" }
            override suspend fun connect(answer: String) { events += answer }
            override suspend fun receiveText() = incoming.receive()
            override fun sendText(text: String) { sent += text }
            override fun startMedia() { events += "start" }
            override fun mutePlayback(muted: Boolean) { events += "mute=$muted" }
            override fun video(jpeg: ByteArray) { events += "frame" }
            override fun close() { events += "close" }
        }
    }.create(RealtimeCallRequest("ws-test", "kb-" + "a".repeat(32),
        if (share) listOf(RealtimeFunction("tap", "tap", JsonObject(emptyMap()))) else emptyList()))
    private fun send(type: String, fields: String = "") { incoming.trySend("""{"type":"$type"$fields}""").getOrThrow() }

    @Test fun waitsForModelAndSeparatesRtpFromControlAndIgnoresLateTools() = runTest {
        val session = session(true)
        session.sendScreenContext(4, "old")
        session.sendVisualFrame(byteArrayOf(1))
        session.invalidateScreen()
        session.sendScreenContext(5, "current")
        val job = launch { session.run(runtime) {} }
        send("session.created"); runCurrent()
        assertEquals(listOf("video=true", "answer"), events)
        assertTrue("session.update" in sent.single() && "sample_rate" !in sent.single())
        send("session.updated"); runCurrent()
        assertEquals("start", events.last())
        session.sendVisualFrame(byteArrayOf(1))
        send("input_audio_buffer.speech_started"); send("input_audio_buffer.speech_stopped")
        send("response.created", ""","response":{"id":"r"}""")
        val args = ""","response_id":"r","name":"tap","call_id":"id","arguments":"{}"""".trimEnd()
        send("response.function_call_arguments.done", args)
        send("response.done", ""","response":{"id":"r"}""")
        runCurrent()
        send("input_audio_buffer.speech_started"); send("response.function_call_arguments.done", args.replace("\"id\"", "\"late\""))
        runCurrent();job.cancelAndJoin();session.close()
        assertEquals(1, tools)
        assertEquals(1, events.count { it == "frame" })
        assertEquals(1, events.count { it == "close" })
        assertTrue(sent.any { "current" in it } && sent.none { "old" in it || "input_image_buffer" in it })
        assertTrue(sent.any { "function_call_output" in it } && sent.any { "response.create" in it })
    }
    @Test fun cancelledNegotiationClosesWithoutMedia() = runTest {
        signaling = RtcSignaling { _, _ -> awaitCancellation() }
        val job = launch { session().run(runtime) {} }
        runCurrent(); job.cancelAndJoin()
        assertEquals(listOf("video=false", "close"), events)
    }
    @Test fun noMediaOnTimeoutOrProtocolError() = runTest {
        assertEquals(CallIssue.TIMEOUT, assertFailsWith<CallFailure> { session().run(runtime) {} }.issue)
        send("session.updated")
        assertEquals(CallIssue.PROTOCOL, assertFailsWith<CallFailure> { session().run(runtime) {} }.issue)
        assertEquals(2, events.count { it == "close" })
        assertFalse("start" in events)
    }
}
