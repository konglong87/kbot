package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.repo.RoomBotRepository
import com.konglong.kbot.data.repo.RoomMessageRepository
import com.konglong.kbot.data.repo.RoomSessionRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomRepositoriesTest {
    private lateinit var db: KbotDatabase
    private var now = 1_000L
    private lateinit var bots: RoomBotRepository
    private lateinit var sessions: RoomSessionRepository
    private lateinit var messages: RoomMessageRepository
    private var idCounter = 0

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KbotDatabase::class.java)
            .addCallback(DefaultBotsCallback(clock = { 500L }))
            .allowMainThreadQueries()
            .build()
        bots = RoomBotRepository(db)
        sessions = RoomSessionRepository(db, clock = { now }, newId = { "s${++idCounter}" })
        messages = RoomMessageRepository(db, clock = { now })
    }

    @After
    fun tearDown() = db.close()

    private fun bot(id: String, name: String = id) = BotConfig(id, name, Avatar.Emoji("🙂", 0xFF000000), "persona", createdAtMillis = 1, updatedAtMillis = 1)

    @Test
    fun `首次创建数据库时有三个默认 bot`() = runTest {
        val all = bots.observeAll().first()
        assertEquals(3, all.size)
        assertTrue(all.any { ToolGroups.PHONE in it.enabledToolGroups })
        assertEquals(DefaultBots.create(0).map { it.id }, all.map { it.id })
    }

    @Test
    fun `bot 增改查删`() = runTest {
        bots.upsert(bot("x", "甲"))
        assertEquals("甲", bots.get("x")?.name)
        bots.upsert(bot("x", "乙"))
        assertEquals("乙", bots.observe("x").first()?.name)
        bots.delete("x")
        assertNull(bots.get("x"))
    }

    @Test
    fun `置顶排最前，其余按更新时间倒序`() = runTest {
        bots.upsert(bot("b"))
        now = 10; val a = sessions.create("b", "A")
        now = 20; val b = sessions.create("b", "B")
        now = 30; val c = sessions.create("b", "C")
        assertEquals(listOf("C", "B", "A"), sessions.observe(SessionQuery()).first().map { it.title })
        sessions.setPinned(a.id, true)
        assertEquals(listOf("A", "C", "B"), sessions.observe(SessionQuery()).first().map { it.title })
        // 整理动作不改更新时间
        assertEquals(10L, sessions.get(a.id)?.updatedAtMillis)
        assertNotNull(b)
        assertNotNull(c)
    }

    @Test
    fun `归档默认过滤，可选包含`() = runTest {
        bots.upsert(bot("b"))
        val a = sessions.create("b", "A")
        sessions.create("b", "B")
        sessions.setArchived(a.id, true)
        assertEquals(listOf("B"), sessions.observe(SessionQuery()).first().map { it.title })
        assertEquals(setOf("A", "B"), sessions.observe(SessionQuery(includeArchived = true)).first().map { it.title }.toSet())
    }

    @Test
    fun `按 bot 过滤`() = runTest {
        bots.upsert(bot("b1")); bots.upsert(bot("b2"))
        sessions.create("b1", "一"); sessions.create("b2", "二")
        assertEquals(listOf("二"), sessions.observe(SessionQuery(botId = "b2")).first().map { it.title })
    }

    @Test
    fun `搜索匹配标题和最近消息摘要`() = runTest {
        bots.upsert(bot("b"))
        val a = sessions.create("b", "订机票")
        val b = sessions.create("b", "随便聊聊")
        messages.append(b.id, ChatMessage.assistant("明天下雨记得带伞"))
        assertEquals(listOf("订机票"), sessions.observe(SessionQuery(search = "机票")).first().map { it.title })
        assertEquals(listOf("随便聊聊"), sessions.observe(SessionQuery(search = "带伞")).first().map { it.title })
        assertEquals(emptyList(), sessions.observe(SessionQuery(search = "不存在")).first())
        assertNotNull(a)
    }

    @Test
    fun `创建、改名、状态变化`() = runTest {
        bots.upsert(bot("b"))
        now = 5
        val s = sessions.create("b", "旧名", DisplayMode.VIRTUAL)
        assertEquals(SessionState.IDLE, s.state)
        assertEquals(DisplayMode.VIRTUAL, sessions.get(s.id)?.displayMode)
        sessions.rename(s.id, "新名")
        now = 50
        sessions.setState(s.id, SessionState.FAILED, "出错了")
        val got = sessions.observe(s.id).first()
        assertEquals("新名", got?.title)
        assertEquals(SessionState.FAILED, got?.state)
        assertEquals("出错了", got?.lastError)
        assertEquals(50L, got?.updatedAtMillis)
        sessions.setState(s.id, SessionState.RUNNING)
        assertNull(sessions.get(s.id)?.lastError)
    }

    @Test
    fun `改不存在的 session 不报错也不新建`() = runTest {
        sessions.rename("nope", "x")
        sessions.setState("nope", SessionState.RUNNING)
        assertNull(sessions.get("nope"))
    }

    @Test
    fun `删除 session 级联删除消息`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        messages.append(s.id, ChatMessage.user("hi"))
        sessions.delete(s.id)
        assertEquals(0, db.messages().list(s.id).size)
    }

    @Test
    fun `删除 bot 级联删除 session 和消息`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        messages.append(s.id, ChatMessage.user("hi"))
        bots.delete("b")
        assertNull(sessions.get(s.id))
        assertEquals(0, db.messages().list(s.id).size)
    }

    @Test
    fun `消息 seq 单调递增，各 session 互不影响`() = runTest {
        bots.upsert(bot("b"))
        val s1 = sessions.create("b", "A")
        val s2 = sessions.create("b", "B")
        val seqs = (1..5).map { messages.append(s1.id, ChatMessage.user("m$it")).seq }
        assertEquals(listOf(1L, 2, 3, 4, 5), seqs)
        assertEquals(1L, messages.append(s2.id, ChatMessage.user("x")).seq)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5"), messages.list(s1.id).map { it.text })
    }

    @Test
    fun `并发追加也不重复 seq`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        val seqs = (1..20).map { i -> async { messages.append(s.id, ChatMessage.user("m$i")).seq } }.awaitAll()
        assertEquals((1L..20L).toList(), seqs.sorted())
    }

    @Test
    fun `追加消息刷新摘要和更新时间，纯工具消息不覆盖摘要`() = runTest {
        bots.upsert(bot("b"))
        now = 1
        val s = sessions.create("b", "A")
        now = 100
        messages.append(s.id, ChatMessage.assistant("第一句\n  第二句"))
        assertEquals("第一句 第二句", sessions.get(s.id)?.lastPreview)
        assertEquals(100L, sessions.get(s.id)?.updatedAtMillis)
        now = 200
        messages.append(s.id, ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("t", listOf(ContentBlock.Text("ok"))))))
        assertEquals("第一句 第二句", sessions.get(s.id)?.lastPreview)
        assertEquals(200L, sessions.get(s.id)?.updatedAtMillis)
    }

    @Test
    fun `摘要过长会截断`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        messages.append(s.id, ChatMessage.user("字".repeat(200)))
        val preview = sessions.get(s.id)!!.lastPreview
        assertEquals(RoomMessageRepository.PREVIEW_MAX, preview.length)
        assertTrue(preview.endsWith("…"))
    }

    @Test
    fun `清空消息后 seq 从头开始并清掉摘要`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        messages.append(s.id, ChatMessage.user("hi"))
        messages.clear(s.id)
        assertEquals(emptyList(), messages.list(s.id))
        assertEquals("", sessions.get(s.id)?.lastPreview)
        assertEquals(1L, messages.append(s.id, ChatMessage.user("again")).seq)
    }

    @Test
    fun `observe 消息按 seq 排序并带落库信息`() = runTest {
        bots.upsert(bot("b"))
        val s = sessions.create("b", "A")
        now = 7
        messages.append(s.id, ChatMessage.user("a"))
        messages.append(s.id, ChatMessage.assistant("b"))
        val list = messages.observe(s.id).first()
        assertEquals(listOf(1L, 2L), list.map { it.seq })
        assertEquals(7L, list[0].createdAtMillis)
        assertEquals(Role.ASSISTANT, list[1].message.role)
    }
}
