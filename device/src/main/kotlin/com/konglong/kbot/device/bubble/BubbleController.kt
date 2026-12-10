package com.konglong.kbot.device.bubble

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.ObjectAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive
import com.konglong.kbot.device.DeviceHub
import com.konglong.kbot.device.R
import com.konglong.kbot.device.overlay.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 常驻悬浮球。用无障碍服务的 TYPE_ACCESSIBILITY_OVERLAY 窗口，不需要悬浮窗权限。
 *
 * 窗口只有一个，在两种形态之间切换：
 * - 收起：球（有任务时旁边带一条说明和「停止」），窗口只有球那么大，不抢焦点、不拦截别处的触摸；
 *   可以拖动，松手贴边。
 * - 展开：底部居中的小面板。平时也不抢焦点；点输入框时才临时拿焦点弹键盘，发完或收起就放掉。
 *
 * 球显示时悬浮进度条让位（见 [BubbleHub.visible]）：进度并进球旁边的说明条里。
 * 这个窗口是无障碍叠加层类型，读屏时本来就不会被当成应用窗口读进去。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class BubbleController(private val service: AccessibilityService) : PanelActions {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val settings = BubbleSettings.get(service)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val density = service.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(service).scaledTouchSlop

    private var bridge: BubbleBridge? = null
    private var sessions: List<BubbleSession> = emptyList()
    private var bots: List<BubbleBot> = emptyList()
    private var statuses: List<SessionStatus> = emptyList()

    private var root: BubbleRoot? = null
    private var lp: WindowManager.LayoutParams? = null
    private var ballRow: LinearLayout? = null
    private var ball: TextView? = null
    private var caption: LinearLayout? = null
    private var captionText: TextView? = null
    private var panel: BubblePanel? = null
    private var pulse: Animator? = null

    private var expanded = false
    private val drag = BallDrag(touchSlop)
    private val dragging get() = drag.dragging
    private var wasBusy = false
    private var panelAtTop = false
    private var passThrough = false
    private var justSent = false
    private var windowFocusable = false
    private var pendingEdit: EditText? = null
    private var side = if (settings.dockRight) DockSide.RIGHT else DockSide.LEFT

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root?.post { if (expanded) applyExpandedWidth() else applyDock() }
        }
        override fun onLowMemory() {}
    }

    fun start() {
        service.registerComponentCallbacks(configCallbacks)
        BubbleHub.yielder = ::yieldFor
        scope.launch {
            combine(BubbleHub.bridge, settings.enabled) { b, on -> if (on) b else null }
                .distinctUntilChanged()
                .collectLatest { b ->
                    if (b == null) {
                        hide()
                        return@collectLatest
                    }
                    bridge = b
                    show()
                    try {
                        coroutineScope {
                            launch { b.activeSessions.collect { sessions = it; onData() } }
                            launch { b.availableBots.collect { bots = it; onData() } }
                            launch { DeviceHub.statuses.collect { statuses = it; onData() } }
                        }
                    } finally {
                        hide()
                    }
                }
        }
    }

    fun dispose() {
        if (BubbleHub.yielder != null) BubbleHub.yielder = null
        runCatching { service.unregisterComponentCallbacks(configCallbacks) }
        hide()
        scope.cancel()
    }

    // ---- 窗口 ----

    private fun show() {
        if (root != null) return
        val r = BubbleRoot(service)
        root = r

        val b = TextView(service).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            contentDescription = service.getString(R.string.bubble_a11y_ball)
            elevation = dp(4).toFloat()
        }
        ball = b
        enableDrag(b)

        val cText = TextView(service).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxWidth = dp(190)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { expand() }
        }
        captionText = cText
        val stopBtn = TextView(service).apply {
            text = service.getString(R.string.bubble_stop)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply { setColor(Color.rgb(0xD9, 0x3F, 0x3F)); cornerRadius = dp(14).toFloat() }
            setOnClickListener { sessions.filter { it.state.isActive }.forEach { stop(it.sessionId) } }
        }
        val cap = LinearLayout(service).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply { setColor(Color.argb(0xE0, 0x20, 0x22, 0x28)); cornerRadius = dp(18).toFloat() }
            visibility = View.GONE
            addView(cText)
            addView(stopBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        caption = cap

        val row = LinearLayout(service).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addOnLayoutChangeListener { _, l, _, rr, _, ol, _, or2, _ ->
            // 说明条出现或消失会改变宽度，贴右边时要跟着挪，球才不会离开屏幕边缘
            if (!dragging && !expanded && (rr - l) != (or2 - ol)) applyDock()
        }
        ballRow = row
        arrangeRow()

        panel = BubblePanel(service, this) { block -> scope.launch { block() } }

        val params = collapsedParams()
        lp = params
        r.addView(row)
        wm.addView(r, params)
        BubbleHub.visible.value = true
        onData()
        r.post { applyDock() }
    }

    private fun hide() {
        pulse?.cancel()
        pulse = null
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        lp = null
        ballRow = null; ball = null; caption = null; captionText = null; panel = null
        expanded = false
        drag.cancel()
        windowFocusable = false
        wasBusy = false
        justSent = false
        passThrough = false
        BubbleHub.visible.value = false
    }

    private fun collapsedParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        FLAGS_COLLAPSED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "kbot-bubble"
    }

    // ---- 数据 → 界面 ----

    private fun onData() {
        renderBall()
        if (expanded) panel?.update(sessions, bots, statuses)
        autoCollapseIfBusy()
    }

    /** 任务一动手就把面板收成球，别盖住它要操作的屏幕；之后用户手动展开的面板会贴到顶部、压矮（见 [expand]）。 */
    private fun autoCollapseIfBusy() {
        val busy = PanelPolicy.busy(sessions)
        val collapse = PanelPolicy.shouldAutoCollapse(wasBusy, busy, expanded, typing = windowFocusable, justSent = justSent)
        wasBusy = busy
        if (collapse) {
            justSent = false
            doCollapse()
        } else {
            if (!busy) justSent = false
            // 面板展开着时任务开始/结束动手，摆放跟着变（用户正在打字就不打断，等下一次）
            if (expanded && !windowFocusable && PanelPolicy.atTop(busy) != panelAtTop) placePanel()
        }
    }

    private fun renderBall() {
        val b = ball ?: return
        val summary = BubbleSummary.of(sessions)
        b.text = summary.badge.ifEmpty { "k" }
        val (fill, text) = when {
            summary.needsAttention -> AMBER to Color.rgb(0x2A, 0x1F, 0x00)
            summary.active > 0 -> ACCENT to Color.WHITE
            else -> IDLE to Color.WHITE
        }
        b.setTextColor(text)
        b.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
        val size = dp(BALL_DP)
        if (b.layoutParams?.width != size) b.layoutParams = LinearLayout.LayoutParams(size, size)
        // 球在最边上，从它上面横着拖不能被系统的返回手势抢走
        b.systemGestureExclusionRects = listOf(Rect(0, 0, size, size))

        pulse?.cancel()
        pulse = null
        b.alpha = if (summary.active > 0) 1f else 0.7f
        if (summary.active > 0 && !expanded) {
            pulse = ObjectAnimator.ofFloat(b, View.ALPHA, 1f, if (summary.needsAttention) 0.45f else 0.7f).apply {
                duration = if (summary.needsAttention) 500 else 900
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.REVERSE
                interpolator = LinearInterpolator()
                start()
            }
        }

        val cap = caption ?: return
        val text2 = captionOf(summary)
        captionText?.text = text2
        cap.visibility = if (text2.isNotEmpty() && !dragging && !expanded) View.VISIBLE else View.GONE
    }

    /** 说明条上的一句话：有人等确认优先；否则是第一个在跑的任务做到哪一步。 */
    private fun captionOf(summary: BubbleSummary): String {
        val first = sessions.firstOrNull { it.state.isActive } ?: return ""
        val name = first.botName.ifBlank { service.getString(R.string.bubble_unknown_bot) }
        if (summary.needsAttention) return service.getString(R.string.bubble_caption_awaiting, name)
        if (summary.active > 1) return service.getString(R.string.bubble_caption_more, name, summary.active)
        val st = statuses.firstOrNull { it.sessionId == first.sessionId }
        return when {
            st?.queued == true -> "$name · ${service.getString(R.string.bubble_queued)}"
            st != null && st.step > 0 -> {
                val step = service.getString(R.string.bubble_step, st.step, st.maxSteps)
                if (first.note.isNotBlank()) "$name · $step · ${first.note}" else "$name · $step"
            }
            else -> "$name · ${service.getString(R.string.bubble_preparing)}"
        }
    }

    /** 球贴左边时说明条在右边，贴右边时在左边。 */
    private fun arrangeRow() {
        val row = ballRow ?: return
        val b = ball ?: return
        val cap = caption ?: return
        row.removeAllViews()
        val gap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        if (side == DockSide.RIGHT) {
            row.addView(cap, gap.apply { marginEnd = dp(6) })
            row.addView(b)
        } else {
            row.addView(b)
            row.addView(cap, gap.apply { marginStart = dp(6) })
        }
    }

    // ---- 位置 ----

    private fun screenBounds(): Rect = wm.currentWindowMetrics.bounds

    private fun systemInsets() = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())

    private fun applyDock() {
        val r = root ?: return
        val params = lp ?: return
        if (expanded) return
        val row = ballRow ?: return
        val screen = screenBounds()
        val ins = systemInsets()
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = row.measuredWidth
        val h = row.measuredHeight
        val y = (settings.yFraction * screen.height()).toInt()
        val snapped = EdgeSnap.snap(if (side == DockSide.LEFT) 0 else screen.width(), y, w, h, screen.width(), ins.top, screen.height() - ins.bottom, dp(EDGE_GAP_DP))
        if (params.x != snapped.x || params.y != snapped.y) {
            params.x = snapped.x
            params.y = snapped.y
            pushLayout()
        }
    }

    private fun enableDrag(v: View) {
        v.setOnTouchListener { view, e ->
            val params = lp ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 球在屏幕上的位置 = 窗口位置 + 球在窗口里的偏移（说明条在左边时偏移不为 0）
                    drag.down(e.rawX, e.rawY, params.x + view.left, params.y + view.top)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val wasDragging = drag.dragging
                    if (drag.move(e.rawX, e.rawY)) {
                        if (!wasDragging) {
                            // 开始拖：收起说明条，窗口缩成球那么大，窗口左上角就是球的左上角
                            caption?.visibility = View.GONE
                            pulse?.cancel()
                            ball?.alpha = 1f
                        }
                        moveBallTo(drag.position)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    when (drag.up()) {
                        BallDrag.End.DROP -> finishDrag()
                        BallDrag.End.TAP -> expand()
                        BallDrag.End.NONE -> Unit
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (drag.cancel() == BallDrag.End.DROP) finishDrag()
                    true
                }
                else -> true
            }
        }
    }

    private fun moveBallTo(target: BallPoint) {
        val params = lp ?: return
        val screen = screenBounds()
        val ins = systemInsets()
        val size = dp(BALL_DP)
        val p = EdgeSnap.clamp(target.x, target.y, size, size, screen.width(), ins.top, screen.height() - ins.bottom)
        params.x = p.x
        params.y = p.y
        pushLayout()
    }

    private fun finishDrag() {
        val params = lp ?: return
        val screen = screenBounds()
        val ins = systemInsets()
        val size = dp(BALL_DP)
        val snapped = EdgeSnap.snap(params.x, params.y, size, size, screen.width(), ins.top, screen.height() - ins.bottom, dp(EDGE_GAP_DP))
        side = snapped.side
        settings.dockRight = side == DockSide.RIGHT
        settings.yFraction = snapped.y.toFloat() / screen.height()
        arrangeRow()
        renderBall()
        root?.post { applyDock() }
    }

    /** 把 [lp] 推给系统。失败不能悄悄吞掉，不然拖了没反应也没人知道为什么。 */
    private fun pushLayout() {
        val r = root ?: return
        val params = lp ?: return
        try {
            wm.updateViewLayout(r, params)
        } catch (e: RuntimeException) {
            Log.w(TAG, "更新悬浮窗位置失败", e)
        }
    }

    // ---- 展开 / 收起 ----

    private fun expand() {
        if (expanded) return
        val r = root ?: return
        val params = lp ?: return
        val p = panel ?: return
        expanded = true
        pulse?.cancel()
        r.removeAllViews()
        r.addView(p)
        params.apply {
            flags = FLAGS_EXPANDED
            x = 0
            y = dp(PANEL_MARGIN_DP)
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        placePanel()
        p.update(sessions, bots, statuses)
        windowFocusable = false
    }

    /** 面板摆在哪：平时在底部；有任务在动手时贴到顶部并压矮，不挡它要点的地方。 */
    private fun placePanel() {
        val params = lp ?: return
        val busy = PanelPolicy.busy(sessions)
        panelAtTop = PanelPolicy.atTop(busy)
        params.gravity = (if (panelAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        panel?.setListMaxHeight(PanelPolicy.listMaxHeight(screenBounds().height(), busy))
        applyExpandedWidth()
    }

    private fun applyExpandedWidth() {
        val r = root ?: return
        val params = lp ?: return
        params.width = minOf(screenBounds().width() - dp(24), dp(360))
        runCatching { wm.updateViewLayout(r, params) }
    }

    private fun doCollapse() {
        if (!expanded) return
        val r = root ?: return
        val params = lp ?: return
        releaseKeyboard()
        panel?.onCollapsed()
        expanded = false
        passThrough = false
        r.removeAllViews()
        r.addView(ballRow)
        params.apply {
            flags = FLAGS_COLLAPSED
            width = WindowManager.LayoutParams.WRAP_CONTENT
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
        }
        runCatching { wm.updateViewLayout(r, params) }
        renderBall()
        r.post { applyDock() }
    }

    // ---- PanelActions ----

    override fun collapse() = doCollapse()

    override fun stop(sessionId: String) {
        bridge?.stop(sessionId)
    }

    override fun resolve(requestId: String, approved: Boolean) {
        bridge?.resolveConfirmation(requestId, approved)
    }

    override fun open(sessionId: String) {
        bridge?.openInApp(sessionId)
        doCollapse()
    }

    override suspend fun send(target: BubbleTarget, text: String): String? {
        val b = bridge ?: return service.getString(R.string.bubble_send_failed)
        return try {
            when (target) {
                is BubbleTarget.Continue ->
                    if (b.send(target.session.sessionId, text)) null else service.getString(R.string.bubble_send_busy)
                is BubbleTarget.NewChat ->
                    if (b.startNew(target.bot.botId, text) != null) null else service.getString(R.string.bubble_send_failed)
            }.also { if (it == null) afterSent() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            service.getString(R.string.bubble_send_failed)
        }
    }

    /** 从面板发出了一句话：任务多半马上要动手，先把面板收起来让出屏幕。 */
    private fun afterSent() {
        justSent = true
        autoCollapseIfBusy()
    }

    /**
     * 智能体要在主屏点 (x, y) 之前调用：如果这一点落在悬浮窗里，先收起面板；
     * 收起后球和说明条还盖着这一点的话，让触摸短暂穿过去。
     */
    fun yieldFor(x: Int, y: Int) {
        val r = root ?: return
        val rect = windowRect() ?: return
        if (!PanelPolicy.covers(rect, x, y)) return
        if (expanded) doCollapse()
        val after = windowRect() ?: return
        if (PanelPolicy.covers(after, x, y)) {
            val params = lp ?: return
            passThrough = true
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            pushLayout()
            r.postDelayed({ endPassThrough() }, PASS_THROUGH_MILLIS)
        }
    }

    private fun endPassThrough() {
        if (!passThrough) return
        passThrough = false
        val params = lp ?: return
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        pushLayout()
    }

    /** 悬浮窗此刻占的屏幕矩形（左上右下）。 */
    private fun windowRect(): IntArray? {
        val params = lp ?: return null
        val screen = screenBounds()
        val view = (if (expanded) panel else ballRow) ?: return null
        view.measure(
            View.MeasureSpec.makeMeasureSpec(if (expanded) params.width else screen.width(), if (expanded) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screen.height(), View.MeasureSpec.AT_MOST),
        )
        val w = view.measuredWidth
        val h = view.measuredHeight
        return if (expanded) {
            PanelPolicy.expandedRect(screen.width(), screen.height(), w, h, params.y, panelAtTop, systemInsets().top)
        } else {
            intArrayOf(params.x, params.y, params.x + w, params.y + h)
        }
    }

    override fun requestKeyboard(edit: EditText) {
        val r = root ?: return
        val params = lp ?: return
        pendingEdit = edit
        if (!windowFocusable) {
            windowFocusable = true
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            runCatching { wm.updateViewLayout(r, params) }
        }
        // 窗口拿到焦点、输入法把这个输入框认作「正在输入」都是异步的，没成功就隔一会儿再试几次
        for (delay in KEYBOARD_RETRY_MILLIS) edit.postDelayed({ showPendingKeyboard() }, delay)
    }

    private fun showPendingKeyboard() {
        val r = root ?: return
        val edit = pendingEdit ?: return
        if (!r.hasWindowFocus()) return
        edit.requestFocus()
        val shown = service.getSystemService(InputMethodManager::class.java)?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) == true
        if (shown) pendingEdit = null
    }

    override fun releaseKeyboard() {
        val r = root ?: return
        val params = lp ?: return
        if (!windowFocusable) return
        windowFocusable = false
        pendingEdit = null
        service.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(r.windowToken, 0)
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm.updateViewLayout(r, params) }
    }

    /** 窗口根：返回键先收键盘，再收面板；点到别处窗口失去焦点时把焦点还给下面的应用。 */
    private inner class BubbleRoot(context: Context) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && expanded) {
                if (event.action == KeyEvent.ACTION_UP) {
                    if (windowFocusable) releaseKeyboard() else doCollapse()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus && windowFocusable) releaseKeyboard()
            if (hasWindowFocus) showPendingKeyboard()
        }
    }

    private fun dp(v: Int) = (v * density).toInt()

    private companion object {
        const val TAG = "KbotBubble"
        const val BALL_DP = 52
        const val EDGE_GAP_DP = 12
        const val PANEL_MARGIN_DP = 12
        const val PASS_THROUGH_MILLIS = 700L
        val KEYBOARD_RETRY_MILLIS = longArrayOf(0, 80, 200, 400, 800)
        val IDLE = Color.rgb(0x3A, 0x3F, 0x4B)
        val ACCENT = Color.rgb(0xD9, 0x50, 0x2F)
        val AMBER = Color.rgb(0xFF, 0xC8, 0x57)

        // 收起：不抢焦点、不拦截球之外的触摸，坐标按整个屏幕算，球可以贴到最边上
        const val FLAGS_COLLAPSED = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        // 展开：平时同样不抢焦点；打字时 requestKeyboard 临时去掉 NOT_FOCUSABLE
        const val FLAGS_EXPANDED = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
    }
}
