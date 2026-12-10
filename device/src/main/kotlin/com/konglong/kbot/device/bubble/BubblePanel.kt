package com.konglong.kbot.device.bubble

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.isActive
import com.konglong.kbot.device.R
import com.konglong.kbot.device.overlay.SessionStatus

/** 面板对外的操作，由 [BubbleController] 接。 */
internal interface PanelActions {
    fun collapse()
    fun stop(sessionId: String)
    fun resolve(requestId: String, approved: Boolean)
    fun open(sessionId: String)
    /** 发送；返回错误提示，成功返回 null。 */
    suspend fun send(target: BubbleTarget, text: String): String?
    /** 输入框要打字了：窗口需要能拿到焦点。 */
    fun requestKeyboard(edit: EditText)
    fun releaseKeyboard()
}

/**
 * 点开球之后的小面板：活跃 session 列表 + 底部输入框。纯 View 搭的（悬浮窗里不起 Compose）。
 * 数据变化时只重画列表，不碰输入框，免得打字被打断。
 */
internal class BubblePanel(
    context: Context,
    private val actions: PanelActions,
    private val launchSend: (suspend () -> Unit) -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = CappedScrollView(context)
    private val countText = label(13f, SECONDARY)
    private val targetChip = label(12f, ACCENT)
    private val edit = EditText(context)
    private val sendButton = pill(context.getString(R.string.bubble_send), ACCENT, Color.WHITE)
    private val notice = label(12f, Color.rgb(0xFF, 0xB4, 0xA8))

    private var sessions: List<BubbleSession> = emptyList()
    private var statuses: Map<String, SessionStatus> = emptyMap()
    private var options: List<BubbleTarget> = emptyList()
    private var selectedKey: String? = null
    private var sending = false

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.argb(0xF2, 0x20, 0x22, 0x28))
            cornerRadius = dp(18).toFloat()
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(15f, Color.WHITE, bold = true).apply { text = context.getString(R.string.bubble_panel_title) })
        header.addView(countText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        header.addView(pill(context.getString(R.string.bubble_collapse), Color.argb(0x33, 0xFF, 0xFF, 0xFF), Color.WHITE).apply {
            setOnClickListener { actions.collapse() }
        })
        addView(header)

        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        targetChip.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, dp(4))
            setOnClickListener {
                selectedKey = BubbleTargets.next(options, BubbleTargets.resolve(options, selectedKey))?.key
                renderTarget()
            }
        }
        addView(targetChip)

        edit.apply {
            hint = context.getString(R.string.bubble_input_hint)
            setHintTextColor(SECONDARY)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(0x26, 0xFF, 0xFF, 0xFF))
                cornerRadius = dp(16).toFloat()
            }
            // 窗口平时不抢焦点，点输入框时才让窗口能拿到焦点、弹出键盘
            setOnTouchListener { v, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) actions.requestKeyboard(this)
                v.onTouchEvent(e)
            }
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEND) submit()
                true
            }
        }
        val inputRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        inputRow.addView(edit, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        inputRow.addView(sendButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        addView(inputRow)
        sendButton.setOnClickListener { submit() }
        addView(notice)
        notice.visibility = GONE
    }

    /** 列表区最高多少像素，超过就在里面滚动，免得面板长到盖住大半个屏幕。 */
    fun setListMaxHeight(px: Int) {
        scroll.maxHeightPx = px
    }

    /** 面板收起时清掉输入框焦点和提示。 */
    fun onCollapsed() {
        edit.clearFocus()
        notice.visibility = GONE
    }

    fun update(sessions: List<BubbleSession>, bots: List<BubbleBot>, statuses: List<SessionStatus>) {
        this.sessions = sessions
        this.statuses = statuses.associateBy { it.sessionId }
        options = BubbleTargets.options(sessions, bots)
        val summary = BubbleSummary.of(sessions)
        countText.text = if (summary.active > 0) context.getString(R.string.bubble_panel_count, summary.active) else ""
        renderList()
        renderTarget()
    }

    private fun renderTarget() {
        val target = BubbleTargets.resolve(options, selectedKey)
        targetChip.text = when (target) {
            is BubbleTarget.Continue -> context.getString(R.string.bubble_target_continue, target.session.botName.ifBlank { context.getString(R.string.bubble_unknown_bot) }, target.session.title)
            is BubbleTarget.NewChat -> context.getString(R.string.bubble_target_new, target.bot.name)
            null -> context.getString(R.string.bubble_target_none)
        }
        sendButton.alpha = if (target == null) 0.4f else 1f
    }

    private fun renderList() {
        list.removeAllViews()
        if (sessions.isEmpty()) {
            list.addView(label(13f, SECONDARY).apply {
                text = context.getString(R.string.bubble_empty)
                setPadding(0, dp(8), 0, dp(8))
            })
            return
        }
        for (s in sessions) list.addView(row(s))
    }

    private fun row(s: BubbleSession): View {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            setOnClickListener { actions.open(s.sessionId) }
        }
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(avatar(s.avatar, 30))
        val names = LinearLayout(context).apply { orientation = VERTICAL }
        names.addView(label(13f, Color.WHITE, bold = true).apply {
            text = s.botName.ifBlank { context.getString(R.string.bubble_unknown_bot) }
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        names.addView(label(11f, SECONDARY).apply { text = s.title; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        top.addView(names, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        top.addView(label(11f, stateColor(s.state)).apply { text = stateName(s.state) })
        box.addView(top)

        val detail = detailText(s)
        if (detail.isNotBlank()) {
            box.addView(label(12f, Color.rgb(0xDD, 0xDF, 0xE6)).apply {
                text = detail; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (s.state == SessionState.AWAITING_CONFIRMATION) {
            box.addView(label(12f, AMBER).apply {
                text = s.pendingConfirmation ?: context.getString(R.string.bubble_confirm_lost)
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (s.state.isActive) {
            val buttons = LinearLayout(context).apply { setPadding(0, dp(6), 0, 0) }
            val id = s.pendingConfirmationId
            if (s.state == SessionState.AWAITING_CONFIRMATION && id != null) {
                buttons.addView(pill(context.getString(R.string.bubble_approve), ACCENT, Color.WHITE).apply { setOnClickListener { actions.resolve(id, true) } })
                buttons.addView(
                    pill(context.getString(R.string.bubble_deny), Color.argb(0x33, 0xFF, 0xFF, 0xFF), Color.WHITE).apply { setOnClickListener { actions.resolve(id, false) } },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) },
                )
            }
            buttons.addView(
                pill(context.getString(R.string.bubble_stop), Color.rgb(0xD9, 0x3F, 0x3F), Color.WHITE).apply { setOnClickListener { actions.stop(s.sessionId) } },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) },
            )
            box.addView(buttons)
        }
        return box
    }

    /** 一句话说清它在干什么：排队、第几步加备注，或者结束后的最近一句话。 */
    private fun detailText(s: BubbleSession): String {
        if (!s.state.isActive) return s.note
        val st = statuses[s.sessionId]
        return when {
            st?.queued == true -> context.getString(R.string.bubble_queued)
            st != null && st.step > 0 && s.note.isNotBlank() -> context.getString(R.string.bubble_step_note, st.step, st.maxSteps, s.note)
            st != null && st.step > 0 -> context.getString(R.string.bubble_step, st.step, st.maxSteps)
            s.note.isNotBlank() -> s.note
            else -> context.getString(R.string.bubble_preparing)
        }
    }

    private fun stateName(state: SessionState) = context.getString(
        when (state) {
            SessionState.RUNNING -> R.string.bubble_state_running
            SessionState.AWAITING_CONFIRMATION -> R.string.bubble_state_awaiting
            SessionState.COMPLETED -> R.string.bubble_state_completed
            SessionState.FAILED -> R.string.bubble_state_failed
            SessionState.IDLE -> R.string.bubble_state_idle
        },
    )

    private fun stateColor(state: SessionState) = when (state) {
        SessionState.RUNNING -> Color.rgb(0x7F, 0xD1, 0xD4)
        SessionState.AWAITING_CONFIRMATION -> AMBER
        SessionState.COMPLETED -> Color.rgb(0x8F, 0xD9, 0x9A)
        SessionState.FAILED -> Color.rgb(0xFF, 0xB4, 0xA8)
        SessionState.IDLE -> SECONDARY
    }

    private fun submit() {
        val target = BubbleTargets.resolve(options, selectedKey) ?: return
        val text = edit.text.toString().trim()
        if (text.isEmpty() || sending) return
        sending = true
        launchSend {
            val error = try {
                actions.send(target, text)
            } finally {
                sending = false
            }
            if (error == null) {
                edit.setText("")
                notice.visibility = GONE
                actions.releaseKeyboard()
            } else {
                notice.text = error
                notice.visibility = VISIBLE
            }
        }
    }

    // ---- 小工具 ----

    private fun dp(v: Int) = (v * density).toInt()

    private fun label(sp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun pill(text: String, bg: Int, fg: Int) = TextView(context).apply {
        this.text = text
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(14).toFloat() }
    }

    private fun avatar(avatar: Avatar, sizeDp: Int): View {
        val px = dp(sizeDp)
        return when (avatar) {
            is Avatar.Emoji -> TextView(context).apply {
                text = avatar.emoji
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeDp * 0.5f)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(avatar.backgroundArgb.toInt()) }
                layoutParams = LayoutParams(px, px)
            }
            is Avatar.Image -> ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.DKGRAY) }
                imageBitmap(avatar.localPath)?.let(::setImageBitmap)
                layoutParams = LayoutParams(px, px)
            }
        }
    }

    private fun imageBitmap(path: String) = bitmaps.get(path) ?: BitmapFactory.decodeFile(
        path,
        BitmapFactory.Options().apply { inSampleSize = 4 },
    )?.also { bitmaps.put(path, it) }

    private companion object {
        val ACCENT = Color.rgb(0xD9, 0x50, 0x2F)
        val AMBER = Color.rgb(0xFF, 0xC8, 0x57)
        val SECONDARY = Color.rgb(0xB8, 0xBC, 0xC8)
        val bitmaps = LruCache<String, android.graphics.Bitmap>(16)
    }
}

/** 高度有上限的 ScrollView：内容矮时包住内容，高了就封顶、里面滚动。 */
internal class CappedScrollView(context: Context) : ScrollView(context) {
    var maxHeightPx = Int.MAX_VALUE
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = minOf(maxHeightPx, MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: Int.MAX_VALUE)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
    }
}
