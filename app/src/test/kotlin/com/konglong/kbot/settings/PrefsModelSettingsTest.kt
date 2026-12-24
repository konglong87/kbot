package com.konglong.kbot.settings

import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.DefaultModels
import com.konglong.kbot.core.settings.ProviderSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrefsModelSettingsTest {
    private val prefs = FakePrefs()
    private val secrets = MemorySecretStore()
    private val settings = PrefsModelSettings(prefs, secrets)

    private suspend fun of(kind: ProviderKind) = settings.observe().first().first { it.kind == kind }

    @Test
    fun `没配置时四家都在，Claude 和 OpenAI 用默认模型，都没有密钥`() = runTest {
        val all = settings.observe().first()
        assertEquals(listOf(ProviderKind.ANTHROPIC, ProviderKind.OPENAI, ProviderKind.OPENAI_COMPATIBLE, ProviderKind.FAKE), all.map { it.kind })
        assertEquals(DefaultModels.ANTHROPIC, of(ProviderKind.ANTHROPIC).defaultModel)
        assertEquals(DefaultModels.OPENAI, of(ProviderKind.OPENAI).defaultModel)
        assertTrue(all.none { it.hasApiKey })
    }

    @Test
    fun `FAKE 永远能解析，不需要密钥`() = runTest {
        assertEquals(ProviderConfig(ProviderKind.FAKE, "", null, "fake"), settings.resolve(ProviderKind.FAKE))
    }

    @Test
    fun `没有密钥时 resolve 返回 null`() = runTest {
        assertNull(settings.resolve(ProviderKind.ANTHROPIC))
    }

    @Test
    fun `保存 Claude 设置后能解析，baseUrl 可空`() = runTest {
        settings.save(ProviderSettings(ProviderKind.ANTHROPIC, null, "claude-sonnet-5-5", false), "sk-test-1234")
        val config = settings.resolve(ProviderKind.ANTHROPIC)!!
        assertEquals("sk-test-1234", config.apiKey)
        assertNull(config.baseUrl)
        assertEquals("claude-sonnet-5-5", config.defaultModel)
        assertTrue(of(ProviderKind.ANTHROPIC).hasApiKey)
    }

    @Test
    fun `密钥只进 SecretStore，不进普通偏好`() = runTest {
        settings.save(ProviderSettings(ProviderKind.ANTHROPIC, null, "m", false), "sk-secret-value")
        assertTrue(prefs.map.values.none { it.contains("sk-secret-value") })
        assertEquals("sk-secret-value", secrets.map[PrefsModelSettings.secretKey(ProviderKind.ANTHROPIC)])
    }

    @Test
    fun `apiKey 传 null 保持原密钥，传空串清除`() = runTest {
        val s = ProviderSettings(ProviderKind.ANTHROPIC, null, "m1", false)
        settings.save(s, "sk-keep")
        settings.save(s.copy(defaultModel = "m2"), null)
        assertEquals("sk-keep", settings.resolve(ProviderKind.ANTHROPIC)?.apiKey)
        assertEquals("m2", of(ProviderKind.ANTHROPIC).defaultModel)

        settings.save(s, "")
        assertFalse(of(ProviderKind.ANTHROPIC).hasApiKey)
        assertNull(settings.resolve(ProviderKind.ANTHROPIC))
    }

    @Test
    fun `OpenAI 兼容必须有地址和模型名`() = runTest {
        settings.save(ProviderSettings(ProviderKind.OPENAI_COMPATIBLE, null, "gpt-x", false), "sk-o")
        assertNull(settings.resolve(ProviderKind.OPENAI_COMPATIBLE))

        settings.save(ProviderSettings(ProviderKind.OPENAI_COMPATIBLE, " https://api.example.com/v1 ", "", false), null)
        assertNull(settings.resolve(ProviderKind.OPENAI_COMPATIBLE))

        settings.save(ProviderSettings(ProviderKind.OPENAI_COMPATIBLE, "https://api.example.com/v1", "gpt-x", false), null)
        val config = settings.resolve(ProviderKind.OPENAI_COMPATIBLE)!!
        assertEquals("https://api.example.com/v1", config.baseUrl)
        assertEquals("gpt-x", config.defaultModel)
        assertEquals("sk-o", config.apiKey)
    }

    @Test
    fun `空白地址存成 null`() = runTest {
        settings.save(ProviderSettings(ProviderKind.ANTHROPIC, "   ", "m", false), "k")
        assertNull(settings.resolve(ProviderKind.ANTHROPIC)!!.baseUrl)
    }

    @Test
    fun `保存 FAKE 什么都不写`() = runTest {
        settings.save(ProviderSettings(ProviderKind.FAKE, "x", "y", false), "k")
        assertTrue(prefs.map.isEmpty())
        assertTrue(secrets.map.isEmpty())
    }

    @Test
    fun `备用模型按顺序保存、去重，删掉后不再返回`() = kotlinx.coroutines.test.runTest {
        val a = com.konglong.kbot.core.settings.ModelRoute(ProviderKind.OPENAI_COMPATIBLE, " deepseek-flash ")
        val b = com.konglong.kbot.core.settings.ModelRoute(ProviderKind.ANTHROPIC, null)
        settings.saveFallbacks(listOf(a, b, a))
        kotlin.test.assertEquals(
            listOf(com.konglong.kbot.core.settings.ModelRoute(ProviderKind.OPENAI_COMPATIBLE, "deepseek-flash"), b),
            settings.fallbacks(),
        )
        settings.saveFallbacks(listOf(b))
        kotlin.test.assertEquals(listOf(b), settings.observeFallbacks().first())
    }

    // ---- 安全审查 H1：换了服务地址的 host，旧密钥不能跟着发过去 ----

    @Test
    fun `换了服务地址的 host，已存的密钥作废，必须重新输入`() = runTest {
        val kind = ProviderKind.OPENAI_COMPATIBLE
        settings.save(ProviderSettings(kind, "https://api.one.example/v1", "m", false), "sk-secret")
        assertEquals("sk-secret", settings.resolve(kind)?.apiKey)
        settings.save(ProviderSettings(kind, "https://evil.example/v1", "m", false), null)
        assertNull(settings.resolve(kind), "旧密钥不该跟着发往新地址")
        assertFalse(of(kind).hasApiKey)
    }

    @Test
    fun `同一个 host 只改路径或模型，密钥保留`() = runTest {
        val kind = ProviderKind.OPENAI_COMPATIBLE
        settings.save(ProviderSettings(kind, "https://api.one.example/v1", "m", false), "sk-secret")
        settings.save(ProviderSettings(kind, "https://API.one.example/v2/", "m2", false), null)
        assertEquals("sk-secret", settings.resolve(kind)?.apiKey)
    }

    @Test
    fun `换地址的同时输入了新密钥，用新的`() = runTest {
        val kind = ProviderKind.OPENAI_COMPATIBLE
        settings.save(ProviderSettings(kind, "https://api.one.example/v1", "m", false), "sk-old")
        settings.save(ProviderSettings(kind, "https://api.two.example/v1", "m", false), "sk-new")
        assertEquals("sk-new", settings.resolve(kind)?.apiKey)
    }

    @Test
    fun `Claude 从默认地址改成自定义地址，旧密钥也作废`() = runTest {
        val kind = ProviderKind.ANTHROPIC
        settings.save(ProviderSettings(kind, null, DefaultModels.ANTHROPIC, false), "sk-ant")
        settings.save(ProviderSettings(kind, "https://gateway.example/v1", DefaultModels.ANTHROPIC, false), null)
        assertNull(settings.resolve(kind))
    }

    @Test
    fun `OpenAI 只要密钥就能用，和兼容接口各存各的；换了地址密钥作废`() = runTest {
        settings.save(ProviderSettings(ProviderKind.OPENAI, null, "", false), "sk-own")
        assertEquals(ProviderConfig(ProviderKind.OPENAI, "sk-own", null, DefaultModels.OPENAI), settings.resolve(ProviderKind.OPENAI))
        assertNull(settings.resolve(ProviderKind.OPENAI_COMPATIBLE))
        settings.save(ProviderSettings(ProviderKind.OPENAI, "https://relay.example.com/v1", "", false), null)
        assertNull(settings.resolve(ProviderKind.OPENAI))
    }
}
