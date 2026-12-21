package com.konglong.kbot.core.realtime

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import kotlin.test.*

class RealtimeGatewayTest {
    private val request = RealtimeCallRequest("ws-test", "kb-" + "a".repeat(32), emptyList())
    @Test fun shortLivedCredentialsAndSdpUseDifferentEndpoints() = runBlocking {
        MockWebServer().use { server ->
            val gateway = RealtimeGateway(server.url("/"))
            val sdp = "v=0\nm=audio 9 RTP/AVP 0\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\n"
            server.enqueue(MockResponse().setBody("""{"token":"st-test","expires_at":${System.currentTimeMillis()/1000 + 120}}"""))
            server.enqueue(MockResponse().setBody(sdp))
            assertEquals("st-test", gateway.issue(request))
            assertEquals("/api/realtime/token", server.takeRequest().path)
            assertEquals(sdp.replace("\n", "\r\n"), gateway.exchange(request, sdp))
            val req = server.takeRequest()
            assertEquals("/api/realtime/sdp", req.path)
            assertEquals("Bearer ${request.credential}", req.getHeader("Authorization"))
            assertEquals("ws-test", req.getHeader("X-KBot-Workspace"))
            assertEquals(sdp, req.body.readUtf8())
        }
    }
    @Test fun failClosedOnRedirectExpiredTokenAndInvalidOrigin() = runBlocking {
        for (origin in listOf("http://example.org", "https://x@example.org", "https://example.org/path")) {
            assertFailsWith<IllegalArgumentException> { RealtimeGateway(origin) }
        }
        MockWebServer().use { server ->
            val gateway = RealtimeGateway(server.url("/"))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/other")))
            server.enqueue(MockResponse().setBody("""{"token":"st-test","expires_at":1}"""))
            server.enqueue(MockResponse().setResponseCode(429))
            for (issue in listOf(CallIssue.PROTOCOL, CallIssue.AUTH, CallIssue.OVERLOAD)) {
                assertEquals(issue, assertFailsWith<CallFailure> { gateway.issue(request) }.issue)
            }
            assertEquals(3, server.requestCount)
        }
    }
}
