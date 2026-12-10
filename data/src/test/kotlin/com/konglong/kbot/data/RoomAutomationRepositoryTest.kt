package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.data.db.AutomationEntity
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.repo.RoomAutomationRepository
import com.konglong.kbot.data.repo.RoomBotRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAutomationRepositoryTest {
    private lateinit var db: KbotDatabase
    private lateinit var repo: RoomAutomationRepository
    private lateinit var bots: RoomBotRepository

    @Before
    fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), KbotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = RoomAutomationRepository(db)
        bots = RoomBotRepository(db)
        bots.upsert(bot("b1"))
        bots.upsert(bot("b2"))
    }

    @After
    fun tearDown() = db.close()

    private fun bot(id: String) = BotConfig(id, id, Avatar.Emoji("🙂", 0xFF000000), "persona", createdAtMillis = 1, updatedAtMillis = 1)

    private fun auto(
        id: String,
        botId: String = "b1",
        trigger: Trigger = Trigger.Daily(8, 30),
        enabled: Boolean = true,
        created: Long = 1,
    ) = Automation(id, botId, "标题$id", "做点事$id", trigger, createdAtMillis = created, updatedAtMillis = created, enabled = enabled)

    @Test
    fun `所有种类的触发条件都能原样存取`() = runTest {
        val triggers = listOf(
            Trigger.At(1_800_000_000_000),
            Trigger.Daily(8, 30),
            Trigger.Weekly(setOf(1, 3, 7), 9, 5),
            Trigger.Interval(45),
            Trigger.OnNotification("com.bank", "验证码"),
            Trigger.OnNotification(),
            Trigger.OnSessionFinished("s1"),
            Trigger.OnSessionFinished(),
        )
        triggers.forEachIndexed { i, t -> repo.upsert(auto("a$i", trigger = t)) }
        triggers.forEachIndexed { i, t -> assertEquals(t, repo.get("a$i")!!.trigger) }
    }

    @Test
    fun `字段全部落库，默认值正确`() = runTest {
        val a = Automation(
            "x", "b1", "吃药", "提醒用户吃药", Trigger.Daily(8, 0), sessionId = "s9", displayMode = DisplayMode.MAIN,
            enabled = false, lastRunAtMillis = 5, nextRunAtMillis = 9, createdAtMillis = 1, updatedAtMillis = 2,
        )
        repo.upsert(a)
        assertEquals(a, repo.get("x"))
        repo.upsert(auto("y"))
        val y = repo.get("y")!!
        assertEquals(DisplayMode.VIRTUAL, y.displayMode)
        assertNull(y.sessionId)
        assertNull(y.lastRunAtMillis)
    }

    @Test
    fun `upsert 同 id 是覆盖`() = runTest {
        repo.upsert(auto("a"))
        repo.upsert(auto("a").copy(title = "新标题", enabled = false, nextRunAtMillis = 42))
        val a = repo.get("a")!!
        assertEquals("新标题", a.title)
        assertEquals(42L, a.nextRunAtMillis)
        assertEquals(1, repo.observeAll().first().size)
    }

    @Test
    fun `按创建时间倒序，按 bot 过滤`() = runTest {
        repo.upsert(auto("old", "b1", created = 1))
        repo.upsert(auto("new", "b1", created = 3))
        repo.upsert(auto("other", "b2", created = 2))
        assertEquals(listOf("new", "other", "old"), repo.observeAll().first().map { it.id })
        assertEquals(listOf("new", "old"), repo.observeByBot("b1").first().map { it.id })
    }

    @Test
    fun `只列出启用的`() = runTest {
        repo.upsert(auto("on"))
        repo.upsert(auto("off", enabled = false))
        assertEquals(listOf("on"), repo.listEnabled().map { it.id })
    }

    @Test
    fun `删除，以及 bot 被删时级联删除`() = runTest {
        repo.upsert(auto("a", "b1"))
        repo.upsert(auto("b", "b2"))
        repo.delete("a")
        assertNull(repo.get("a"))
        bots.delete("b2")
        assertTrue(repo.observeAll().first().isEmpty())
    }

    @Test
    fun `读不出来的触发条件行被跳过，不影响其他行`() = runTest {
        repo.upsert(auto("good"))
        db.automations().upsert(
            AutomationEntity("bad", "b1", "坏的", "p", "{\"type\":\"from_the_future\"}", null, "VIRTUAL", true, null, null, 1, 1),
        )
        assertEquals(listOf("good"), repo.observeAll().first().map { it.id })
        assertEquals(listOf("good"), repo.listEnabled().map { it.id })
        assertNull(repo.get("bad"))
        assertFalse(repo.observeByBot("b1").first().any { it.id == "bad" })
    }
}
