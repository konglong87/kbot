package com.konglong.kbot.core.automation

import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolContext
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * 让 bot 帮用户定提醒、定时任务、查看和取消，组名 [ToolGroups.SCHEDULE]。
 * 用户说的「明早八点」「每周一」这类自然语言由模型换算成结构化参数，这里只校验、保存、排期。
 */
object ScheduleTools {
    fun create(
        repo: AutomationRepository,
        scheduler: AutomationScheduler,
        clock: () -> Long = System::currentTimeMillis,
    ): List<Tool> = createIn(repo, scheduler, clock, ZoneId::systemDefault)

    /** 测试里要固定时区，所以多开一个入口。 */
    internal fun createIn(
        repo: AutomationRepository,
        scheduler: AutomationScheduler,
        clock: () -> Long,
        zone: () -> ZoneId,
    ): List<Tool> {
        val h = Helper(repo, scheduler, clock, zone)
        return listOf(h.createTool(), h.listTool(), h.cancelTool(), h.resumeTool())
    }

    private const val MAX_PER_BOT = 20
    private const val MAX_SHOWN_PROMPT = 500
    private const val EXAMPLES = """
例子（现在是 2026-12-09 周三 20:00，手机在东八区）：
- 「明天早上 8 点半提醒我吃药」→ when=once, date_time=2026-12-10T08:30, prompt=提醒用户吃药
- 「十分钟后叫我」→ when=once, in_minutes=10
- 「每天晚上 10 点提醒我睡觉」→ when=daily, time=22:00
- 「工作日 9 点打开打卡 App 打卡」→ when=weekly, weekdays=[1,2,3,4,5], time=09:00
- 「每两小时看一眼快递」→ when=interval, every_minutes=120
- 「收到银行的短信通知就告诉我」→ when=notification, notify_app=（短信应用包名，不确定就留空）, keyword=银行
- 「这个任务跑完后接着整理结果」→ when=session_finished, watch_session=current
"""

