package com.konglong.kbot.shell.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** mDNS 里发现的一个无线调试服务。 */
data class AdbEndpoint(val name: String, val host: String, val port: Int)

/** 用系统的 NsdManager 发现设备上的无线调试服务：配对服务 `_adb-tls-pairing`、连接服务 `_adb-tls-connect`。 */
class NsdDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    // NsdManager 同一时刻只允许一个 resolve，用锁排队
    private val resolveLock = Mutex()

    /** 持续发出当前能看到的服务集合；收集结束就停止发现。 */
    fun watch(type: String): Flow<Set<AdbEndpoint>> = callbackFlow {
        val found = LinkedHashMap<String, AdbEndpoint>()
        fun publish() = trySend(synchronized(found) { found.values.toSet() })
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(found) { found.remove(info.serviceName) }
                publish()
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                android.util.Log.d("KbotNsd", "发现服务 ${info.serviceType}")
                launch {
                    val ep = resolveLock.withLock { resolveOnce(info) } ?: return@launch
                    synchronized(found) { found[info.serviceName] = ep }
                    publish()
                }
            }
        }
        trySend(emptySet())
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    private suspend fun resolveOnce(info: NsdServiceInfo): AdbEndpoint? =
        if (Build.VERSION.SDK_INT >= 34) resolveByCallback(info) else resolveLegacy(info)

    /** 34 起用服务信息回调：设备上的 mDNS 记录可能没带地址，此时按本机回环处理（adbd 两边都监听）；地址不是本机的一律忽略。 */
    @RequiresApi(34)
    private suspend fun resolveByCallback(info: NsdServiceInfo): AdbEndpoint? = withTimeoutOrNull(5_000) {
        var registered: NsdManager.ServiceInfoCallback? = null
        try {
            suspendCancellableCoroutine { cont ->
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                    override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                        if (serviceInfo.port <= 0 || !cont.isActive) return
                        val host = LocalAddress.pickLocal(serviceInfo.hostAddresses.mapNotNull { it.hostAddress })
                        if (host == null) { cont.resume(null); return }
                        cont.resume(AdbEndpoint(serviceInfo.serviceName, host, serviceInfo.port))
                    }
                    override fun onServiceLost() {}
                    override fun onServiceInfoCallbackUnregistered() {}
                }
                registered = cb
                nsd.registerServiceInfoCallback(info, Runnable::run, cb)
            }
        } finally {
            registered?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(info: NsdServiceInfo): AdbEndpoint? = withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine { cont ->
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    android.util.Log.d("KbotNsd", "解析 ${serviceInfo.serviceType} 失败: $errorCode")
                    if (cont.isActive) cont.resume(null)
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.host?.hostAddress?.takeIf { LocalAddress.isLocal(it) }
                    if (cont.isActive) cont.resume(host?.let { AdbEndpoint(serviceInfo.serviceName, it, serviceInfo.port) })
                }
            })
        }
    }

    /** 等第一个出现的服务；[timeoutMillis] 内没有返回 null。 */
    suspend fun firstOf(type: String, timeoutMillis: Long): AdbEndpoint? =
        withTimeoutOrNull(timeoutMillis) { watch(type).first { it.isNotEmpty() }.first() }

    companion object {
        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"
    }
}
