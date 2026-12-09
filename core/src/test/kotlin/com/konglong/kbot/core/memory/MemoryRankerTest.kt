package com.konglong.kbot.core.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryRankerTest {
    private val now = 100 * 24 * 3_600_000L
    private val day = 24 * 3_600_000L

    @Test
    fun `中文按二元组切词并丢掉虚字碎片`() {
        assertEquals(setOf("杭州", "州工", "工作"), MemoryText.tokens("用户在杭州工作"))
        assertEquals(setOf("不要", "要香", "香菜"), MemoryText.tokens("不要香菜"))
    }

    @Test
    fun `英文按词切分且不分大小写`() {
        assertEquals(setOf("kotlin", "android"), MemoryText.tokens("Kotlin, Android!"))
    }

    @Test
    fun `中英混排各切各的`() {
        assertEquals(setOf("喜欢", "kotlin", "语言"), MemoryText.tokens("喜欢Kotlin语言"))
    }

    @Test
    fun `空查询按最近更新排序`() {
        val items = listOf(
            memoryItem("old", "旧的事", updated = now - 5 * day),
            memoryItem("new", "新的事", updated = now - 1 * day),
            memoryItem("mid", "中间的事", updated = now - 3 * day),
        )
        assertEquals(listOf("new", "mid", "old"), MemoryRanker.rank(items, "", now, 10).map { it.id })
        assertEquals(listOf("new", "mid"), MemoryRanker.rank(items, "  ", now, 2).map { it.id })
    }

    @Test
    fun `没命中的不返回`() {
        val items = listOf(memoryItem("a", "用户住在杭州"), memoryItem("b", "用户不吃香菜"))
        assertEquals(listOf("b"), MemoryRanker.rank(items, "香菜", now, 10).map { it.id })
        assertTrue(MemoryRanker.rank(items, "足球", now, 10).isEmpty())
    }

    @Test
    fun `内容命中多的排前面`() {
        val items = listOf(
            memoryItem("one", "用户喜欢咖啡", updated = now),
            memoryItem("two", "用户每天早上喝美式咖啡，不加糖", updated = now),
        )
        assertEquals("two", MemoryRanker.rank(items, "早上喝咖啡", now, 10).first().id)
    }

    @Test
    fun `标签命中比内容命中权重高`() {
        val items = listOf(
            memoryItem("content", "周末常去爬山", updated = now),
            memoryItem("tag", "晚饭少吃主食", tags = listOf("爬山"), updated = now),
        )
        assertEquals("tag", MemoryRanker.rank(items, "爬山", now, 10).first().id)
    }

    @Test
    fun `单个字的查询靠子串也能找到`() {
        val items = listOf(memoryItem("a", "用户不吃辣"), memoryItem("b", "用户喜欢跑步"))
        assertEquals(listOf("a"), MemoryRanker.rank(items, "辣", now, 10).map { it.id })
    }

    @Test
    fun `置顶最近用过最近更新都加分`() {
        val base = memoryItem("base", "用户喜欢喝茶", updated = now - 60 * day)
        val pinned = memoryItem("pinned", "用户喜欢喝茶叶", pinned = true, updated = now - 60 * day)
        assertEquals("pinned", MemoryRanker.rank(listOf(base, pinned), "喝茶", now, 10).first().id)

        val used = memoryItem("used", "用户喜欢喝茶叶", updated = now - 60 * day, lastUsed = now - day)
        assertEquals("used", MemoryRanker.rank(listOf(base, used), "喝茶", now, 10).first().id)

        val fresh = memoryItem("fresh", "用户喜欢喝茶叶", updated = now - day)
        assertEquals("fresh", MemoryRanker.rank(listOf(base, fresh), "喝茶", now, 10).first().id)
    }

    @Test
    fun `加权不会让没命中的条目冒出来`() {
        val items = listOf(memoryItem("pinned", "用户住在杭州", pinned = true, updated = now, lastUsed = now))
        assertTrue(MemoryRanker.rank(items, "香菜", now, 10).isEmpty())
    }

    @Test
    fun `limit 生效`() {
        val items = (1..5).map { memoryItem("m$it", "用户喜欢咖啡$it", updated = now - it) }
        assertEquals(3, MemoryRanker.rank(items, "咖啡", now, 3).size)
        assertTrue(MemoryRanker.rank(items, "咖啡", now, 0).isEmpty())
    }

    @Test
    fun `相似度 换了标点算重复 说的不是一件事就不算`() {
        assertEquals(1.0, MemoryText.similarity("用户不吃香菜", "用户 不吃香菜。"))
        assertTrue(MemoryText.similarity("用户住杭州", "用户住在杭州") >= 0.6)
        assertTrue(MemoryText.similarity("用户住杭州", "用户在杭州工作") < 0.6)
        assertTrue(MemoryText.similarity("用户住杭州", "用户住上海") < 0.6)
    }
}
