package com.konglong.kbot.core.live

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationGate
import com.konglong.kbot.core.screen.*
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolRegistry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** 真屏只允许系统设置里的单个开关，既不猜坐标也不点击相邻标签。 */
object DarkTheme {
    const val PACKAGE = "com.android.settings"
    private val labels = setOf("深色主题", "深色模式", "暗色模式", "夜间模式", "dark theme", "dark mode")
    fun matches(text: String?, description: String?) =
        listOfNotNull(text, description).any { it.trim().lowercase() in labels }

    fun node(s: ScreenSnapshot): UiNode? {
        if (s.packageName != PACKAGE || s.target != DisplayTarget.Main) return null
        return s.nodes.singleOrNull { it.checkable && matches(it.text, it.contentDescription) }
            ?.takeIf { it.clickable && it.enabled && it.bounds.width > 0 && it.bounds.height > 0 }
    }

    fun anchor(n: UiNode) = SwitchAnchor(n.bounds, "${n.resourceId}:${n.className}:${n.contentDescription}:${n.text}", n.checked)
}

/** 最后一跳只允许通过已复核的原生控件执行，禁用通用手势回退。 */
interface SettingsAccess {
    val changes: StateFlow<Long>
    suspend fun read(): ScreenSnapshot
    suspend fun click(snapshot: ScreenSnapshot, node: UiNode, beforeDispatch: () -> Unit): ActionOutcome
}

class SettingsTarget(
    private val access: SettingsAccess,
    private val arbiter: DisplayArbiter,
    private val tools: ToolRegistry,
    trace: (String) -> Unit = {},
) : LiveTarget {
    private val context = ScreenContextEngine(access.changes, trace)
    private val owner = "live-${UUID.randomUUID()}"

    override suspend fun locate() = onMainScreen { DarkTheme.node(access.read())?.let(DarkTheme::anchor) }

    override suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean = onMainScreen {
        val first = DarkTheme.node(access.read()) ?: return@onMainScreen false
        if (DarkTheme.anchor(first) != anchor) return@onMainScreen false
        val guarded = object : VerifiedScreenController {
            private var dispatchedAt: Long? = null
            override suspend fun awaitVerifiedScreen(): ScreenSnapshot? {
                val revision = dispatchedAt ?: return null
                return context.awaitVerified(revision, access::read) { sample ->
                    DarkTheme.node(sample)?.let(DarkTheme::anchor) == anchor.copy(enabled = !anchor.enabled)
                }
            }
            private var last: ScreenSnapshot? = null
            override val target = DisplayTarget.Main
            override suspend fun screenshot() = null
            override suspend fun read() = access.read().also { last = it }
            override suspend fun perform(action: ScreenAction): ActionOutcome {
                val snapshot = checkNotNull(last)
                val node = DarkTheme.node(snapshot) ?: return ActionOutcome(false)
                if (action != ScreenAction.TapNode(node.id) || DarkTheme.anchor(node) != anchor) return ActionOutcome(false)
                currentCoroutineContext().ensureActive()
                return access.click(snapshot, node) {
                    dispatchedAt = context.revision
                    beforeDispatch()
                }
            }
        }
        val ctx = object : ToolContext {
            override val sessionId = owner
            override val botId = owner
            override val confirmations = ConfirmationGate { ConfirmationDecision.DENIED }
            override suspend fun screen() = guarded
        }
        val tool = checkNotNull(tools[TAP])
        val input = buildJsonObject { put("node_id", first.id) }
        !tool.execute(ToolCall(UUID.randomUUID().toString(), TAP, input), ctx).isError
    } ?: false

    /** 不在其他任务后面排长队，避免对用户已离开的页面操作。 */
    private suspend fun <T> onMainScreen(block: suspend () -> T): T? {
        var lease: DisplayLease? = null
        try {
            withTimeoutOrNull(LEASE_WAIT_MS) { lease = arbiter.acquire(DisplayTarget.Main, owner) }
            return if (lease == null) null else block()
        } finally {
            lease?.release()
        }
    }

    private companion object {
        const val TAP = "tap"
        const val LEASE_WAIT_MS = 350L
    }
}
