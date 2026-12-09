package com.konglong.kbot.ui.bots

import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.repo.BotRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeBots(initial: List<BotConfig> = emptyList()) : BotRepository {
    val all = MutableStateFlow(initial)
    override fun observeAll(): Flow<List<BotConfig>> = all
    override fun observe(id: String): Flow<BotConfig?> = all.map { l -> l.firstOrNull { it.id == id } }
    override suspend fun get(id: String) = all.value.firstOrNull { it.id == id }
    override suspend fun upsert(bot: BotConfig) { all.value = all.value.filter { it.id != bot.id } + bot }
    override suspend fun delete(id: String) { all.value = all.value.filter { it.id != id } }
}

class BotEditorStateTest {
    private val deleted = mutableListOf<String>()
    private val existing = BotConfig("b1", "旧名", Avatar.Image("/f/old.jpg"), "人设", createdAtMillis = 100, updatedAtMillis = 100)

    private fun editor(repo: FakeBots, id: String?, now: Long = 500) = BotEditorState(repo, id, clock = { now }, deleteFile = { deleted += it })

    @Test
    fun `新建：未修改不算脏，名字为空保存不了`() = runTest {
        val repo = FakeBots()
        val e = editor(repo, null)
        e.load()
        assertTrue(e.loaded)
        assertFalse(e.dirty)
        assertNull(e.save())
        assertEquals(0, repo.all.value.size)
    }

    @Test
    fun `新建并保存`() = runTest {
        val repo = FakeBots()
        val e = editor(repo, null, now = 777)
        e.update { it.copy(name = "新bot", persona = "p") }
        assertTrue(e.dirty)
        val saved = assertNotNull(e.save())
        assertEquals(777L, saved.createdAtMillis)
        assertEquals(listOf(saved), repo.all.value)
        assertFalse(e.dirty)
    }

    @Test
    fun `编辑：保留创建时间，改动后保存`() = runTest {
        val repo = FakeBots(listOf(existing))
        val e = editor(repo, "b1")
        e.load()
        assertEquals("旧名", e.draft.name)
        e.update { it.copy(name = "新名") }
        e.save()
        val got = repo.all.value.single()
        assertEquals("新名", got.name)
        assertEquals(100L, got.createdAtMillis)
        assertEquals(500L, got.updatedAtMillis)
    }

    @Test
    fun `编辑不存在的 bot 标记 notFound`() = runTest {
        val e = editor(FakeBots(), "zzz")
        e.load()
        assertTrue(e.loaded)
        assertTrue(e.notFound)
    }

    @Test
    fun `换掉已保存的旧头像图片，保存后删旧文件`() = runTest {
        val repo = FakeBots(listOf(existing))
        val e = editor(repo, "b1")
        e.load()
        e.setImageAvatar("/f/new.jpg")
        assertTrue(deleted.isEmpty(), "没保存前旧文件不能动")
        e.save()
        assertEquals(listOf("/f/old.jpg"), deleted)
        e.cleanUp()
        assertEquals(listOf("/f/old.jpg"), deleted, "保存了的新图片不能被清掉")
    }

    @Test
    fun `导入图片后没保存就离开，图片被清掉`() = runTest {
        val e = editor(FakeBots(listOf(existing)), "b1")
        e.load()
        e.setImageAvatar("/f/tmp1.jpg")
        e.setImageAvatar("/f/tmp2.jpg") // 上一张未保存的立刻删
        assertEquals(listOf("/f/tmp1.jpg"), deleted)
        e.cleanUp()
        assertEquals(listOf("/f/tmp1.jpg", "/f/tmp2.jpg"), deleted)
        assertFalse("/f/old.jpg" in deleted)
    }

    @Test
    fun `删除 bot 同时删它的头像图片`() = runTest {
        val repo = FakeBots(listOf(existing))
        val e = editor(repo, "b1")
        e.load()
        e.delete()
        assertEquals(0, repo.all.value.size)
        assertEquals(listOf("/f/old.jpg"), deleted)
    }

    @Test
    fun `随机灵感可以撤销`() = runTest {
        val e = editor(FakeBots(), null)
        e.update { it.copy(name = "我写的", persona = "我的人设") }
        val before = e.draft
        e.applyIdea(PersonaIdeas.random(Random(3)))
        assertTrue(e.draft.name != "我写的")
        e.undoIdea()
        assertEquals(before, e.draft)
    }
}
