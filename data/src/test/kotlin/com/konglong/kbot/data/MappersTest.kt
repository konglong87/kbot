package com.konglong.kbot.data

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.data.db.BotEntity
import com.konglong.kbot.data.db.MessageEntity
import com.konglong.kbot.data.db.SessionEntity
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MappersTest {
    private fun bot(avatar: Avatar = Avatar.Emoji("🐙", 0xFFE0709A)) = BotConfig(
        id = "b1", name = "团子", avatar = avatar, persona = "p", tone = "t", greeting = "g",
        model = ModelRef(ProviderKind.OPENAI_COMPATIBLE, "some-model"),
        enabledToolGroups = setOf(ToolGroups.PHONE, "zeta"),
        createdAtMillis = 10, updatedAtMillis = 20,
    )

    @Test
    fun `bot 往返映射保持不变`() {
        val b = bot()
        assertEquals(b, b.toEntity().toDomain())
    }

    @Test
    fun `图片头像和空模型名也能往返`() {
        val b = bot(Avatar.Image("/data/user/0/app/files/avatars/a.png")).copy(model = ModelRef(ProviderKind.FAKE, null), enabledToolGroups = emptySet())
        val e = b.toEntity()
        assertEquals("", e.toolGroups)
        assertEquals(null, e.model)
        assertEquals(b, e.toDomain())
    }

    @Test
    fun `工具组存成排序后的逗号串`() {
        assertEquals("a,phone", encodeToolGroups(setOf("phone", "a")))
        assertEquals(setOf("a", "phone"), decodeToolGroups(" phone, a,,"))
    }

    @Test
    fun `库里出现未知枚举名时用兜底值`() {
        val e = bot().toEntity().copy(provider = "FUTURE_PROVIDER")
        assertEquals(ProviderKind.ANTHROPIC, e.toDomain().model.provider)
        val s = SessionEntity("s", "b", "t", "WEIRD", "ODD", false, false, "", null, 1, 2).toDomain()
        assertEquals(SessionState.IDLE, s.state)
        assertEquals(DisplayMode.MAIN, s.displayMode)
    }

    @Test
    fun `session 往返映射保持不变`() {
        val s = Session("s1", "b1", "标题", SessionState.FAILED, DisplayMode.VIRTUAL, pinned = true, archived = true, lastPreview = "摘要", lastError = "超时", createdAtMillis = 1, updatedAtMillis = 2)
        assertEquals(s, s.toEntity().toDomain())
    }

    @Test
    fun `消息内容 JSON 往返，含工具调用和图片`() {
        val msg = ChatMessage(
            Role.USER,
            listOf(
                ContentBlock.Text("你好"),
                ContentBlock.Image("image/png", "QUJD"),
                ContentBlock.ToolUse("t1", "phone_tap", buildJsonObject { put("x", JsonPrimitive(3)) }),
                ContentBlock.ToolResult("t1", listOf(ContentBlock.Text("ok")), isError = true),
            ),
        )
        val entity = msg.toEntity("s1", 99)
        assertEquals(0, entity.seq)
        assertEquals("USER", entity.role)
        val stored = entity.copy(id = 5, seq = 7).toStored()
        assertEquals(msg, stored.message)
        assertEquals(7, stored.seq)
        assertEquals(99, stored.createdAtMillis)
    }

    @Test
    fun `读到多出未知字段的旧数据不报错`() {
        val json = """[{"type":"text","text":"hi","future":1}]"""
        assertEquals(listOf<ContentBlock>(ContentBlock.Text("hi")), decodeBlocks(json))
        val avatar = decodeAvatar(encodeAvatar(Avatar.Emoji("a", 1)).replace("}", ""","extra":true}"""))
        assertEquals(Avatar.Emoji("a", 1), avatar)
    }

    @Test
    fun `默认 bot 有三个且至少一个打开手机工具组`() {
        val all = DefaultBots.create(1000)
        assertEquals(3, all.size)
        assertEquals(3, all.map { it.id }.toSet().size)
        assertEquals(3, all.map { it.name }.toSet().size)
        assertTrue(all.any { ToolGroups.PHONE in it.enabledToolGroups })
        assertTrue(all.all { it.persona.isNotBlank() && it.greeting.isNotBlank() })
    }
}
