package com.konglong.kbot.device.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.device.DeviceHub
import com.konglong.kbot.device.access.KbotAccessibilityService
import com.konglong.kbot.device.access.SettingsAccessImpl

/** 胶囊仅拦截自身触控；画笔层没有焦点、不可触摸，使用与读屏相同的屏幕像素坐标。 */
class LiveOverlay private constructor(
    private val service: KbotAccessibilityService,
    private val command: (LiveIntent) -> Unit,
    listen: (() -> Unit)?,
    close: () -> Unit,
) {
    private val access = SettingsAccessImpl(service)
    val settings: SettingsAccess get() = access
    fun stillAt(bounds: Bounds) = access.stillAt(bounds)
    fun connected() = access.unlocked()
    fun inSettings() = access.inSettings()
    private val wm = service.getSystemService(WindowManager::class.java)
    private val ink = Ink(service)
    private val panel = LinearLayout(service)
    private val line = label("", PAPER)
    private val action = label("打开", CORAL)
    private val stop = label("停止", CORAL)
    private val mic = listen?.let { start -> label("说话", MINT).apply { setOnClickListener { start() } } }
    private val position = params(LayoutParams.WRAP_CONTENT).apply { y = dp(32) }
    private var desired = true
    private var attached = false

    init {
        panel.orientation = LinearLayout.VERTICAL
        panel.background = rounded(CHARCOAL, 24)
        panel.setPadding(dp(6), dp(6), dp(6), dp(6))
        panel.elevation = dp(5).toFloat()
        val heading = row()
        heading.addView(line, weight())
        heading.addView(label("×", PAPER).apply {
            textSize = 23f
            contentDescription = "退出 KBot Live"
            setOnClickListener { close() }
        })
        val buttons = row()
        buttons.addView(label("指给我", MINT).apply { setOnClickListener { command(LiveIntent.Guide) } }, weight())
        buttons.addView(action.apply { setOnClickListener { command(LiveIntent.Set(desired, true)) } }, weight())
        mic?.let { buttons.addView(it, weight()) }
        buttons.addView(stop.apply { setOnClickListener { command(LiveIntent.Stop) } }, weight())
        panel.contentDescription = "KBot Live"
    }

    fun render(state: LiveState, message: String, listening: Boolean) {
        val screen = wm.currentWindowMetrics.bounds
        val target = state.mark
        val bottom = target != null && target.top < dp(200)
        position.gravity = Gravity.CENTER_HORIZONTAL or (if (bottom) Gravity.BOTTOM else Gravity.TOP)
        position.width = (screen.width() - dp(28)).coerceIn(dp(100), dp(385))
        if (!attached) {
            service.observeSettings(true)
            wm.addView(ink, params(LayoutParams.MATCH_PARENT).apply {
                flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN
                gravity = Gravity.TOP or Gravity.START
            })
            wm.addView(panel, position)
            attached = true
        } else wm.updateViewLayout(panel, position)
        ink.mark(target)
        line.text = "Live  ·  $message"
        desired = state.enabled != true
        action.text = if (desired) "打开" else "关闭"
        action.isEnabled = !state.busy && state.enabled != null && !listening
        action.alpha = if (action.isEnabled) 1f else .45f
        mic?.text = if (listening) "取消" else "说话"
        stop.background = rounded(if (state.busy) STOP else CHARCOAL, 18)
    }

    fun hide() {
        listOf(panel, ink).forEach { view -> if (view.parent != null) runCatching { wm.removeViewImmediate(view) } }
        attached = false
        service.observeSettings(false)
    }

    private fun row() = LinearLayout(service).also { panel.addView(it, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT) }
    private fun weight() = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    private fun label(title: String, color: Int) = TextView(service).apply {
        text = title
        setTextColor(color)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        minHeight = dp(44)
        minWidth = dp(44)
        textSize = 15f
        gravity = Gravity.CENTER
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
    private fun params(height: Int) = LayoutParams(
        LayoutParams.MATCH_PARENT, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
    )

    companion object {
        private val CHARCOAL = Color.rgb(38, 34, 32)
        private val PAPER = Color.rgb(255, 247, 235)
        private val MINT = Color.rgb(155, 228, 213)
        private val CORAL = Color.rgb(255, 159, 134)
        private val STOP = Color.rgb(103, 44, 34)
        fun create(command: (LiveIntent) -> Unit, listen: (() -> Unit)?, close: () -> Unit): LiveOverlay? =
            DeviceHub.service.value?.let { LiveOverlay(it, command, listen, close) }
    }
}

private class Ink(service: AccessibilityService) : View(service) {
    private var target: Bounds? = null
    private val density = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(240, 85, 43)
        strokeWidth = 3f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun mark(bounds: Bounds?) {
        target = bounds
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val b = target ?: return
        val offset = IntArray(2).also(::getLocationOnScreen)
        canvas.translate(-offset[0].toFloat(), -offset[1].toFloat())
        val r = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        r.inset(-3 * density, -3 * density)
        brush.style = Paint.Style.FILL
        brush.alpha = 32
        canvas.drawOval(r, brush)
        brush.style = Paint.Style.STROKE
        brush.alpha = 255
        canvas.drawOval(r, brush)
        val dir = if (r.centerX() > width / 2) 1 else -1
        val x = (if (dir == 1) r.left else r.right) - dir * density * 6
        val y = r.centerY()
        canvas.drawLine(x - dir * 36 * density, y, x, y, brush)
        for (dy in listOf(-9, 9)) canvas.drawLine(x - dir * 10 * density, y + dy * density, x, y, brush)
    }
}
