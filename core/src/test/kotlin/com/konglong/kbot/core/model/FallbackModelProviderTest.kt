package com.konglong.kbot.core.model

import com.konglong.kbot.core.testsupport.FunctionProvider
import com.konglong.kbot.core.testsupport.Step
import com.konglong.kbot.core.testsupport.failWith
import com.konglong.kbot.core.testsupport.reply
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FallbackModelProviderTest {
    private var now = 0L
    private val switches = mutableListOf<String>()

    /** 记下每次被调用时请求里的模型名。 */
    private class Recording(private val answer: (String) -> Step) {
        val models = mutableListOf<String>()
        val provider = FunctionProvider { req -> models += req.model; answer(req.model) }
    }

    private fun fallback(vararg c: FallbackModelProvider.Candidate) =
        FallbackModelProvider(c.toList(), cooldownMillis = 60_000, clock = { now }) { from, to, _ -> switches += "${from.model}->${to.model}" }

    private suspend fun FallbackModelProvider.ask() =
        stream(ModelRequest("忽略", "sys", listOf(ChatMessage.user("hi")))).toList()
            .filterIsInstance<ModelStreamEvent.Completed>().single().response.message.text

    @Test
    fun `主模型限流时立刻换备用，并把模型名换成备用的`() = runTest {
        val primary = Recording { failWith(ModelException.Kind.RATE_LIMIT) }
        val backup = Recording { reply("我是备用") }
        val f = fallback(FallbackModelProvider.Candidate(primary.provider, "glm"), FallbackModelProvider.Candidate(backup.provider, "ds"))
        assertEquals("我是备用", f.ask())
        assertEquals(listOf("glm"), primary.models)
        assertEquals(listOf("ds"), backup.models)
        assertEquals(listOf("glm->ds"), switches)
    }

    @Test
    fun `冷却期内跳过主模型，过了冷却期再回来`() = runTest {
        var primaryDown = true
        val primary = Recording { if (primaryDown) failWith(ModelException.Kind.SERVER) else reply("主") }
        val backup = Recording { reply("备") }
        val f = fallback(FallbackModelProvider.Candidate(primary.provider, "glm"), FallbackModelProvider.Candidate(backup.provider, "ds"))
        assertEquals("备", f.ask())
        now += 30_000
        assertEquals("备", f.ask())
        assertEquals(1, primary.models.size, "冷却期内不该再调主模型")
        primaryDown = false
        now += 31_000
        assertEquals("主", f.ask())
    }

    @Test
    fun `模型没绑定这类不可重试的错误也会切换`() = runTest {
        val primary = Recording { Step.Fail(ModelException(ModelException.Kind.BAD_REQUEST, "模型服务返回 400：ResourcePoolNoMatchingBinding")) }
        val backup = Recording { reply("备") }
        val f = fallback(FallbackModelProvider.Candidate(primary.provider, "glm"), FallbackModelProvider.Candidate(backup.provider, "ds"))
        assertEquals("备", f.ask())
    }

    @Test
    fun `全都失败时优先抛可重试的错误，让循环退避后再试`() = runTest {
        val primary = Recording { Step.Fail(ModelException(ModelException.Kind.BAD_REQUEST, "没绑定")) }
        val backup = Recording { failWith(ModelException.Kind.RATE_LIMIT) }
        val f = fallback(FallbackModelProvider.Candidate(primary.provider, "glm"), FallbackModelProvider.Candidate(backup.provider, "ds"))
        val e = assertFailsWith<ModelException> { f.ask() }
        assertEquals(ModelException.Kind.RATE_LIMIT, e.kind)
        assertTrue(e.retryable)
    }

    @Test
    fun `全都在冷却时仍按原顺序兜底试一遍`() = runTest {
        var calls = 0
        val primary = Recording { calls++; if (calls == 1) failWith(ModelException.Kind.SERVER) else reply("主") }
        val backup = Recording { failWith(ModelException.Kind.SERVER) }
        val f = fallback(FallbackModelProvider.Candidate(primary.provider, "glm"), FallbackModelProvider.Candidate(backup.provider, "ds"))
        assertFailsWith<ModelException> { f.ask() }
        assertEquals("主", f.ask())
    }
}
