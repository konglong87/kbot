package com.konglong.kbot.core.realtime

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun interface RtcSignaling {
    suspend fun exchange(request: RealtimeCallRequest, offer: String): String
}

fun interface CredentialProvider {
    suspend fun issue(request: RealtimeCallRequest): String
}

/** The origin comes from the app build, never from screen content or a tool. No redirects, cache or HTTP retries. */
class RealtimeGateway internal constructor(private val origin: HttpUrl) : RtcSignaling, CredentialProvider {
    constructor(url: String) : this(url.toHttpUrl()) {
        require(origin.isHttps && origin.username.isEmpty() && origin.password.isEmpty() &&
            origin.encodedPath == "/" && origin.query == null && origin.fragment == null)
    }

    override suspend fun issue(request: RealtimeCallRequest): String {
        val text = post(request, TOKEN, "")
        val grant = try { Json.parseToJsonElement(text).jsonObject } catch (_: Exception) { invalid() }
        val token = (grant["token"] as? JsonPrimitive)?.content ?: invalid()
        val until = (grant["expires_at"] as? JsonPrimitive)?.longOrNull ?: invalid()
        if (!QwenCall.validTemporaryToken(token) || until <= System.currentTimeMillis() / 1000 + MIN_LIFETIME_SECONDS)
            throw CallFailure(CallIssue.AUTH)
        return token
    }

    override suspend fun exchange(request: RealtimeCallRequest, offer: String): String {
        if (!validSdp(offer)) invalid()
        val answer = post(request, SDP, offer)
        if (!validSdp(answer)) invalid()
        return answer.trim().replace("\r\n", "\n").replace("\n", "\r\n") + "\r\n"
    }

    private suspend fun post(config: RealtimeCallRequest, path: String, body: String): String {
        if (!validAccess(config.credential) || !QwenCall.validWorkspace(config.workspaceId)) throw CallFailure(CallIssue.AUTH)
        val request = Request.Builder().url(origin.newBuilder().encodedPath(path).build())
            .header("Authorization", "Bearer ${config.credential}").header("X-KBot-Workspace", config.workspaceId)
            .post(body.toRequestBody(if (path == SDP) "application/sdp".toMediaType() else null)).build()
        return withTimeoutOrNull(TIMEOUT_MS) { perform(request) } ?: throw CallFailure(CallIssue.TIMEOUT)
    }

    private suspend fun perform(request: Request): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(CallFailure(if (e is SocketTimeoutException) CallIssue.TIMEOUT else CallIssue.NETWORK))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        when (it.code) {
                            200 -> Unit
                            401, 403 -> throw CallFailure(CallIssue.AUTH)
                            429 -> throw CallFailure(CallIssue.OVERLOAD)
                            in 500..599 -> throw CallFailure(CallIssue.NETWORK)
                            else -> invalid()
                        }
                        val source = it.body?.source() ?: invalid()
                        if (source.request(MAX_BYTES + 1L)) throw CallFailure(CallIssue.OVERLOAD)
                        source.readUtf8()
                    }
                    cont.resume(text)
                } catch (e: IOException) { onGatewayFailure(cont, e) }
            }
        })
    }

    private fun onGatewayFailure(cont: kotlin.coroutines.Continuation<String>, e: IOException) {
        cont.resumeWithException(e as? CallFailure ?: CallFailure(CallIssue.NETWORK))
    }

    companion object {
        private const val SDP = "/api/realtime/sdp"
        private const val TOKEN = "/api/realtime/token"
        private const val MAX_BYTES = 128 * 1024
        private const val TIMEOUT_MS = 15_000L
        private const val MIN_LIFETIME_SECONDS = 5
        private val access = Regex("kb-[a-zA-Z0-9_-]{32,128}")
        fun validAccess(value: String) = access.matches(value)
        private fun validSdp(s: String) = s.length <= MAX_BYTES && s.startsWith("v=0") && "\nm=audio " in s && "\nm=application " in s
        private fun invalid(): Nothing = throw CallFailure(CallIssue.PROTOCOL)
        private val client by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build() }
    }
}
