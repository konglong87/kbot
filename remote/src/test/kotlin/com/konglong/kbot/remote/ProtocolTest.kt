package com.konglong.kbot.remote

import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.screen.DisplayOccupancy
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.remote.api.EventEncoder
import com.konglong.kbot.remote.api.LiveState
import com.konglong.kbot.remote.api.ProtocolJson
import com.konglong.kbot.remote.api.SendRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventEncoderTest {
    private fun enc(e: KbotEvent) = Json.parseToJsonElement(EventEncoder.encode(e)!!).jsonObject

    @Test fun `流式文字`() {
        val o = enc(KbotEvent.TextDelta("s1", "你好\n\"世界\""))
        assertEquals("text_delta", o["type"]!!.jsonPrimitive.content)
        assertEquals("s1", o["sessionId"]!!.jsonPrimitive.content)
        assertEquals("你好\n\"世界\"", o["text"]!!.jsonPrimitive.content, "特殊字符要正确转义")
    }

    @Test fun `状态变化`() {
        val o = enc(KbotEvent.StateChanged("s1", SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION, "要确认"))
        assertEquals("state", o["type"]!!.jsonPrimitive.content)
        assertEquals("RUNNING", o["from"]!!.jsonPrimitive.content)
        assertEquals("AWAITING_CONFIRMATION", o["to"]!!.jsonPrimitive.content)
        assertEquals("要确认", o["reason"]!!.jsonPrimitive.content)
    }

    @Test fun `工具进度`() {
        val s = enc(KbotEvent.ToolStarted("s1", "t1", "tap", "点击 #3"))
        assertEquals("tool_started", s["type"]!!.jsonPrimitive.content)
        assertEquals("点击 #3", s["summary"]!!.jsonPrimitive.content)
        val f = enc(KbotEvent.ToolFinished("s1", "t1", "tap", false, "没点中"))
        assertEquals(false, f["ok"]!!.jsonPrimitive.boolean)
        val p = enc(KbotEvent.Progress("s1", 3, 20, "x"))
        assertEquals(3, p["step"]!!.jsonPrimitive.int)
        assertEquals(20, p["maxSteps"]!!.jsonPrimitive.int)
    }

    @Test fun `确认请求只发给网页必要的字段`() {
        val o = enc(KbotEvent.ConfirmationRequested(ConfirmationRequest("c1", "s1", SensitiveKind.PAYMENT, "付款")))
        assertEquals("confirmation", o["type"]!!.jsonPrimitive.content)
        assertEquals("c1", o["requestId"]!!.jsonPrimitive.content)
        assertEquals("PAYMENT", o["kind"]!!.jsonPrimitive.content)
        val r = enc(KbotEvent.ConfirmationResolved("s1", "c1", true))
        assertEquals(true, r["approved"]!!.jsonPrimitive.boolean)
    }

    @Test fun `消息事件只带角色 内容让网页自己拉`() {
        val o = enc(KbotEvent.MessageAppended("s1", ChatMessage.assistant("秘密内容")))
        assertEquals("assistant", o["role"]!!.jsonPrimitive.content)
        assertFalse(o.toString().contains("秘密内容"))
    }

    @Test fun `屏幕占用变化只发提醒`() {
        val o = enc(KbotEvent.DisplayOccupancyChanged(mapOf(DisplayTarget.Main to DisplayOccupancy("s1", emptyList()))))
        assertEquals("display", o["type"]!!.jsonPrimitive.content)
        assertNull(o["sessionId"])
    }
}

