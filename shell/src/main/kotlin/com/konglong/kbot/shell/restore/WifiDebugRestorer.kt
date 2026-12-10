package com.konglong.kbot.shell.restore

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.konglong.kbot.shell.adb.ShellController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 「无线调试被关了自动重新打开」的开关，存在 :shell 自己的 SharedPreferences 里，默认开。 */
class AutoRestoreSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, DEFAULT_ENABLED))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY, on).apply()
        _enabled.value = on
    }

    companion object {
        const val DEFAULT_ENABLED = true
        private const val FILE = "kbot_shell_restore"
        private const val KEY = "auto_restore"
    }
}

/**
 * [AutoRestoreEngine] 的 Android 一侧：用 shell 授权、读写「无线调试」全局开关、监听 Wi‑Fi 和开关的变化。
 *
 * 无线调试在系统里就是全局设置 adb_wifi_enabled；写它需要 WRITE_SECURE_SETTINGS，普通应用拿不到，
 * 只有通过 shell（pm grant）才能授予，所以只能在无线调试连上的时候授权一次。
 */
internal class WifiDebugRestorer(
    context: Context,
    private val controller: ShellController,
    scope: CoroutineScope,
    val settings: AutoRestoreSettings = AutoRestoreSettings(context),
) : RestorePort {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)

    private val engine = AutoRestoreEngine(
        port = this,
        enabled = settings.enabled,
        shell = controller.state,
        scope = scope,
        onRestored = { controller.reconnectNow() },
    )

    val status: StateFlow<AutoRestoreStatus> get() = engine.status

    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        engine.start()
        val handler = Handler(Looper.getMainLooper())
        resolver.registerContentObserver(
            Settings.Global.getUriFor(ADB_WIFI_ENABLED), false,
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) = engine.poke()
            },
        )
        runCatching {
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = engine.poke()
                    override fun onLost(network: Network) = engine.poke()
                },
            )
        }
    }

    fun setEnabled(on: Boolean) = settings.setEnabled(on)

    override fun hasSecurePermission() =
        appContext.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    override suspend fun grant(): Boolean = run("pm grant ${appContext.packageName} $WRITE_SECURE_SETTINGS") && hasSecurePermission()

    override suspend fun revoke() {
        run("pm revoke ${appContext.packageName} $WRITE_SECURE_SETTINGS")
    }

    private suspend fun run(command: String): Boolean = try {
        controller.exec(command).ok
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    override fun wirelessDebugOn(): Boolean = Settings.Global.getInt(resolver, ADB_WIFI_ENABLED, 0) == 1

    override fun wifiConnected(): Boolean = connectivity.allNetworks.any {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    override fun enableWirelessDebug(): Boolean = try {
        Settings.Global.putInt(resolver, ADB_WIFI_ENABLED, 1)
    } catch (e: SecurityException) {
        false
    }

    private companion object {
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
    }
}
