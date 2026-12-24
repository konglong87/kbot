package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.metrics.ActionProbe
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ModelAwareScreenController
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.VerifiedScreenController
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.ScrollDirection
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

private const val OWN_APP_NAME = "kbot"
private const val PAGE_CHANGED =
    "确认期间页面内容变了（或者 kbot、通知栏还挡在前面），没有执行。请重新读屏，把现在的情况告诉用户。"
private const val SELF_APP_REFUSED = "不能打开 kbot 自己。kbot 的设置和其他对话只能由用户亲手操作。"
private const val SELF_SCREEN_REFUSED = "当前屏幕是 kbot 自己的界面，不能在这里点击或输入。kbot 的设置和其他对话只能由用户亲手操作；需要的话先回桌面或打开别的应用。"

/** 参数不对，直接把话告诉模型。 */
private class ArgError(message: String) : Exception(message)

/**
 * 手机工具的实现。每个 session 记着最近一次读屏的快照：
 * 用来把 node_id 换成坐标（虚拟屏的执行器只认坐标）、给敏感识别提供上下文。
 */
internal class PhoneToolkit(
    private val classifier: SensitivityClassifier,
    private val config: PhoneToolConfig,
) {
    private val settler = ScreenSettler(config)
    private val snapshots = object : LinkedHashMap<String, ScreenSnapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ScreenSnapshot>?) = size > 32
    }

    private fun remember(sessionId: String, s: ScreenSnapshot) = synchronized(snapshots) { snapshots[sessionId] = s }
    private fun recall(sessionId: String): ScreenSnapshot? = synchronized(snapshots) { snapshots[sessionId] }

    /** 模型说的 node_id 是照着哪一屏说的。 */
    private fun known(ctx: ToolContext, screen: ScreenController): ScreenSnapshot? =
        if (screen is ModelAwareScreenController) screen.seen else recall(ctx.sessionId)

    fun tools(): List<Tool> = listOf(
        tool(
            "read_screen",
            "读取当前屏幕上能看到的内容。每行一个控件：#编号 类型 \"文字\" [状态] @中心坐标。" +
                "其他动作工具的 node_id 就是这里的编号。做任何操作前先读屏；动作之后结果里会自动带上新的屏幕内容。",
            schema(),
        ) { _, ctx ->
            val screen = ctx.screen()
            val snap = screen.read()
            remember(ctx.sessionId, snap)
            ToolResult.text(snap.modelText)
        },
        tool(
            "tap",
            "点击屏幕上的一个控件或一个坐标。优先用 node_id（来自最近一次读屏）；控件识别不出来时再用 x、y。",
            schema(props = targetProps()),
        ) { a, ctx ->
            when (val t = a.target()) {
                is Target.Node -> act(ctx, ScreenAction.TapNode(t.id)) { s -> "点击 ${NodeLabels.byId(s, t.id)?.let { NodeLabels.shortName(s, it) } ?: "#${t.id}"}" }
                is Target.Point -> act(ctx, ScreenAction.Tap(t.x, t.y)) { "点击坐标 (${t.x},${t.y})" }
            }
        },
        tool(
            "long_press",
            "长按屏幕上的一个控件或一个坐标（比如唤出菜单、进入多选）。",
            schema(props = targetProps() + ("duration_ms" to intProp("按住多久，毫秒，默认 600"))),
        ) { a, ctx ->
            val d = (a.optInt("duration_ms") ?: 600).toLong().coerceIn(300, 5000)
            val t = a.target()
            val (x, y) = when (t) {
                is Target.Point -> t.x to t.y
                is Target.Node -> {
                    val screen = ctx.screen()
                    val snap = known(ctx, screen)
                        ?: if (screen is ModelAwareScreenController) throw ArgError("还没看过现在的屏幕，请先调用 read_screen。")
                        else screen.read().also { s -> remember(ctx.sessionId, s) }
                    val n = NodeLabels.byId(snap, t.id) ?: throw ArgError("node_id ${t.id} 不在最近一次读屏里，请先调用 read_screen。")
                    n.bounds.centerX to n.bounds.centerY
                }
            }
            act(ctx, ScreenAction.LongPress(x, y, d), (t as? Target.Node)?.id) { "长按坐标 ($x,$y)" }
        },
        tool(
            "input_text",
            "往输入框里输入文字。给 node_id 就输入到那个输入框；不给就输入到当前有焦点的输入框。默认替换原有内容，replace=false 时接在后面。",
            schema(
                required = listOf("text"),
                props = mapOf(
                    "text" to strProp("要输入的文字"),
                    "node_id" to intProp("输入框的编号，来自读屏"),
                    "replace" to boolProp("是否替换原有内容，默认 true"),
                ),
            ),
        ) { a, ctx ->
            val text = a.str("text")
            val id = a.optInt("node_id")
            val replace = a.optBool("replace") ?: true
            act(ctx, ScreenAction.InputText(text, id, replace)) { "输入文字（${text.length} 个字）" }
        },
        tool(
            "swipe",
            "从一个坐标滑到另一个坐标（拖动、翻页、下拉刷新）。要上下翻看内容优先用 scroll。",
            schema(
                required = listOf("from_x", "from_y", "to_x", "to_y"),
                props = mapOf(
                    "from_x" to intProp("起点 x"),
                    "from_y" to intProp("起点 y"),
                    "to_x" to intProp("终点 x"),
                    "to_y" to intProp("终点 y"),
                    "duration_ms" to intProp("滑动时长，毫秒，默认 300"),
                ),
            ),
        ) { a, ctx ->
            val d = (a.optInt("duration_ms") ?: 300).toLong().coerceIn(100, 3000)
            val s = ScreenAction.Swipe(a.coord("from_x"), a.coord("from_y"), a.coord("to_x"), a.coord("to_y"), d)
            act(ctx, s) { "从 (${s.fromX},${s.fromY}) 滑到 (${s.toX},${s.toY})" }
        },
        tool(
            "scroll",
            "滚动一个可滚动区域。direction 是想看的内容方向：down=看下面的内容（列表往上滚），up=看上面的，left、right 同理。" +
                "不给 node_id 时滚动屏幕上最大的可滚动区域。",
            schema(
                required = listOf("direction"),
                props = mapOf(
                    "direction" to buildJsonObject {
                        put("type", "string")
                        putJsonArray("enum") { listOf("up", "down", "left", "right").forEach { add(JsonPrimitive(it)) } }
                        put("description", "滚动方向")
                    },
                    "node_id" to intProp("要滚动的区域编号，来自读屏，可省略"),
                ),
            ),
        ) { a, ctx ->
            val dir = when (a.str("direction").lowercase()) {
                "up" -> ScrollDirection.UP
                "down" -> ScrollDirection.DOWN
                "left" -> ScrollDirection.LEFT
                "right" -> ScrollDirection.RIGHT
                else -> throw ArgError("direction 只能是 up、down、left、right")
            }
            act(ctx, ScreenAction.Scroll(dir, a.optInt("node_id"))) { "向${dir.zh()}滚动" }
        },
        tool("press_back", "按返回键。", schema()) { _, ctx -> act(ctx, ScreenAction.Back) { "按返回键" } },
        tool("go_home", "回到手机桌面。", schema()) { _, ctx -> act(ctx, ScreenAction.Home) { "回到桌面" } },
        tool(
            "open_app",
            "打开一个应用。package_name 写包名（如 com.android.settings），也可以直接写应用名称（如 设置）。",
            schema(required = listOf("package_name"), props = mapOf("package_name" to strProp("应用包名或名称"))),
        ) { a, ctx ->
            val pkg = a.str("package_name").trim()
            if (pkg.isEmpty()) throw ArgError("package_name 不能为空")
            act(ctx, ScreenAction.LaunchApp(pkg)) { "打开应用 $pkg" }
        },
        tool("take_screenshot", "截一张当前屏幕的图片。读屏文字不够用时（比如图片、图标、游戏界面）再用。", schema()) { _, ctx ->
            val shot = ctx.screen().screenshot() ?: return@tool ToolResult.error("截屏失败：这块屏现在截不到图。")
            ToolResult(
                listOf(
                    ContentBlock.Text("截屏，尺寸 ${shot.width}x${shot.height}。"),
                    ContentBlock.Image(shot.mediaType, Base64.getEncoder().encodeToString(shot.bytes)),
                ),
            )
        },
    )

    /** 动作工具的公共流程：自家界面检查 → 最新读屏 → 敏感确认 → 执行 → 等界面稳定 → 读屏附在结果里。 */
    private suspend fun act(
        ctx: ToolContext,
        action: ScreenAction,
        /** 动作本身只带坐标、但坐标是从某个控件换算来的时候，把那个控件的编号也带上，用来核对它有没有变。 */
        fromNode: Int? = null,
        describe: (ScreenSnapshot?) -> String,
    ): ToolResult {
        if (action is ScreenAction.LaunchApp && isOwnApp(action.packageName)) {
            return ToolResult.error(SELF_APP_REFUSED)
        }
        val screen = ctx.screen()
        val cached = known(ctx, screen)
        val touchesContent = action !is ScreenAction.LaunchApp && action != ScreenAction.Back && action != ScreenAction.Home
        if (screen is ModelAwareScreenController && touchesContent && cached == null) {
            return ToolResult.error("还没看过现在的屏幕，请先调用 read_screen。")
        }
        // 作用在屏幕内容上的动作，用执行前最新的一屏来判断，而不是可能已经过期的缓存。
        // 刚建好的虚拟屏上还没有窗口，读不到屏；打开应用、返回、回桌面这类动作不依赖控件，照样执行。
        val before: ScreenSnapshot? = if (touchesContent || cached == null) {
            try {
                screen.read().also { remember(ctx.sessionId, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!touchesContent) cached else throw e
            }
        } else {
            cached
        }

        if (touchesContent && config.ownPackage != null && before?.packageName == config.ownPackage) {
            return ToolResult.error(SELF_SCREEN_REFUSED)
        }

        val ref = when (action) {
            is ScreenAction.TapNode -> action.nodeId
            is ScreenAction.InputText -> action.nodeId
            is ScreenAction.Scroll -> action.nodeId
            else -> fromNode
        }
        if (ref != null && (before == null || NodeLabels.byId(before, ref) == null)) {
            return ToolResult.error("node_id $ref 不在最近一次读屏里（可能界面已经变了），请先调用 read_screen 再操作。")
        }
        // 编号是模型上次读屏时看到的；界面在这之间变了，同一个编号可能已经指向别的控件，宁可让它重新看一眼。
        if (ref != null && cached != null && cached !== before) {
            val was = NodeLabels.byId(cached, ref)
            val now = NodeLabels.byId(before, ref)
            if (was != null && now != null && !TargetCheck.sameControl(was, now)) {
                return ToolResult.error("界面在你上次读屏之后变了，node_id $ref 现在指向别的控件。请先调用 read_screen 再操作。")
            }
        }
        if (screen is ModelAwareScreenController && touchesContent && cached != null && before != null && TargetCheck.changed(action, cached, before)) {
            return ToolResult.error("要操作的位置在你上次看到之后变了。请先调用 read_screen 再操作。")
        }
        val what = describe(before)
        val probe = currentCoroutineContext()[ActionProbe]

        val sensitivity = classifier.classify(action, before)
        // 执行时认的是哪一屏；问过用户之后要换成批准后重新读到的那一屏
        var judged = before
        if (sensitivity != null) {
            val askedAt = probe?.clock?.invoke()
            val decision = ctx.confirmations.ask(
                ConfirmationRequest(UUID.randomUUID().toString(), ctx.sessionId, sensitivity.kind, sensitivity.summary),
            )
            if (askedAt != null) probe.confirmMs = probe.clock() - askedAt
            if (decision == ConfirmationDecision.DENIED) {
                return ToolResult.error("用户拒绝了这次操作（${sensitivity.summary}）。不要再试同一个操作，向用户说明情况或换个办法。")
            }
            // 金额、收款人变了而要点的按钮没变，执行器只看按钮是发现不了的
            if (screen is ModelAwareScreenController) {
                if (!screen.pageUnchanged()) return ToolResult.error(PAGE_CHANGED)
            } else if (before != null) {
                judged = sameAfterApproval(screen, action, before) ?: return ToolResult.error(PAGE_CHANGED)
                remember(ctx.sessionId, judged)
            }
        }

        val start = settler.before(screen, action, judged)
        val sentAt = probe?.clock?.invoke()
        val outcome = perform(screen, action, judged)
        if (sentAt != null) probe.dispatchMs = probe.clock() - sentAt
        if (!outcome.ok) return ToolResult.error("$what 失败：${outcome.message.ifBlank { "执行器没有给出原因" }}")

        val after = try {
            if (screen is VerifiedScreenController) {
                screen.awaitVerifiedScreen() ?: return ToolResult.error("动作已派发，未能复核结果。请检查屏幕，不要重复操作。")
            } else settler.settle(screen, start)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ToolResult.text("$what 已执行，但重新读屏失败：${e.message ?: e::class.simpleName}。请调用 read_screen 看看现在的界面。")
        }
        remember(ctx.sessionId, after)
        val unchanged = after.modelText == before?.modelText
        return ToolResult.text(
            buildString {
                append(what).append(" 已执行。")
                if (unchanged) append("（界面没有明显变化，可能没点中或还在加载。）")
                append("\n\n当前屏幕：\n").append(after.modelText)
            },
        )
    }

    /**
     * 用户点同意后再读屏，和提问时同一页、要点的控件没变才返回这一屏。
     * 刚点完时通知栏可能还没收起来，或者用户正从 kbot 切回去，所以多看几次。
     */
    private suspend fun sameAfterApproval(screen: ScreenController, action: ScreenAction, asked: ScreenSnapshot): ScreenSnapshot? {
        repeat(config.approvedReads) { attempt ->
            if (attempt > 0) delay(config.stableMillis)
            val now = try {
                screen.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (now != null && !TargetCheck.changed(action, asked, now) && TargetCheck.content(asked) == TargetCheck.content(now)) return now
        }
        return null
    }

    private fun isOwnApp(nameOrPackage: String): Boolean {
        val own = config.ownPackage ?: return false
        val v = nameOrPackage.trim()
        return v.equals(own, ignoreCase = true) || v.equals(OWN_APP_NAME, ignoreCase = true)
    }

    /** 主屏的执行器认 node id；虚拟屏的只认坐标，在这里先换算。 */
    private suspend fun perform(screen: ScreenController, action: ScreenAction, snap: ScreenSnapshot?): ActionOutcome {
        if (screen.target !is DisplayTarget.Virtual || snap == null) return screen.perform(action)
        return when (action) {
            is ScreenAction.TapNode -> {
                val n = NodeLabels.byId(snap, action.nodeId) ?: return ActionOutcome(false, "找不到 node_id ${action.nodeId}")
                screen.perform(ScreenAction.Tap(n.bounds.centerX, n.bounds.centerY))
            }
            is ScreenAction.InputText -> {
                if (action.nodeId == null) return screen.perform(action)
                val n = NodeLabels.byId(snap, action.nodeId) ?: return ActionOutcome(false, "找不到 node_id ${action.nodeId}")
                val tap = screen.perform(ScreenAction.Tap(n.bounds.centerX, n.bounds.centerY))
                if (!tap.ok) return tap
                delay(config.virtualTapGapMillis)
                screen.perform(action.copy(nodeId = null))
            }
            is ScreenAction.Scroll -> {
                val region = action.nodeId?.let { NodeLabels.byId(snap, it)?.bounds }
                val left = region?.left ?: 0
                val top = region?.top ?: 0
                val w = region?.width ?: snap.width
                val h = region?.height ?: snap.height
                // 往下看内容 = 手指往上划
                val (fx, fy, tx, ty) = when (action.direction) {
                    ScrollDirection.DOWN -> listOf(left + w / 2, top + h * 3 / 4, left + w / 2, top + h / 4)
                    ScrollDirection.UP -> listOf(left + w / 2, top + h / 4, left + w / 2, top + h * 3 / 4)
                    ScrollDirection.RIGHT -> listOf(left + w * 3 / 4, top + h / 2, left + w / 4, top + h / 2)
                    ScrollDirection.LEFT -> listOf(left + w / 4, top + h / 2, left + w * 3 / 4, top + h / 2)
                }
                screen.perform(ScreenAction.Swipe(fx, fy, tx, ty, 350))
            }
            else -> screen.perform(action)
        }
    }

    private fun tool(
        name: String,
        description: String,
        inputSchema: JsonObject,
        run: suspend (JsonObject, ToolContext) -> ToolResult,
    ): Tool = object : Tool {
        override val spec = ToolSpec(name, description, inputSchema, ToolGroups.PHONE)
        override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult = try {
            run(call.input, context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ArgError) {
            ToolResult.error(e.message ?: "参数不对")
        } catch (e: Exception) {
            ToolResult.error("$name 出错：${e.message ?: e::class.simpleName}")
        }
    }

    // ---- 参数解析 ----

    private sealed interface Target {
        data class Node(val id: Int) : Target
        data class Point(val x: Int, val y: Int) : Target
    }

    private fun JsonObject.target(): Target {
        val id = optInt("node_id")
        if (id != null) return Target.Node(id)
        val x = optInt("x")
        val y = optInt("y")
        if (x == null || y == null) throw ArgError("要给 node_id，或者同时给 x 和 y。")
        if (x < 0 || y < 0) throw ArgError("坐标不能是负数。")
        return Target.Point(x, y)
    }

    private fun JsonObject.optInt(key: String): Int? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p is kotlinx.serialization.json.JsonNull) return null
        return p.doubleOrNull?.toInt() ?: p.content.toIntOrNull()
    }

    private fun JsonObject.coord(key: String): Int {
        val v = optInt(key) ?: throw ArgError("缺少参数 $key")
        if (v < 0) throw ArgError("坐标不能是负数。")
        return v
    }

    private fun JsonObject.optBool(key: String): Boolean? {
        val p = this[key] as? JsonPrimitive ?: return null
        return p.booleanOrNull ?: p.content.lowercase().let { if (it == "true") true else if (it == "false") false else null }
    }

    private fun JsonObject.str(key: String): String {
        val p = this[key] as? JsonPrimitive
        if (p == null || p is kotlinx.serialization.json.JsonNull) throw ArgError("缺少参数 $key")
        return p.content
    }

    private fun ScrollDirection.zh() = when (this) {
        ScrollDirection.UP -> "上"
        ScrollDirection.DOWN -> "下"
        ScrollDirection.LEFT -> "左"
        ScrollDirection.RIGHT -> "右"
    }

    // ---- JSON Schema ----

    private fun schema(required: List<String> = emptyList(), props: Map<String, JsonObject> = emptyMap()): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    }

    private fun targetProps() = mapOf(
        "node_id" to intProp("控件编号，来自最近一次读屏"),
        "x" to intProp("横坐标（像素），没有 node_id 时用"),
        "y" to intProp("纵坐标（像素），没有 node_id 时用"),
    )

    private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
    private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
    private fun boolProp(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
}
