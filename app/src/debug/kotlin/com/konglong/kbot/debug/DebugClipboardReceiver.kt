package com.konglong.kbot.debug

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/**
 * 调试用：`adb shell am broadcast -n com.konglong.kbot/.debug.DebugClipboardReceiver --es text 你好`
 * 把文字放进剪贴板，再在输入框里粘贴。release 包里没有这个类。
 */
class DebugClipboardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("kbot", text))
    }
}
