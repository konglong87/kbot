package com.konglong.kbot.core.model.fake

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ModelResponse
import com.konglong.kbot.core.model.ModelStreamEvent
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.model.StopReason
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 演示用的假模型：没有 API Key 时也能把「操作手机」这条链路跑通。只听得懂一种句式：
 *
 *   打开设置，点「显示」，把「深色主题」打开
 *
 * - 「打开 xx」里的 xx 是要打开的应用（常见应用名会换成包名，也可以直接写包名）；
 * - 「」里的词按顺序逐个点；最后一个如果说了「打开 / 关掉」，就当成开关，先看状态再决定点不点；
 * - 当前屏幕上找不到要点的词就往下滚，最多滚 3 次。
 *
 * 它不记状态，每次都从对话历史里推断进行到哪一步，所以停止、重启后接着发「继续」也能接上。
 * 不会调手机工具的对话，就用 bot 的口吻回一句固定的话。
 */
class DemoModelProvider : ModelProvider {
    override val kind = ProviderKind.FAKE

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val reply = decide(request)
        val text = reply.content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }
        // 按小段吐字，模拟流式。
        text.chunked(6).forEach { emit(ModelStreamEvent.TextDelta(it)) }
        reply.content.filterIsInstance<ContentBlock.ToolUse>().forEach { emit(ModelStreamEvent.ToolUseStarted(it.id, it.name)) }
        val stop = if (reply.toolUses.isEmpty()) StopReason.END_TURN else StopReason.TOOL_USE
        emit(ModelStreamEvent.Completed(ModelResponse(reply, stop)))
    }

    internal fun decide(request: ModelRequest): ChatMessage {
        val turnStart = request.messages.indexOfLast { m -> m.role == Role.USER && m.content.none { it is ContentBlock.ToolResult } }
        if (turnStart < 0) return say("你好呀，我是演示模式，试试对我说：打开设置，点「显示」，把「深色主题」打开。")
        val instruction = request.messages[turnStart].text
        val plan = DemoPlan.parse(instruction)
        val toolNames = request.tools.map { it.name }.toSet()
        if (plan == null || "tap" !in toolNames) {
            return say("（演示模式）收到：「${instruction.take(40)}」。我现在只会按「打开设置，点「显示」，把「深色主题」打开」这种句式操作手机。")
        }

        val turn = request.messages.drop(turnStart + 1)
        val calls = turn.flatMap { it.toolUses }
        val results = turn.flatMap { m -> m.content.filterIsInstance<ContentBlock.ToolResult>() }.associateBy { it.toolUseId }
        fun ok(c: ContentBlock.ToolUse) = results[c.id]?.isError == false
        val step = calls.size

        if (plan.app != null && calls.none { it.name == "open_app" && ok(it) }) {
            if (calls.count { it.name == "open_app" } >= 2) return say("打不开「${plan.app}」，先停下了。")
            return act(step, "好的，我先打开${plan.app}。", "open_app", "package_name" to plan.packageName!!)
        }

        val screen = latestScreen(turn, results)
            ?: return act(step, "我看一眼屏幕。", "read_screen")

        val done = calls.count { it.name == "tap" && ok(it) }
        if (done >= plan.labels.size) {
            val last = plan.labels.lastOrNull()
            if (plan.switchOn != null && last != null) {
                // 点完开关界面可能还在变（比如换主题），重新读一次再下结论
                if (calls.lastOrNull()?.name != "read_screen") return act(step, "我再看一眼确认。", "read_screen")
                val state = DemoScreen.find(screen, last)?.state
                val want = if (plan.switchOn) "开" else "关"
                return if (state == want) say("搞定！「$last」已经${if (plan.switchOn) "打开" else "关掉"}了。")
                else say("我点过「$last」了，但现在看到的状态是「${state ?: "看不出来"}」，你帮我确认一下？")
            }
            return say("搞定，都点完了。")
        }

        val label = plan.labels[done]
        val target = DemoScreen.find(screen, label)
        if (target == null) {
            val scrolls = calls.drop(lastTapIndex(calls, ::ok) + 1).count { it.name == "scroll" }
            if (scrolls >= 3) return say("翻了好几屏也没找到「$label」，先停下了。")
            return act(step, "没看到「$label」，往下翻翻。", "scroll", "direction" to "down")
        }
        val isLast = done == plan.labels.lastIndex
        if (isLast && plan.switchOn != null && target.state == (if (plan.switchOn) "开" else "关")) {
            return say("「$label」本来就是${target.state}着的，不用动。")
        }
        return act(step, "点「$label」。", "tap", "node_id" to target.id)
    }

    private fun lastTapIndex(calls: List<ContentBlock.ToolUse>, ok: (ContentBlock.ToolUse) -> Boolean) =
        calls.indexOfLast { it.name == "tap" && ok(it) }

    /** 本轮最近一次带屏幕内容的工具结果。 */
    private fun latestScreen(turn: List<ChatMessage>, results: Map<String, ContentBlock.ToolResult>): String? {
        val calls = turn.flatMap { it.toolUses }
        for (c in calls.asReversed()) {
            val r = results[c.id] ?: continue
            val text = r.content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }
            if (c.name == "read_screen" && !r.isError) return text
            val idx = text.indexOf("当前屏幕：")
            if (idx >= 0) return text.substring(idx)
        }
        return null
    }

    private fun say(text: String) = ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text)))

    private fun act(step: Int, text: String, tool: String, vararg args: Pair<String, Any>): ChatMessage {
        val input = buildJsonObject {
            for ((k, v) in args) put(k, if (v is Int) JsonPrimitive(v) else JsonPrimitive(v.toString()))
        }
        return ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text(text), ContentBlock.ToolUse("demo_${step}_$tool", tool, input)))
    }
}