class LiveStateTest {
    @Test fun `进度 备注 确认 随状态变化`() {
        val live = LiveState()
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.IDLE, SessionState.RUNNING))
        live.onEvent(KbotEvent.Progress("s1", 2, 10, "读屏"))
        assertEquals(2, live.of("s1")!!.step)
        live.onEvent(KbotEvent.ToolStarted("s1", "t", "tap", "点击 #4"))
        assertEquals("点击 #4", live.of("s1")!!.note)

        val req = ConfirmationRequest("c1", "s1", SensitiveKind.DELETE, "删除")
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.RUNNING, SessionState.AWAITING_CONFIRMATION))
        live.onEvent(KbotEvent.ConfirmationRequested(req))
        assertEquals(listOf(req), live.pendingConfirmations())

        live.onEvent(KbotEvent.ConfirmationResolved("s1", "c1", true))
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.AWAITING_CONFIRMATION, SessionState.RUNNING))
        assertTrue(live.pendingConfirmations().isEmpty())
        assertEquals(2, live.of("s1")!!.step, "确认通过后进度保留")

        live.onEvent(KbotEvent.StateChanged("s1", SessionState.RUNNING, SessionState.COMPLETED))
        assertNull(live.of("s1"), "结束后清掉")
    }

    @Test fun `新一轮开始时进度归零`() {
        val live = LiveState()
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.IDLE, SessionState.RUNNING))
        live.onEvent(KbotEvent.Progress("s1", 5, 10, "x"))
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.RUNNING, SessionState.COMPLETED))
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.COMPLETED, SessionState.RUNNING))
        assertEquals(0, live.of("s1")!!.step)
    }

    @Test fun `用户停止时确认也清掉`() {
        val live = LiveState()
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.IDLE, SessionState.RUNNING))
        live.onEvent(KbotEvent.ConfirmationRequested(ConfirmationRequest("c1", "s1", SensitiveKind.OTHER, "x")))
        live.onEvent(KbotEvent.StateChanged("s1", SessionState.RUNNING, SessionState.IDLE))
        assertTrue(live.pendingConfirmations().isEmpty())
    }
}

class ProtocolJsonTest {
    @Test fun `请求忽略多余字段 缺省字段用默认值`() {
        val r = ProtocolJson.decodeFromString<SendRequest>("""{"text":"a","extra":1}""")
        assertEquals("a", r.text)
        assertEquals("", ProtocolJson.decodeFromString<SendRequest>("{}").text)
    }
}

/** 网页文件随应用打包，这里确认必需的文件在，并且遵守「不连外网、不用内联脚本」的约束。 */
class WebAssetsTest {
    private val dir = File("src/main/assets/web")
    private fun read(name: String) = File(dir, name).readText()

    @Test fun `必需文件都在`() {
        for (f in listOf("index.html", "app.js", "app.css", "markdown.js")) assertTrue(File(dir, f).isFile, f)
    }

    @Test fun `页面只引用自己的资源 没有内联脚本和样式`() {
        val html = read("index.html")
        assertFalse(Regex("""<script(?![^>]*\bsrc=)""").containsMatchIn(html), "不能有内联脚本")
        assertFalse(Regex("""<style""").containsMatchIn(html), "不能有内联样式")
        assertFalse(Regex("""\sstyle=""").containsMatchIn(html))
        for (name in listOf("index.html", "app.js", "app.css", "markdown.js")) {
            val text = read(name)
            assertFalse(Regex("""(src|href)\s*=\s*["']?(https?:)?//""").containsMatchIn(text), "$name 引用了外部地址")
            assertFalse(Regex("""@import|url\(\s*["']?https?:""").containsMatchIn(text), "$name 引用了外部样式")
        }
    }

    @Test fun `脚本不使用会触发 CSP 的写法`() {
        val js = read("app.js") + read("markdown.js")
        assertFalse(js.contains("eval("))
        assertFalse(js.contains("new Function"))
        assertFalse(Regex("""setAttribute\(\s*['"]style""").containsMatchIn(js))
    }

    @Test fun `令牌不会拼进地址`() {
        val js = read("app.js")
        assertFalse(Regex("""[?&]token=""").containsMatchIn(js))
        assertFalse(js.contains("console.log"), "不在控制台打印")
    }
}
