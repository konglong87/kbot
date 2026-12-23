package com.konglong.kbot.device.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import com.konglong.kbot.device.R

/**
 * 盖在当前应用上的确认卡片。不抢焦点，下面的页面保持原样；被别的窗口遮住时点按无效，防止被诱导点「同意」。
 */
internal class ConfirmCard(
    private val service: AccessibilityService,
    summary: String,
    private val decide: (Boolean) -> Unit,
) : AutoCloseable {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var decided = false
    private val root = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.rgb(0x20, 0x22, 0x28), 20)
        setPadding(dp(18), dp(16), dp(18), dp(12))
        elevation = dp(8).toFloat()
        addView(label(service.getString(R.string.device_confirm_title), 17f))
        addView(label(summary, 15f).apply { setPadding(0, dp(8), 0, dp(12)) })
        addView(LinearLayout(service).apply {
            gravity = Gravity.END
            addView(button(R.string.device_confirm_deny, Color.rgb(0x44, 0x48, 0x52), false))
            addView(button(R.string.device_confirm_approve, Color.rgb(0xD9, 0x3F, 0x3F), true), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        })
    }

    init {
        val width = (wm.currentWindowMetrics.bounds.width() - dp(32)).coerceAtMost(dp(400))
        wm.addView(root, LayoutParams(
            width, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER })
    }

    override fun close() {
        decided = true
        if (root.parent != null) runCatching { wm.removeViewImmediate(root) }
    }

    private fun button(title: Int, color: Int, approve: Boolean) = label(service.getString(title), 15f).apply {
        background = rounded(color, 16)
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        filterTouchesWhenObscured = true
        setOnClickListener {
            if (decided) return@setOnClickListener
            decided = true
            decide(approve)
        }
    }

    private fun label(value: String, size: Float) = TextView(service).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()
}