/** 从指令里解析出的计划。 */
internal data class DemoPlan(val app: String?, val packageName: String?, val labels: List<String>, val switchOn: Boolean?) {
    companion object {
        private val KNOWN_APPS = mapOf(
            "设置" to "com.android.settings",
            "系统设置" to "com.android.settings",
            "Settings" to "com.android.settings",
            "时钟" to "com.google.android.deskclock",
            "日历" to "com.google.android.calendar",
            "通讯录" to "com.google.android.contacts",
            "联系人" to "com.google.android.contacts",
        )
        private val QUOTED = Regex("[「“\"]([^」”\"]+)[」”\"]")
        private val OPEN_APP = Regex("打开\\s*([A-Za-z0-9_.]+|[\\p{IsHan}A-Za-z]{1,8}?)(?=[，,。\\s]|$)")

        fun parse(text: String): DemoPlan? {
            val labels = QUOTED.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
            val app = OPEN_APP.find(text.replace(QUOTED, ""))?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            if (labels.isEmpty() && app == null) return null
            val pkg = app?.let { KNOWN_APPS[it] ?: it.takeIf { a -> '.' in a } }
            if (app != null && pkg == null && labels.isEmpty()) return null
            val tail = text.substringAfterLast(labels.lastOrNull() ?: "\u0000", "")
            val switchOn = when {
                labels.isEmpty() -> null
                Regex("(打开|开启|开起来|打开它)").containsMatchIn(tail) -> true
                Regex("(关掉|关闭|关上|关了)").containsMatchIn(tail) -> false
                else -> null
            }
            return DemoPlan(app.takeIf { pkg != null }, pkg, labels, switchOn)
        }
    }
}

/** 解析读屏文字里的一行：#编号 类型 "文字" [状态] @x,y。 */
internal object DemoScreen {
    data class Hit(val id: Int, val type: String, val label: String, val state: String?)

    private val LINE = Regex("^#(\\d+)\\s+(\\S+)(?:\\s+\"([^\"]*)\")?(?:\\s+\\[([^\\]]*)])?")

    fun find(screen: String, label: String): Hit? {
        val hits = screen.lineSequence().mapNotNull { line ->
            val m = LINE.find(line.trim()) ?: return@mapNotNull null
            val state = m.groupValues[4].split(',').map { it.trim() }.firstOrNull { it == "开" || it == "关" }
            Hit(m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3], state)
        }.filter { it.label.contains(label, ignoreCase = true) }.toList()
        // 优先：带开关状态的 > 文字完全相同的 > 其余
        return hits.firstOrNull { it.state != null } ?: hits.firstOrNull { it.label.equals(label, true) } ?: hits.firstOrNull()
    }
}
