package com.konglong.kbot.device.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.konglong.kbot.device.R

/**
 * 运行中的任务悬浮条。用无障碍服务的 TYPE_ACCESSIBILITY_OVERLAY 窗口，不需要悬浮窗权限；
 * 窄窄一条、半透明、可以拖走，读屏时会被排除。
 */
internal class FloatingBar(
    private val service: AccessibilityService,
    private val onStop: (sessionId: String) -> Unit,
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    fun render(list: List<SessionStatus>) {
        if (list.isEmpty()) {
            hide()
            return
        }
        val container = root ?: createRoot()
        container.removeAllViews()
        for (s in list.take(MAX_ROWS)) container.addView(row(s))
        if (list.size > MAX_ROWS) {
            container.addView(
                text(service.getString(R.string.device_overlay_more, list.size - MAX_ROWS)).apply { setPadding(dp(10), dp(2), dp(10), dp(4)) },
            )
        }
    }

    fun hide() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        params = null
    }

    private fun createRoot(): LinearLayout {
        val c = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(0xE0, 0x20, 0x22, 0x28))
                cornerRadius = dp(18).toFloat()
            }
            setPadding(0, dp(2), 0, dp(2))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        wm.addView(c, lp)
        root = c
        params = lp
        return c
    }

    private fun row(s: SessionStatus): View {
        val line = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(6), dp(4))
        }
        val label = text(describe(s)).apply {
            maxWidth = dp(230)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        enableDrag(label)
        line.addView(label)
        line.addView(
            TextView(service).apply {
                text = service.getString(R.string.device_overlay_stop)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(0xD9, 0x3F, 0x3F))
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener { onStop(s.sessionId) }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) },
        )
        return line
    }

    private fun describe(s: SessionStatus): String {
        val name = s.label ?: service.getString(R.string.device_session_fallback)
        val state = when {
            s.awaitingConfirmation -> service.getString(R.string.device_overlay_awaiting)
            s.queued -> service.getString(R.string.device_overlay_queued)
            s.step > 0 -> service.getString(R.string.device_overlay_step, s.step, s.maxSteps)
            else -> service.getString(R.string.device_overlay_preparing)
        }
        val tail = if (!s.awaitingConfirmation && !s.queued && s.note.isNotBlank()) " · ${s.note}" else ""
        return "$name · $state$tail"
    }

    private fun text(t: String) = TextView(service).apply {
        text = t
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    }

    /** 按住文字拖动整条悬浮条，免得挡住要看的内容。 */
    private fun enableDrag(v: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        v.setOnTouchListener { _, e ->
            val lp = params ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - downX).toInt()
                    lp.y = startY + (e.rawY - downY).toInt()
                    root?.let { runCatching { wm.updateViewLayout(it, lp) } }
                    true
                }
                else -> true
            }
        }
    }

    private fun dp(v: Int) = (v * service.resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_ROWS = 3
    }
}
