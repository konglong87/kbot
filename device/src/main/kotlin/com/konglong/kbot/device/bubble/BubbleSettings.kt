package com.konglong.kbot.device.bubble

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 悬浮球的开关和停靠位置，存在 :device 自己的 SharedPreferences 里。 */
internal class BubbleSettings private constructor(private val prefs: SharedPreferences) {
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, DEFAULT_ENABLED))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        _enabled.value = on
    }

    var dockRight: Boolean
        get() = prefs.getBoolean(KEY_RIGHT, true)
        set(v) = prefs.edit().putBoolean(KEY_RIGHT, v).apply()

    /** 球的竖直位置，占屏幕高度的比例，转屏后还在大致同一处。 */
    var yFraction: Float
        get() = prefs.getFloat(KEY_Y, DEFAULT_Y)
        set(v) = prefs.edit().putFloat(KEY_Y, v).apply()

    companion object {
        /** 第一次安装时悬浮球是否默认开启。 */
        const val DEFAULT_ENABLED = true
        private const val DEFAULT_Y = 0.35f
        private const val FILE = "kbot_device_bubble"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RIGHT = "dock_right"
        private const val KEY_Y = "y_fraction"

        @Volatile
        private var instance: BubbleSettings? = null

        fun get(context: Context): BubbleSettings = instance ?: synchronized(this) {
            instance ?: BubbleSettings(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
