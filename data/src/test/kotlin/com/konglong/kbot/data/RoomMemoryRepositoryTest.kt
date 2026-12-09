package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.memory.MemoryItem
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.repo.RoomBotRepository
import com.konglong.kbot.data.repo.RoomMemoryRepository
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
class RoomMemoryRepositoryTest {
    private lateinit var db: KbotDatabase
    private lateinit var repo: RoomMemoryRepository
    private val now = System.currentTimeMillis()
    private val day = 24 * 3_600_000L

    @Before
    fun setUp() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KbotDatabase::class.java).allowMainThreadQueries().build()
        val bots = RoomBotRepository(db)
        listOf("b1", "b2").forEach {
            bots.upsert(BotConfig(it, it, Avatar.Emoji("🙂", 0xFF000000), "p", createdAtMillis = 1, updatedAtMillis = 1))
        }
        repo = RoomMemoryRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private fun item(
        id: String,
        content: String,
        botId: String = "b1",
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        updated: Long = now,
        lastUsed: Long? = null,
    ) = MemoryItem(id, botId, content, tags, pinned, createdAtMillis = updated, updatedAtMillis = updated, lastUsedAtMillis = lastUsed)

    @Test
    fun `存取往返 标签保持顺序 逗号被清掉`() = runTest {
        repo.upsert(item("a", "用户不吃香菜", tags = listOf("饮食", "偏,好", " ", "饮食")))
        val got = assertNotNull(repo.get("a"))
        assertEquals("用户不吃香菜", got.content)
        assertEquals(listOf("饮食", "偏 好"), got.tags)
        assertEquals("b1", got.botId)
        assertNull(got.lastUsedAtMillis)
    }

    @Test
    fun `upsert 同一编号是覆盖`() = runTest {
        repo.upsert(item("a", "旧内容"))
        repo.upsert(item("a", "新内容", pinned = true))
        assertEquals("新内容", repo.get("a")!!.content)
        assertEquals(1, repo.observe("b1").first().size)
    }

    @Test
    fun `观察列表置顶在前 其次最近更新在前 且按 bot 隔离`() = runTest {
        repo.upsert(item("old", "旧的事", updated = now - 2 * day))
        repo.upsert(item("new", "新的事", updated = now - day))
        repo.upsert(item("pin", "置顶的事", pinned = true, updated = now - 5 * day))
        repo.upsert(item("other", "别的 bot 的事", botId = "b2"))
        assertEquals(listOf("pin", "new", "old"), repo.observe("b1").first().map { it.id })
        assertEquals(listOf("other"), repo.observe("b2").first().map { it.id })
    }

    @Test
    fun `pinned 只返回当前 bot 的置顶`() = runTest {
        repo.upsert(item("p1", "置顶一", pinned = true))
        repo.upsert(item("n1", "没置顶"))
        repo.upsert(item("p2", "别人的置顶", botId = "b2", pinned = true))
        assertEquals(listOf("p1"), repo.pinned("b1").map { it.id })
    }

    @Test
    fun `删除`() = runTest {
        repo.upsert(item("a", "要删的"))
        repo.delete("a")
        assertNull(repo.get("a"))
        repo.delete("a") // 再删一次不报错
    }

    @Test
    fun `markUsed 只更新指定的 空集合无事发生`() = runTest {
        repo.upsert(item("a", "甲"))
        repo.upsert(item("b", "乙"))
        repo.markUsed(emptyList(), 1L)
        repo.markUsed(listOf("a", "a", "不存在"), 77L)
        assertEquals(77L, repo.get("a")!!.lastUsedAtMillis)
        assertNull(repo.get("b")!!.lastUsedAtMillis)
    }

    @Test
    fun `markUsed 超过一批也能更新`() = runTest {
        val ids = (1..1_200).map { "m$it" }
        ids.forEach { repo.upsert(item(it, "第${it}条")) }
        repo.markUsed(ids, 5L)
        assertTrue(repo.observe("b1").first().all { it.lastUsedAtMillis == 5L })
    }

    @Test
    fun `search 中文二元组命中 并且不跨 bot`() = runTest {
        repo.upsert(item("a", "用户在杭州工作"))
        repo.upsert(item("b", "用户不吃香菜"))
        repo.upsert(item("c", "用户在杭州读的大学", botId = "b2"))
        assertEquals(listOf("a"), repo.search("b1", "杭州的天气", 8).map { it.id })
        assertEquals(listOf("b"), repo.search("b1", "别放香菜", 8).map { it.id })
        assertTrue(repo.search("b1", "足球", 8).isEmpty())
    }

    @Test
    fun `search 英文按词 并看标签`() = runTest {
        repo.upsert(item("a", "Prefers Kotlin over Java"))
        repo.upsert(item("b", "每周三晚上踢球", tags = listOf("football")))
        assertEquals(listOf("a"), repo.search("b1", "kotlin", 8).map { it.id })
        assertEquals(listOf("b"), repo.search("b1", "football", 8).map { it.id })
    }

    @Test
    fun `search 相关度之外还看置顶最近用过最近更新`() = runTest {
        repo.upsert(item("plain", "用户喜欢喝茶", updated = now - 90 * day))
        repo.upsert(item("pinned", "用户喜欢喝茶叶", pinned = true, updated = now - 90 * day))
        assertEquals("pinned", repo.search("b1", "喝茶", 8).first().id)

        repo.upsert(item("pinned", "用户喜欢喝茶叶", pinned = false, updated = now - 90 * day))
        repo.markUsed(listOf("plain"), now)
        assertEquals("plain", repo.search("b1", "喝茶", 8).first().id)
    }

    @Test
    fun `search 查询为空按最近更新 limit 生效`() = runTest {
        repo.upsert(item("a", "甲事", updated = now - 3 * day))
        repo.upsert(item("b", "乙事", updated = now - day))
        repo.upsert(item("c", "丙事", updated = now - 2 * day))
        assertEquals(listOf("b", "c", "a"), repo.search("b1", "", 8).map { it.id })
        assertEquals(listOf("b", "c"), repo.search("b1", "", 2).map { it.id })
    }

    @Test
    fun `删 bot 连带删记忆`() = runTest {
        repo.upsert(item("a", "会跟着消失"))
        RoomBotRepository(db).delete("b1")
        assertNull(repo.get("a"))
    }

    @Test
    fun `默认小满打开了记忆组`() {
        val butler = DefaultBots.create(0L).first { it.id == DefaultBots.PHONE_BUTLER_ID }
        assertTrue(ToolGroups.MEMORY in butler.enabledToolGroups)
        assertTrue(ToolGroups.PHONE in butler.enabledToolGroups)
    }
}
