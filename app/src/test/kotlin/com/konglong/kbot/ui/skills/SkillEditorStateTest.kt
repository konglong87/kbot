package com.konglong.kbot.ui.skills

import com.konglong.kbot.core.skill.BuiltinSkillProtectedException
import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.core.skill.SkillNameTakenException
import com.konglong.kbot.core.skill.SkillRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs

private class FakeSkills(initial: List<Skill> = emptyList()) : SkillRepository {
    val all = MutableStateFlow(initial)
    override fun observeAll(): Flow<List<Skill>> = all
    override suspend fun get(id: String) = all.value.firstOrNull { it.id == id }
    override suspend fun getAll(ids: Collection<String>) = all.value.filter { it.id in ids }
    override suspend fun upsert(skill: Skill) {
        if (all.value.any { it.id != skill.id && it.name.equals(skill.name, ignoreCase = true) }) throw SkillNameTakenException(skill.name)
        all.value = all.value.filter { it.id != skill.id } + skill
    }
    override suspend fun delete(id: String) {
        if (get(id)?.builtin == true) throw BuiltinSkillProtectedException(id)
        all.value = all.value.filter { it.id != id }
    }
}

class SkillEditorStateTest {
    private val mine = Skill("m1", "我的", "简介", "正文", createdAtMillis = 100, updatedAtMillis = 100)
    private val builtin = Skill("b1", "内置的", "简介", "内置正文", builtin = true, createdAtMillis = 1, updatedAtMillis = 1)

    private fun editor(repo: FakeSkills, id: String?, now: Long = 500) = SkillEditorState(repo, id, clock = { now }, newId = { "new" })

    @Test
    fun `新建：没写东西不算脏，名字和正文为空保存不了`() = runTest {
        val repo = FakeSkills()
        val e = editor(repo, null)
        e.load()
        assertTrue(e.loaded)
        assertFalse(e.dirty)
        assertEquals(SaveOutcome.NameBlank, e.save())
        e.changeName("  新技能 ")
        assertTrue(e.dirty)
        assertEquals(SaveOutcome.BodyBlank, e.save())
        assertTrue(repo.all.value.isEmpty())
    }

    @Test
    fun `新建并保存：内容去掉首尾空白，不是内置`() = runTest {
        val repo = FakeSkills()
        val e = editor(repo, null)
        e.changeName("  新技能 ")
        e.changeDescription(" 一句话 ")
        e.changeInstructions("\n步骤\n")
        assertEquals(SaveOutcome.Saved("new"), e.save())
        val saved = repo.all.value.single()
        assertEquals(Skill("new", "新技能", "一句话", "步骤", false, 500, 500), saved)
    }

    @Test
    fun `编辑自己的技能：保留创建时间，改动算脏，保存后不脏`() = runTest {
        val repo = FakeSkills(listOf(mine))
        val e = editor(repo, "m1")
        e.load()
        assertFalse(e.dirty)
        e.changeInstructions("改过的")
        assertTrue(e.dirty)
        assertIs<SaveOutcome.Saved>(e.save())
        assertFalse(e.dirty)
        assertEquals(100, repo.get("m1")?.createdAtMillis)
        assertEquals(500, repo.get("m1")?.updatedAtMillis)
        assertEquals("改过的", repo.get("m1")?.instructions)
    }

    @Test
    fun `重名时返回能直接显示的错误`() = runTest {
        val repo = FakeSkills(listOf(mine))
        val e = editor(repo, null)
        e.changeName("我的")
        e.changeInstructions("x")
        val r = assertIs<SaveOutcome.NameTaken>(e.save())
        assertTrue(r.message.contains("我的"))
    }

    @Test
    fun `内置技能只读，改不动，保存不写库`() = runTest {
        val repo = FakeSkills(listOf(builtin))
        val e = editor(repo, "b1")
        e.load()
        assertTrue(e.readOnly)
        e.changeName("改名")
        e.changeInstructions("改正文")
        assertEquals("内置的", e.name)
        assertFalse(e.dirty)
        e.delete()
        assertEquals(builtin, repo.get("b1"))
    }

    @Test
    fun `复制内置技能：新 id、加副本后缀、不是内置，原件不变`() = runTest {
        val repo = FakeSkills(listOf(builtin))
        val e = editor(repo, "b1")
        e.load()
        assertEquals("new", e.duplicate())
        val copy = repo.get("new")!!
        assertEquals("内置的（副本）", copy.name)
        assertEquals("内置正文", copy.instructions)
        assertFalse(copy.builtin)
        assertEquals(builtin, repo.get("b1"))
    }

    @Test
    fun `连续复制名字依次加序号`() {
        assertEquals("X（副本）", SkillEditorState.copyName("X", emptyList()))
        assertEquals("X（副本 2）", SkillEditorState.copyName("X", listOf("X（副本）")))
        assertEquals("X（副本 3）", SkillEditorState.copyName("X", listOf("x（副本）", "X（副本 2）")))
    }

    @Test
    fun `删除自己的技能`() = runTest {
        val repo = FakeSkills(listOf(mine))
        val e = editor(repo, "m1")
        e.load()
        e.delete()
        assertNull(repo.get("m1"))
    }

    @Test
    fun `技能不存在`() = runTest {
        val e = editor(FakeSkills(), "ghost")
        e.load()
        assertTrue(e.loaded)
        assertTrue(e.notFound)
    }
}
