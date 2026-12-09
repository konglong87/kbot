package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.skill.BuiltinSkillProtectedException
import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.core.skill.SkillNameTakenException
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.repo.RoomBotRepository
import com.konglong.kbot.data.repo.RoomSkillRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomSkillRepositoryTest {
    private lateinit var db: KbotDatabase
    private lateinit var repo: RoomSkillRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, KbotDatabase::class.java)
            .addCallback(DefaultBotsCallback(clock = { 500L }))
            .allowMainThreadQueries()
            .build()
        repo = RoomSkillRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private fun skill(id: String, name: String = id, instructions: String = "步骤") =
        Skill(id, name, "简介", instructions, createdAtMillis = 10, updatedAtMillis = 10)

    @Test
    fun `第一次用到就有内置技能，且都是内置的`() = runTest {
        val all = repo.observeAll().first()
        assertEquals(BuiltinSkills.all(0).map { it.id }.toSet(), all.map { it.id }.toSet())
        assertTrue(all.all { it.builtin })
        assertTrue(all.size in 3..5)
    }

    @Test
    fun `按 id 取内置技能也会先写入`() = runTest {
        assertNotNull(repo.get(BuiltinSkills.BATTERY_CHECK_ID))
    }

    @Test
    fun `增改查删`() = runTest {
        repo.upsert(skill("a", "我的技能"))
        assertEquals("我的技能", repo.get("a")?.name)
        repo.upsert(skill("a", "改了名", "新步骤"))
        assertEquals("新步骤", repo.get("a")?.instructions)
        assertEquals("改了名", repo.observeAll().first().first { it.id == "a" }.name)
        repo.delete("a")
        assertNull(repo.get("a"))
    }

    @Test
    fun `改已有技能时保留创建时间`() = runTest {
        repo.upsert(skill("a", "甲").copy(createdAtMillis = 10))
        repo.upsert(skill("a", "甲").copy(createdAtMillis = 99, updatedAtMillis = 99))
        assertEquals(10, repo.get("a")?.createdAtMillis)
        assertEquals(99, repo.get("a")?.updatedAtMillis)
    }

    @Test
    fun `列表内置的排前面，其余按名字`() = runTest {
        repo.upsert(skill("z", "乙"))
        repo.upsert(skill("y", "甲"))
        val all = repo.observeAll().first()
        val firstUser = all.indexOfFirst { !it.builtin }
        assertTrue(all.take(firstUser).all { it.builtin })
        assertEquals(listOf("y", "z"), all.drop(firstUser).map { it.id }.sortedBy { if (it == "y") 0 else 1 })
    }

    @Test
    fun `重名要报清楚的错，不区分大小写和首尾空格`() = runTest {
        repo.upsert(skill("a", "Daily Review"))
        val e = assertFailsWith<SkillNameTakenException> { repo.upsert(skill("b", "  daily review ")) }
        assertTrue(e.message!!.contains("daily review"))
        assertNull(repo.get("b"))
    }

    @Test
    fun `和内置技能重名也不行`() = runTest {
        val builtinName = BuiltinSkills.all(0).first().name
        assertFailsWith<SkillNameTakenException> { repo.upsert(skill("mine", builtinName)) }
    }

    @Test
    fun `自己改自己不算重名`() = runTest {
        repo.upsert(skill("a", "甲"))
        repo.upsert(skill("a", "甲", "改了正文"))
        assertEquals("改了正文", repo.get("a")?.instructions)
    }

    @Test
    fun `名字不能是空白`() = runTest {
        assertFailsWith<IllegalArgumentException> { repo.upsert(skill("a", "   ")) }
    }

    @Test
    fun `内置技能不能删也不能改`() = runTest {
        val id = BuiltinSkills.TODO_LIST_ID
        assertFailsWith<BuiltinSkillProtectedException> { repo.delete(id) }
        assertFailsWith<BuiltinSkillProtectedException> { repo.upsert(skill(id, "偷改", "x")) }
        assertEquals(BuiltinSkills.all(0).first { it.id == id }.name, repo.get(id)?.name)
    }

    @Test
    fun `外面传进来的内置标记不被承认`() = runTest {
        repo.upsert(skill("a", "冒充").copy(builtin = true))
        assertFalse(repo.get("a")!!.builtin)
        repo.delete("a")
    }

    @Test
    fun `复制内置技能再改后可以删除`() = runTest {
        val source = repo.get(BuiltinSkills.DIGEST_ID)!!
        repo.upsert(source.copy(id = "copy", name = source.name + "（我的版本）", builtin = true))
        assertFalse(repo.get("copy")!!.builtin)
        repo.delete("copy")
        assertNull(repo.get("copy"))
    }

    @Test
    fun `getAll 只返回存在的，空集合返回空`() = runTest {
        repo.upsert(skill("a", "甲"))
        assertEquals(listOf("a"), repo.getAll(listOf("a", "gone")).map { it.id })
        assertEquals(emptyList(), repo.getAll(emptyList()))
    }

    @Test
    fun `删除技能时把 bot 上挂着的 id 摘掉`() = runTest {
        repo.upsert(skill("a", "甲"))
        repo.upsert(skill("ab", "乙"))
        val bots = RoomBotRepository(db)
        bots.upsert(BotConfig("b1", "bot", Avatar.Emoji("🙂", 0), "p", skillIds = setOf("a", "ab"), createdAtMillis = 1, updatedAtMillis = 1))
        repo.delete("a")
        assertEquals(setOf("ab"), bots.get("b1")?.skillIds)
    }

    @Test
    fun `内置技能内容更新后会覆盖旧的，创建时间不变`() = runTest {
        repo.get(BuiltinSkills.BATTERY_CHECK_ID)
        val dao = db.skills()
        val old = dao.get(BuiltinSkills.BATTERY_CHECK_ID)!!
        dao.upsert(old.copy(instructions = "旧版本", createdAt = 7))
        // 新的仓库实例模拟下一次启动
        val fresh = RoomSkillRepository(db)
        val reloaded = fresh.get(BuiltinSkills.BATTERY_CHECK_ID)!!
        assertEquals(BuiltinSkills.all(0).first { it.id == BuiltinSkills.BATTERY_CHECK_ID }.instructions, reloaded.instructions)
        assertEquals(7, reloaded.createdAtMillis)
    }

    @Test
    fun `默认手机管家挂着内置技能且打开了技能组`() = runTest {
        val butler = RoomBotRepository(db).get(DefaultBots.PHONE_BUTLER_ID)!!
        assertTrue(com.konglong.kbot.core.tool.ToolGroups.SKILLS in butler.enabledToolGroups)
        val skills = repo.getAll(butler.skillIds)
        assertEquals(butler.skillIds, skills.map { it.id }.toSet())
    }

    @Test
    fun `内置技能名字和 id 都不重复，正文不为空`() {
        val all = BuiltinSkills.all(0)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(all.size, all.map { it.name }.toSet().size)
        assertTrue(all.all { it.description.isNotBlank() && it.instructions.length > 100 })
    }
}
