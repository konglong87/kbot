package com.konglong.kbot.core.memory

import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.tool.Tool
import com.konglong.kbot.core.tool.ToolCall
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.core.tool.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryToolsTest {
    private val repo = FakeMemoryRepository()
    private var now = 5_000L
    private val tools = MemoryTools.create(repo) { now }.associateBy { it.spec.name }
    private val ctx = MemoryToolContext("b1")

    private suspend fun Tool.run(c: MemoryToolContext = ctx, build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): ToolResult =
        execute(ToolCall("t", spec.name, buildJsonObject(build)), c)

    private fun text(r: ToolResult) = (r.content.single() as ContentBlock.Text).text
    private fun tool(name: String) = tools.getValue(name)

    @Test
    fun `三个工具都在记忆组里 名字和 schema 齐全`() {
        assertEquals(setOf(MemoryTools.SAVE, MemoryTools.SEARCH, MemoryTools.FORGET), tools.keys)
        tools.values.forEach {
            assertEquals(ToolGroups.MEMORY, it.spec.group)
            assertEquals(JsonPrimitive("object"), it.spec.inputSchema["type"])
            assertTrue(it.spec.description.isNotBlank())
        }
        val required = (tool(MemoryTools.SAVE).spec.inputSchema["required"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf("content"), required)
    }

    @Test
    fun `记住一条 属于当前 bot 并带标签`() = runTest {
        val r = tool(MemoryTools.SAVE).run { put("content", " 用户不吃香菜 "); put("tags", "饮食，偏好, 饮食") }
        assertFalse(r.isError)
        val saved = repo.all.single()
        assertEquals("用户不吃香菜", saved.content)
        assertEquals("b1", saved.botId)
        assertEquals(listOf("饮食", "偏好"), saved.tags)
        assertEquals(5_000L, saved.createdAtMillis)
        assertTrue(text(r).contains(saved.id))
    }

    @Test
    fun `标签也接受数组`() = runTest {
        tool(MemoryTools.SAVE).execute(
            ToolCall("t", MemoryTools.SAVE, JsonObject(mapOf("content" to JsonPrimitive("用户养了一只猫"), "tags" to JsonArray(listOf(JsonPrimitive("宠物")))))),
            ctx,
        )
        assertEquals(listOf("宠物"), repo.all.single().tags)
    }

    @Test
    fun `和已有记忆高度重复时更新那一条`() = runTest {
        tool(MemoryTools.SAVE).run { put("content", "用户住杭州"); put("tags", "住址") }
        val id = repo.all.single().id
        now = 9_000L
        val r = tool(MemoryTools.SAVE).run { put("content", "用户住在杭州"); put("tags", "城市") }
        assertFalse(r.isError)
        val only = repo.all.single()
        assertEquals(id, only.id)
        assertEquals("用户住在杭州", only.content)
        assertEquals(listOf("住址", "城市"), only.tags)
        assertEquals(5_000L, only.createdAtMillis)
        assertEquals(9_000L, only.updatedAtMillis)
        assertTrue(text(r).contains("更新"))
    }

    @Test
    fun `新说的只是旧记忆的一部分时保留旧的长句`() = runTest {
        tool(MemoryTools.SAVE).run { put("content", "用户不吃香菜也不吃葱") }
        tool(MemoryTools.SAVE).run { put("content", "用户不吃香菜") }
        assertEquals("用户不吃香菜也不吃葱", repo.all.single().content)
    }

    @Test
    fun `不重复的就新增 保留置顶`() = runTest {
        repo.upsert(memoryItem("p", "用户住杭州", pinned = true))
        tool(MemoryTools.SAVE).run { put("content", "用户每天晨跑") }
        assertEquals(2, repo.all.size)
        tool(MemoryTools.SAVE).run { put("content", "用户住在杭州") }
        assertEquals(2, repo.all.size)
        assertTrue(repo.get("p")!!.pinned)
    }

    @Test
    fun `别的 bot 的相似记忆不会被更新`() = runTest {
        repo.upsert(memoryItem("other", "用户住杭州", botId = "b2"))
        tool(MemoryTools.SAVE).run { put("content", "用户住杭州") }
        assertEquals(2, repo.all.size)
        assertEquals("用户住杭州", repo.get("other")!!.content)
        assertEquals(1, repo.all.count { it.botId == "b1" })
    }

    @Test
    fun `空内容 过长 敏感内容都被拒绝`() = runTest {
        val save = tool(MemoryTools.SAVE)
        assertTrue(save.run { put("content", "  ") }.isError)
        assertTrue(save.run {}.isError)
        assertTrue(save.run { put("content", "好".repeat(MemoryTools.MAX_CONTENT + 1)) }.isError)
        assertTrue(save.run { put("content", "用户的银行卡 6222 0212 3456 7890 123") }.isError)
        assertTrue(save.run { put("content", "用户的支付密码是 8888") }.isError)
        assertTrue(save.run { put("content", "刚收到验证码 123456") }.isError)
        assertTrue(repo.all.isEmpty())
    }

    @Test
    fun `回想返回编号和内容 并记下用过`() = runTest {
        repo.upsert(memoryItem("a1", "用户不吃香菜", tags = listOf("饮食")))
        repo.upsert(memoryItem("a2", "用户住在杭州"))
        now = 7_000L
        val r = tool(MemoryTools.SEARCH).run { put("query", "香菜") }
        assertFalse(r.isError)
        assertEquals("[a1] 用户不吃香菜（标签：饮食）", text(r))
        assertEquals(7_000L, repo.get("a1")!!.lastUsedAtMillis)
        assertNull(repo.get("a2")!!.lastUsedAtMillis)
    }

    @Test
    fun `回想只看当前 bot 的记忆`() = runTest {
        repo.upsert(memoryItem("x", "用户不吃香菜", botId = "b2"))
        val r = tool(MemoryTools.SEARCH).run { put("query", "香菜") }
        assertTrue(text(r).contains("没有找到"))
    }

    @Test
    fun `回想不给关键词就返回最近的 并遵守 limit`() = runTest {
        repeat(4) { repo.upsert(memoryItem("m$it", "第${it}件事情", updated = 1_000L + it)) }
        val r = tool(MemoryTools.SEARCH).run { put("limit", 2) }
        assertEquals(listOf("[m3] 第3件事情", "[m2] 第2件事情"), text(r).lines())
    }

    @Test
    fun `一条记忆都没有时回想给出友好的话`() = runTest {
        assertEquals("还没有记住任何事。", text(tool(MemoryTools.SEARCH).run {}))
    }

    @Test
    fun `忘掉按编号删`() = runTest {
        repo.upsert(memoryItem("a1", "用户不吃香菜"))
        val r = tool(MemoryTools.FORGET).run { put("id", "a1") }
        assertFalse(r.isError)
        assertTrue(repo.all.isEmpty())
    }

    @Test
    fun `忘掉不存在的或别的 bot 的记忆会报错且不删`() = runTest {
        repo.upsert(memoryItem("x", "别人的事", botId = "b2"))
        assertTrue(tool(MemoryTools.FORGET).run { put("id", "x") }.isError)
        assertTrue(tool(MemoryTools.FORGET).run { put("id", "nope") }.isError)
        assertTrue(tool(MemoryTools.FORGET).run {}.isError)
        assertEquals(1, repo.all.size)
    }
}
