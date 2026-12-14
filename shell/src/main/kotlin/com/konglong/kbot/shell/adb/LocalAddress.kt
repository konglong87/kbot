package com.konglong.kbot.shell.adb

import java.net.InetAddress
import java.net.NetworkInterface

/**
 * 判断一个主机地址是不是本机的。无线调试的连接和配对只允许发给本机：
 * 回环地址，或本机当前网卡自己的地址。域名一律不认（不做 DNS 解析），其他主机一律忽略。
 */
internal object LocalAddress {

    /** 本机当前所有网卡的地址；取不到时返回空集（回环地址仍然放行）。 */
    fun ownAddresses(): Set<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { it.inetAddresses.toList() }.toSet()
    }.getOrDefault(emptySet())

    fun isLocal(host: String?, own: () -> Set<InetAddress> = ::ownAddresses): Boolean {
        val addr = parseLiteral(host) ?: return false
        return addr.isLoopbackAddress || addr in own()
    }

    /** 只解析 IP 字面量，避免触发域名解析；带接口后缀（fe80::1%wlan0）的先去掉后缀。 */
    private fun parseLiteral(host: String?): InetAddress? {
        val h = host?.trim()?.removePrefix("[")?.removeSuffix("]")?.substringBefore('%') ?: return null
        val v4 = Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(h)
        val v6 = ':' in h && h.all { it.isLetterOrDigit() || it == ':' || it == '.' }
        if (!v4 && !v6) return null
        return runCatching { InetAddress.getByName(h) }.getOrNull()
    }

    /** 从解析出的候选地址里挑一个本机的；没有任何候选时按回环处理；候选全是别的主机时返回 null。 */
    fun pickLocal(candidates: List<String>, own: () -> Set<InetAddress> = ::ownAddresses): String? {
        if (candidates.isEmpty()) return "127.0.0.1"
        return candidates.firstOrNull { isLocal(it, own) }
    }
}
