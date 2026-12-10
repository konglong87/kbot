package com.konglong.kbot.remote.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** 只认局域网来的连接：私有网段和链路本地地址。公网、运营商网络的地址一律拒绝。 */
object LanPolicy {
    fun isLanPeer(address: InetAddress, allowLoopback: Boolean = false): Boolean = when {
        address.isAnyLocalAddress || address.isMulticastAddress -> false
        address.isLoopbackAddress -> allowLoopback
        address is Inet4Address -> address.isSiteLocalAddress || address.isLinkLocalAddress
        address is Inet6Address -> {
            val b = address.address
            // fc00::/7 唯一本地地址；fe80::/10 链路本地
            (b[0].toInt() and 0xFE) == 0xFC || address.isLinkLocalAddress
        }
        else -> false
    }

    /** 从候选地址里挑 Wi‑Fi 的 IPv4 私有网段地址。 */
    fun pickLanAddress(candidates: List<InetAddress>): Inet4Address? =
        candidates.filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
}