    private class Helper(
        val repo: AutomationRepository,
        val scheduler: AutomationScheduler,
        val clock: () -> Long,
        val zone: () -> ZoneId,
    ) {
        private fun spec(name: String, description: String, schema: JsonObject) =
            ToolSpec(name, description, schema, ToolGroups.SCHEDULE)

        private fun tool(spec: ToolSpec, run: suspend (JsonObject, ToolContext) -> ToolResult) = object : Tool {
            override val spec = spec
            override suspend fun execute(call: ToolCall, context: ToolContext): ToolResult = try {
                run(call.input, context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BadArg) {
                ToolResult.error(e.message ?: "参数不对")
            } catch (e: Exception) {
                ToolResult.error("${spec.name} 出错：${e.message ?: e::class.simpleName}")
            }
        }

        fun createTool(): Tool = tool(
            spec(
                "schedule_create",
                "替用户定一个提醒或定时任务：到点、收到某类通知、或某个任务跑完时，系统会自动叫你起来，把 prompt 当作一条消息发给你，" +
                    "你办完后用户会收到通知。用户说的时间请你按「现在」那一行换算成参数；不确定的时间先问用户，不要猜。" +
                    "时间都是手机本地时间。prompt 是写给「到时候的你」的指令，要自包含，因为那时用户不在旁边；" +
                    "纯提醒就写「提醒用户……」，需要操作手机的事要写清楚打开哪个 App、做什么。" + EXAMPLES,
                schema(
                    required = listOf("title", "prompt", "when"),
                    props = mapOf(
                        "title" to str("任务名，十个字以内，例如「吃药提醒」"),
                        "prompt" to str("到点时要你去做的事，自包含的指令"),
                        "when" to buildJsonObject {
                            put("type", "string")
                            putJsonArray("enum") { WHENS.forEach { add(JsonPrimitive(it)) } }
                            put(
                                "description",
                                "触发方式：once 一次；daily 每天；weekly 每周几；interval 每隔一段时间；notification 收到通知时；session_finished 某个任务跑完时",
                            )
                        },
                        "date_time" to str("when=once 时用：本地时间，格式 yyyy-MM-ddTHH:mm，例如 2026-12-10T08:30。也可以改用 in_minutes"),
                        "in_minutes" to int("when=once 时用：从现在起多少分钟后，例如 10"),
                        "time" to str("when=daily 或 weekly 时用：几点几分，24 小时制 HH:mm，例如 22:00"),
                        "weekdays" to buildJsonObject {
                            put("type", "array")
                            putJsonObject("items") { put("type", "integer") }
                            put("description", "when=weekly 时用：星期几的数字，1=周一 … 7=周日，例如工作日 [1,2,3,4,5]")
                        },
                        "every_minutes" to int("when=interval 时用：间隔分钟数，不能少于 $MIN_INTERVAL_MINUTES，例如 120"),
                        "notify_app" to str("when=notification 时用：只看这个应用的通知（包名）；留空表示任意应用"),
                        "keyword" to str("when=notification 时用：通知内容里要含有的词，多个词用空格隔开，命中任意一个就触发；留空表示不看内容"),
                        "watch_session" to str("when=session_finished 时用：要等哪个任务跑完（session id）；写 current 表示当前这个对话；留空表示你名下任何任务跑完都触发"),
                        "same_session" to bool("每次触发是否都发到当前这个对话里接着聊，默认 false（每次新开一个对话）"),
                        "display" to buildJsonObject {
                            put("type", "string")
                            putJsonArray("enum") { add(JsonPrimitive("virtual")); add(JsonPrimitive("main")) }
                            put("description", "需要操作手机时在哪块屏上做：virtual 后台虚拟屏（默认，不打扰用户）或 main 用户眼前的主屏")
                        },
                    ),
                ),
            ),
        ) { a, ctx -> create(a, ctx) }

        private suspend fun create(a: JsonObject, ctx: ToolContext): ToolResult {
            val now = clock()
            val z = zone()
            val title = a.req("title").take(40)
            val prompt = a.req("prompt")
            val trigger = parseTrigger(a, ctx, now, z)
            TriggerClock.validate(trigger, now)?.let { throw BadArg(it) }
            if (repo.observeByBot(ctx.botId).first().size >= MAX_PER_BOT) {
                throw BadArg("你名下的定时任务已经有 $MAX_PER_BOT 个了，请先让用户取消一些再新建。")
            }
            val sameSession = a.bool("same_session") == true
            val display = if (a.str("display") == "main") DisplayMode.MAIN else DisplayMode.VIRTUAL
            val draft = Automation(
                id = UUID.randomUUID().toString(),
                botId = ctx.botId,
                title = title,
                prompt = prompt,
                trigger = trigger,
                sessionId = if (sameSession) ctx.sessionId else null,
                displayMode = display,
                nextRunAtMillis = TriggerClock.nextRun(trigger, now, z),
                createdAtMillis = now,
                updatedAtMillis = now,
            )
            confirmUnattended(ctx, "新建", draft, now, z)
            repo.upsert(draft)
            val next = scheduler.reschedule(draft) ?: draft.nextRunAtMillis
            val whenText = TriggerText.describe(trigger, now, z)
            val tail = if (next != null) "下一次：${TriggerText.dateTime(next, now, z)}。" else "条件满足时会自动触发。"
            return ToolResult.text("已创建「$title」（id=${draft.id}）：$whenText。$tail")
        }

        private fun parseTrigger(a: JsonObject, ctx: ToolContext, now: Long, z: ZoneId): Trigger = when (val w = a.req("when")) {
            "once" -> {
                val inMin = a.int("in_minutes")
                val at = a.str("date_time")
                when {
                    inMin != null -> {
                        if (inMin < 1) throw BadArg("in_minutes 至少是 1。")
                        Trigger.At(now + inMin * 60_000L)
                    }
                    at != null -> Trigger.At(parseLocal(at, z))
                    else -> throw BadArg("when=once 需要 date_time（例如 2026-12-10T08:30）或 in_minutes。")
                }
            }
            "daily" -> parseClock(a).let { (h, m) -> Trigger.Daily(h, m) }
            "weekly" -> {
                val days = (a["weekdays"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.toSet().orEmpty()
                if (days.isEmpty()) throw BadArg("when=weekly 需要 weekdays，例如 [1,3,5]（1=周一，7=周日）。")
                parseClock(a).let { (h, m) -> Trigger.Weekly(days, h, m) }
            }
            "interval" -> Trigger.Interval(a.int("every_minutes") ?: throw BadArg("when=interval 需要 every_minutes。"))
            "notification" -> Trigger.OnNotification(a.str("notify_app")?.ifBlank { null }, a.str("keyword")?.ifBlank { null })
            "session_finished" -> {
                val raw = a.str("watch_session")?.trim().orEmpty()
                Trigger.OnSessionFinished(
                    when {
                        raw.isEmpty() -> null
                        raw.equals("current", ignoreCase = true) -> ctx.sessionId
                        else -> raw
                    },
                )
            }
            else -> throw BadArg("when 只能是 ${WHENS.joinToString("、")}，收到的是「$w」。")
        }

        private fun parseLocal(text: String, z: ZoneId): Long = try {
            LocalDateTime.parse(text.trim().replace(' ', 'T')).atZone(z).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            throw BadArg("date_time 要写成 yyyy-MM-ddTHH:mm，例如 2026-12-10T08:30，收到的是「$text」。")
        }

        private fun parseClock(a: JsonObject): Pair<Int, Int> {
            val raw = a.str("time")?.trim() ?: throw BadArg("需要 time，格式 HH:mm，例如 22:00。")
            val m = Regex("""^(\d{1,2})[:：](\d{2})$""").matchEntire(raw) ?: throw BadArg("time 要写成 HH:mm，例如 22:00，收到的是「$raw」。")
            return m.groupValues[1].toInt() to m.groupValues[2].toInt()
        }

        fun listTool(): Tool = tool(
            spec("schedule_list", "列出你名下所有定时任务和提醒：id、名称、触发条件、下一次时间、是否在生效。取消或恢复之前先用它找 id。", schema()),
        ) { _, ctx ->
            val now = clock()
            val z = zone()
            val list = repo.observeByBot(ctx.botId).first()
            if (list.isEmpty()) ToolResult.text("目前没有任何定时任务。")
            else ToolResult.text(
                list.joinToString("\n") { a ->
                    val state = when {
                        !a.enabled -> "已停用"
                        a.nextRunAtMillis != null -> "下一次 " + TriggerText.dateTime(a.nextRunAtMillis, now, z)
                        else -> "等待触发"
                    }
                    "- id=${a.id}｜${a.title}｜${TriggerText.describe(a.trigger, now, z)}｜$state"
                },
            )
        }

        fun cancelTool(): Tool = tool(
            spec(
                "schedule_cancel",
                "取消一个定时任务或提醒。默认直接删除；用户只是想先停一阵时用 mode=pause 停用（之后可以用 schedule_resume 恢复）。",
                schema(
                    required = listOf("id"),
                    props = mapOf(
                        "id" to str("任务 id，来自 schedule_list"),
                        "mode" to buildJsonObject {
                            put("type", "string")
                            putJsonArray("enum") { add(JsonPrimitive("delete")); add(JsonPrimitive("pause")) }
                            put("description", "delete 删除（默认）；pause 只停用")
                        },
                    ),
                ),
            ),
        ) { a, ctx ->
            val mine = owned(a.req("id"), ctx)
            if (a.str("mode") == "pause") {
                repo.upsert(mine.copy(enabled = false, nextRunAtMillis = null, updatedAtMillis = clock()))
                scheduler.cancel(mine.id)
                ToolResult.text("已停用「${mine.title}」。")
            } else {
                scheduler.cancel(mine.id)
                repo.delete(mine.id)
                ToolResult.text("已删除「${mine.title}」。")
            }
        }

        fun resumeTool(): Tool = tool(
            spec(
                "schedule_resume",
                "恢复一个已停用的定时任务。一次性任务如果时间已经过了，需要用户重新定个时间（新建一个）。",
                schema(required = listOf("id"), props = mapOf("id" to str("任务 id，来自 schedule_list"))),
            ),
        ) { a, ctx ->
            val now = clock()
            val z = zone()
            val mine = owned(a.req("id"), ctx)
            TriggerClock.validate(mine.trigger, now)?.let { throw BadArg("「${mine.title}」恢复不了：$it") }
            confirmUnattended(ctx, "恢复", mine, now, z)
            val enabled = mine.copy(enabled = true, updatedAtMillis = now)
            repo.upsert(enabled)
            val next = scheduler.reschedule(enabled)
            ToolResult.text("已恢复「${mine.title}」。" + (next?.let { "下一次：${TriggerText.dateTime(it, now, z)}。" } ?: ""))
        }

        /** 任务将来会无人值守地执行，所以建立或恢复之前要用户亲口同意；拒绝就抛错，调用方什么都没改。 */
        private suspend fun confirmUnattended(ctx: ToolContext, verb: String, a: Automation, now: Long, z: ZoneId) {
            val prompt = a.prompt.trim()
            val shown = if (prompt.length > MAX_SHOWN_PROMPT) {
                prompt.take(MAX_SHOWN_PROMPT) + "……（指令共 ${prompt.length} 字，这里只显示前 $MAX_SHOWN_PROMPT 字，已截断）"
            } else prompt
            val screen = if (a.displayMode == DisplayMode.MAIN) "主屏（你眼前的屏幕）" else "后台虚拟屏（不打扰你）"
            val summary = "要${verb}一个自动任务「${a.title}」，以后会在你不在场时自动执行：\n" +
                "触发方式：${TriggerText.describe(a.trigger, now, z)}\n" +
                "执行的屏：$screen\n" +
                "到时候会照这段指令去做：$shown"
            val decision = ctx.confirmations.ask(
                ConfirmationRequest(UUID.randomUUID().toString(), ctx.sessionId, SensitiveKind.OTHER, summary),
            )
            if (decision == ConfirmationDecision.DENIED) {
                throw BadArg("用户拒绝了这个自动任务，没有${verb}。不要再试同样的，向用户说明情况或问问想怎么改。")
            }
        }

        private suspend fun owned(id: String, ctx: ToolContext): Automation {
            val a = repo.get(id) ?: throw BadArg("没有 id 为 $id 的定时任务，请先用 schedule_list 查看。")
            if (a.botId != ctx.botId) throw BadArg("这个任务不是你创建的，不能改。")
            return a
        }
    }

    private val WHENS = listOf("once", "daily", "weekly", "interval", "notification", "session_finished")

    private class BadArg(message: String) : Exception(message)

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.req(key: String): String = str(key)?.takeIf { it.isNotBlank() } ?: throw BadArg("缺少参数 $key。")

    private fun schema(required: List<String> = emptyList(), props: Map<String, JsonObject> = emptyMap()) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    }

    private fun str(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
    private fun int(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
    private fun bool(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
}
