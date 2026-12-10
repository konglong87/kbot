package com.konglong.kbot.remote.platform

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.remote.RemotePlatform
import com.konglong.kbot.remote.api.AssetSource
import com.konglong.kbot.remote.api.ScreenshotScaler
import com.konglong.kbot.remote.net.LanPolicy
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress

/** 用 ConnectivityManager 找 Wi‑Fi 地址并监听变化；用前台服务保活。 */
internal class AndroidPlatform(
    private val context: Context,
    onStopRequested: () -> Unit,
) : RemotePlatform {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    init {
        RemoteService.stopRequested = onStopRequested
    }

    override val debuggable: Boolean = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    @Suppress("DEPRECATION") // allNetworks 能拿到 VPN 打开时不是「当前网络」的 Wi‑Fi
    override fun lanAddress(): InetAddress? {
        val addresses = cm.allNetworks
            .filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            .flatMap { n -> cm.getLinkProperties(n)?.linkAddresses.orEmpty().map { it.address } }
        return LanPolicy.pickLanAddress(addresses)
    }

    override fun watchNetwork(onChanged: () -> Unit): AutoCloseable {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) = onChanged()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = onChanged()
        }
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        return AutoCloseable { runCatching { cm.unregisterNetworkCallback(callback) } }
    }

    override fun startKeepAlive(url: String) {
        // 起不来（比如系统限制后台启动前台服务）也不影响服务本身，只是进程更容易被系统回收
        runCatching { context.startForegroundService(Intent(context, RemoteService::class.java).putExtra(RemoteService.EXTRA_URL, url)) }
    }

    override fun stopKeepAlive() {
        runCatching { context.stopService(Intent(context, RemoteService::class.java)) }
    }
}

internal class AndroidAssetSource(private val assets: AssetManager) : AssetSource {
    override fun read(path: String): ByteArray? = try {
        assets.open(path).use { it.readBytes() }
    } catch (e: IOException) {
        null
    }
}

/** 缩成缩略图再发出去：省电脑那边的带宽，也省手机的流量上行。解不开就原样返回。 */
internal class BitmapScreenshotScaler : ScreenshotScaler {
    override fun scale(shot: Screenshot, maxWidth: Int): Screenshot {
        if (shot.width <= maxWidth) return shot
        val bitmap = BitmapFactory.decodeByteArray(shot.bytes, 0, shot.bytes.size) ?: return shot
        return try {
            val h = (bitmap.height.toLong() * maxWidth / bitmap.width).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, h, true)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (scaled !== bitmap) scaled.recycle()
            Screenshot("image/jpeg", out.toByteArray(), maxWidth, h)
        } finally {
            bitmap.recycle()
        }
    }
}
