package com.konglong.kbot.ui.bots

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.tool.ToolGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotDraftTest {
    @Test
    fun `名字为空白不能保存`() {
        assertFalse(BotDraft(name = "  ").canSave)
        assertTrue(BotDraft(name = "甲").canSave)
    }

    @Test
    fun `转成 bot 时去掉首尾空白，空模型名变成 null`() {
        val bot = BotDraft(
            name = " 小满 ", persona = " 人设\n", tone = " 干脆 ", greeting = " 你好 ",
            provider = ProviderKind.OPENAI_COMPATIBLE, modelName = "  ",
            toolGroups = setOf(ToolGroups.PHONE),
        ).toConfig("id1", createdAtMillis = 1, nowMillis = 2)
        assertEquals("小满", bot.name)
        assertEquals("人设", bot.persona)
        assertEquals("干脆", bot.tone)
        assertEquals("你好", bot.greeting)
        assertEquals(ModelRef(ProviderKind.OPENAI_COMPATIBLE, null), bot.model)
        assertEquals(setOf(ToolGroups.PHONE), bot.enabledToolGroups)
        assertEquals(1L, bot.createdAtMillis)
        assertEquals(2L, bot.updatedAtMillis)
    }

    @Test
    fun `bot 和草稿来回转换不丢信息`() {
        val draft = BotDraft("名", Avatar.Image("/x/a.jpg"), "p", "t", "g", ProviderKind.FAKE, "m", setOf("phone", "future"))
        assertEquals(draft, draft.toConfig("i", 1, 2).toDraft())
    }

    @Test
    fun `新建草稿默认没有工具开关`() = assertNull(BotDraft().toConfig("i", 1, 1).enabledToolGroups.firstOrNull())

    @Test
    fun `采样率让缩小后的图仍不小于目标边长`() {
        assertEquals(1, AvatarFiles.sampleSize(800))
        assertEquals(2, AvatarFiles.sampleSize(1024))
        assertEquals(4, AvatarFiles.sampleSize(2500))
        assertEquals(1, AvatarFiles.sampleSize(100))
    }
}
