package com.konglong.kbot.live

import android.content.Context
import com.konglong.kbot.BuildConfig
import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.realtime.AndroidRtcFactory

internal enum class CloudRoute(val label: String) {
    DIRECT("WSS · 临时密钥"), MANAGED("WSS · 自动取密钥"), RTC("WebRTC · 实时音视频");
    fun valid(key: String) = when (this) {
        DIRECT -> QwenCall.validTemporaryToken(key)
        else -> RealtimeGateway.validAccess(key)
    }
}

/** The gateway access code never enters a WSS request. Fetch a fresh grant for every managed WSS attempt. */
internal class CloudRoutes(context: Context, private val wss: RealtimeCallProvider) {
    val origin = BuildConfig.REALTIME_GATEWAY
    private val gateway = origin.takeIf(String::isNotBlank)?.let { RealtimeGateway(it) }
    private val rtc = gateway?.let { QwenWebRtcProvider(it, AndroidRtcFactory(context)) }
    fun provider(route: CloudRoute) = when (route) {
        CloudRoute.DIRECT -> wss
        CloudRoute.MANAGED -> wss.takeIf { gateway != null }
        CloudRoute.RTC -> rtc
    }
    suspend fun request(route: CloudRoute, original: RealtimeCallRequest): RealtimeCallRequest {
        if (route != CloudRoute.MANAGED) return original
        val token = checkNotNull(gateway).issue(original)
        return RealtimeCallRequest(original.workspaceId, token, original.functions)
    }
}
