package com.konglong.kbot.core.realtime

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DuplexCallTest {
    private val events = Channel<CallEvent>(Channel.UNLIMITED)
    private val played = Channel<Int>(Channel.UNLIMITED)
    private var opened = false
    private var released = false
    private var closed = false
    private var cancelled = 0
    private var flushed = 0
    private val toolOutputs = mutableListOf<Pair<String, String>>()
    private val responseRequests = mutableListOf<String>()
    private var hold = false
    private var writeDelay = 0L
    private val audio = object : DuplexAudio {
        override val capture = flow {
            emit(ByteArray(CallPcm.INPUT_BYTES) { 31 })
            awaitCancellation()
        }
        override suspend fun play(bytes: ByteArray, onFirstWrite: (() -> Unit)?) {
            if (hold) awaitCancellation()
            delay(writeDelay)
            onFirstWrite?.invoke()
            played.send(bytes.first().toInt())
        }
        override fun flush() { flushed++ }
        override fun close() { released = true }
    }
    private val fake = object : CallTransport {
        override suspend fun open() { if (!opened) awaitCancellation() }
        override suspend fun receive() = events.receive()
        override fun send(frame: ByteArray) = Unit
        override fun cancelReply() { cancelled++ }
        override fun sendToolOutput(callId: String, output: String) { toolOutputs += callId to output }
        override fun requestResponse() { responseRequests += "resp-tools" }
        override fun close() { closed = true }
    }
    private fun call(transport: CallTransport) = DuplexCall(transport, { opened = true; audio })

    @Test fun firstWriteIsMeasuredOnceAndCancelledQueueCannotReportPlayback() = runTest {
        opened = true
        val logs = mutableListOf<String>()
        val job = launch { DuplexCall(fake, { audio }, logs::add, { currentTime }).run {} }
        writeDelay = 50
        for (id in listOf("old", "new")) {
            events.send(CallEvent.SpeechStarted)
            events.send(CallEvent.SpeechEnded)
            advanceTimeBy(120)
            events.send(CallEvent.Reply(id))
            repeat(2) { events.send(CallEvent.Audio(id, byteArrayOf(3))) }
            events.send(CallEvent.Done(id))
            advanceTimeBy(20)
        }
        advanceUntilIdle()
        assertEquals(2, logs.count { it == "call=first_audio afterSpeechEventMs=120" })
        assertEquals(listOf("call=first_write afterSpeechEventMs=170 queueMs=50"), logs.filter { "first_write" in it })
        job.cancelAndJoin()
    }

    @Test fun eachSpokenTurnIsMeasuredSeparatelyFromEndOfSpeechToToolAndAudio() = runTest {
        opened = true
        val logs = mutableListOf<String>()
        var voiceAt: Long? = null
        val microphone = object : DuplexAudio by audio { override val lastVoiceAt get() = voiceAt }
        val job = launch { DuplexCall(fake, { microphone }, logs::add, { currentTime }, { delay(300); "ok" }).run {} }
        runCurrent()
        events.send(CallEvent.SpeechStarted); runCurrent()
        voiceAt = currentTime
        advanceTimeBy(700); events.send(CallEvent.SpeechEnded); runCurrent()
        advanceTimeBy(400); events.send(CallEvent.Reply("a")); events.send(CallEvent.ToolCall("c1", "a", "tap", "{}")); events.send(CallEvent.Done("a"))
        advanceTimeBy(500); events.send(CallEvent.Reply("b")); events.send(CallEvent.Audio("b", byteArrayOf(3))); events.send(CallEvent.Done("b"))
        runCurrent()
        events.send(CallEvent.SpeechStarted); runCurrent()
        voiceAt = null
        events.send(CallEvent.SpeechEnded); runCurrent()
        advanceTimeBy(50); events.send(CallEvent.Reply("c")); events.send(CallEvent.Audio("c", byteArrayOf(3))); runCurrent()
        events.send(CallEvent.SpeechStarted); runCurrent()
        job.cancelAndJoin()
        val turns = logs.filter { it.startsWith("turn=done") }
        assertEquals(2, turns.size, turns.toString())
        assertEquals("turn=done endpointMs=700 firstReplyMs=400 firstToolMs=400 lastToolResultMs=700 firstAudioMs=900 firstWriteMs=900 " +
            "bargeStopMs=null completedMs=900 tools=1", turns[0])
        assertTrue("endpointMs=null firstReplyMs=50" in turns[1] && "bargeStopMs=0 completedMs=null tools=0" in turns[1], turns[1])
        assertEquals(1, logs.count { it.startsWith("turns=") && "samples=2" in it })
    }

    @Test fun toolsExecuteOffReceiveLoopAndReturnOnSameTransport() = runTest {
        opened = true
        val job = launch {
            DuplexCall(fake, { audio }, executeTool = { "read ${it.name}" }).run {}
        }
        events.send(CallEvent.Reply("resp-tools"))
        events.send(CallEvent.ToolCall("c-1", "resp-tools", "read_screen", "{}"))
        runCurrent()
        assertEquals(listOf("c-1" to "read read_screen"), toolOutputs)
        job.cancelAndJoin()
    }

    @Test fun sequentialToolCallsShareOneExecutorAndKeepOrder() = runTest {
        opened = true
        val order = mutableListOf<String>()
        val job = launch {
            DuplexCall(fake, { audio }, executeTool = {
                order += "start:${it.callId}"
                delay(50)
                order += "end:${it.callId}"
                it.callId
            }).run {}
        }
        events.send(CallEvent.Reply("resp-tools"))
        events.send(CallEvent.ToolCall("first", "resp-tools", "read_screen", "{}"))
        events.send(CallEvent.ToolCall("second", "resp-tools", "scroll", "{}"))
        events.send(CallEvent.Done("resp-tools"))
        advanceTimeBy(110)
        runCurrent()
        assertEquals(listOf("start:first", "end:first", "start:second", "end:second"), order)
        assertEquals(listOf("first" to "first", "second" to "second"), toolOutputs)
        assertEquals(listOf("resp-tools"), responseRequests)
        job.cancelAndJoin()
    }

    @Test fun userSpeechCancelsInFlightToolJob() = runTest {
        opened = true
        var cancelledTool = false
        val job = launch {
            DuplexCall(fake, { audio }, executeTool = { try { awaitCancellation() } finally { cancelledTool = true } }).run {}
        }
        events.send(CallEvent.Reply("resp-tools"))
        events.send(CallEvent.ToolCall("c-2", "resp-tools", "tap", "{}"))
        runCurrent()
        events.send(CallEvent.SpeechStarted)
        runCurrent()
        assertTrue(cancelledTool)
        assertEquals(1, cancelled)
        assertTrue(toolOutputs.isEmpty())
        job.cancelAndJoin()
    }

    @Test fun interruptedBatchNeverResumesOrDispatchesQueuedOrLateTools() = runTest {
        opened = true
        val dispatched = mutableListOf<String>()
        val job = launch { DuplexCall(fake, { audio }, executeTool = {
            dispatched += it.callId
            awaitCancellation()
        }).run {} }
        val tool = CallEvent.ToolCall("one", "old", "tap", "{}")
        events.send(CallEvent.Reply("old"))
        events.send(tool)
        events.send(tool.copy(callId = "two"))
        events.send(CallEvent.Done("old"))
        runCurrent()
        events.send(CallEvent.SpeechStarted)
        events.send(CallEvent.SpeechEnded)
        events.send(CallEvent.Reply("old"))
        events.send(tool.copy(callId = "late"))
        runCurrent()
        assertEquals(listOf("one"), dispatched)
        assertTrue(responseRequests.isEmpty() && toolOutputs.isEmpty())
        job.cancelAndJoin()
    }

    @Test fun noMicrophoneBeforeAcknowledgement() = runTest {
        val ex = assertFailsWith<CallFailure> { call(fake).run {} }
        assertEquals(CallIssue.TIMEOUT, ex.issue)
        assertTrue(closed)
        assertFalse(opened)
    }

    @Test fun interruptedWriterAndLatePacketsCannotLeakIntoNewReply() = runTest {
        opened = true
        hold = true
        val job = launch { call(fake).run {} }
        events.send(CallEvent.Reply("old"))
        events.send(CallEvent.Audio("old", byteArrayOf(1)))
        runCurrent()
        events.send(CallEvent.SpeechStarted)
        runCurrent()
        assertEquals(1, cancelled)
        hold = false
        events.send(CallEvent.SpeechEnded)
        events.send(CallEvent.Reply("new"))
        events.send(CallEvent.Audio("old", byteArrayOf(2)))
        events.send(CallEvent.Done("old"))
        events.send(CallEvent.Audio("new", byteArrayOf(3)))
        runCurrent()
        assertEquals(3, played.receive())
        assertTrue(played.tryReceive().isFailure)
        job.cancelAndJoin()
        assertTrue(closed && released)
    }

    @Test fun speechAfterGenerationFlushesWithoutCancellingServer() = runTest {
        opened = true
        hold = true
        val job = launch { call(fake).run {} }
        events.send(CallEvent.Reply("a"))
        events.send(CallEvent.Audio("a", byteArrayOf(4)))
        events.send(CallEvent.Done("a"))
        runCurrent()
        events.send(CallEvent.SpeechStarted)
        runCurrent()
        assertEquals(1, flushed)
        assertEquals(0, cancelled)
        job.cancelAndJoin()
    }

    @Test fun disconnectReleasesAudio() = runTest {
        opened = true
        events.close(CallFailure(CallIssue.NETWORK))
        assertEquals(CallIssue.NETWORK, assertFailsWith<CallFailure> { call(fake).run {} }.issue)
        assertTrue(released && closed)
    }

    @Test fun rejectForeignOrigins() {
        for (id in listOf("ws@evil.org/", "abc.cn", "-abc", "a/b", "a?b")) {
            assertFailsWith<IllegalArgumentException> { QwenCall(id, "unused") }
        }
        assertTrue(QwenCall.validTemporaryToken("st-temporary"))
        assertFalse(QwenCall.validTemporaryToken("sk-long-lived"))
        assertFailsWith<IllegalArgumentException> { QwenCall.requestFor("ws-123", "sk-long-lived") }
        assertEquals("ws-123.cn-beijing.maas.aliyuncs.com", QwenCall.requestFor("ws-123", "st-temporary").url.host)
    }

    @Test fun tenTurnsUseOneWebSocket() = runBlocking {
        val peer = CompletableDeferred<WebSocket>()
        val received = Channel<String>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { peer.complete(webSocket) }
            override fun onMessage(webSocket: WebSocket, text: String) { received.trySend(text) }
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(listener))
            val transport = QwenCall(Request.Builder().url(server.url("/realtime")).build())
            val job = launch { call(transport).run {} }
            try {
                withTimeout(5000) {
                    val ws = peer.await()
                    ws.send("""{"type":"session.created"}""")
                    assertTrue("server_vad" in received.receive())
                    assertFalse(opened)
                    ws.send("""{"type":"session.updated"}""")
                    val append = Json.parseToJsonElement(received.receive()).jsonObject
                    assertEquals("input_audio_buffer.append", append["type"]?.jsonPrimitive?.content)
                    assertEquals(640, java.util.Base64.getDecoder().decode(append.getValue("audio").jsonPrimitive.content).size)
                    repeat(10) { n ->
                        ws.send("""{"type":"input_audio_buffer.speech_started"}""")
                        if (n == 1) assertTrue("response.cancel" in received.receive())
                        ws.send("""{"type":"input_audio_buffer.speech_stopped"}""")
                        ws.send("""{"type":"response.created","response":{"id":"r$n"}}""")
                        ws.send("""{"type":"response.audio.delta","response_id":"r$n","delta":"BwA="}""")
                        assertEquals(7, played.receive())
                        if (n != 0) ws.send("""{"type":"response.done","response":{"id":"r$n"}}""")
                    }
                    assertEquals(1, server.requestCount)
                }
            } finally { job.cancelAndJoin() }
        }
        assertTrue(released)
    }
}
