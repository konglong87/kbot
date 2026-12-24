package com.konglong.kbot.ui.settings

import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.settings.FakePrefs
import com.konglong.kbot.settings.MemorySecretStore
import com.konglong.kbot.settings.PrefsModelSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @BeforeTest fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `校验 OpenAI 兼容：地址必填且要 http 开头`() {
        val k = ProviderKind.OPENAI_COMPATIBLE
        assertEquals(FormError.BASE_URL_REQUIRED, validateProviderForm(k, "", "m", true, ""))
        assertEquals(FormError.BASE_URL_INVALID, validateProviderForm(k, "ftp://x", "m", true, ""))
        assertEquals(FormError.MODEL_REQUIRED, validateProviderForm(k, "https://x/v1", " ", true, ""))
        assertEquals(FormError.KEY_REQUIRED, validateProviderForm(k, "https://x/v1", "m", false, " "))
        assertNull(validateProviderForm(k, "https://x/v1", "m", false, "sk"))
        assertNull(validateProviderForm(k, "http://192.168.1.2:8000/v1", "m", true, ""))
    }

    @Test
    fun `校验 Claude：地址可空，填了要合法`() {
        val k = ProviderKind.ANTHROPIC
        assertNull(validateProviderForm(k, "", "claude-opus-5-5", false, "sk"))
        assertEquals(FormError.BASE_URL_INVALID, validateProviderForm(k, "api.x.com", "m", true, ""))
        assertEquals(FormError.KEY_REQUIRED, validateProviderForm(k, "", "m", false, ""))
    }

    @Test
    fun `密钥后四位：太短的不露`() {
        assertEquals("wxyz", keyTail("sk-ant-abcdefgwxyz"))
        assertNull(keyTail("short"))
        assertNull(keyTail(null))
    }

    @Test
    fun `保存后设置页状态更新，只带后四位；清除后密钥没了`() = runTest {
        val secrets = MemorySecretStore()
        val settings = PrefsModelSettings(FakePrefs(), secrets)
        val vm = SettingsViewModel(settings, secrets)
        vm.providers.launchIn(backgroundScope)

        assertEquals(listOf(ProviderKind.ANTHROPIC, ProviderKind.OPENAI, ProviderKind.OPENAI_COMPATIBLE), vm.providers.first { it.isNotEmpty() }.map { it.settings.kind })

        vm.save(ProviderKind.ANTHROPIC, "", "claude-opus-5-5", "sk-ant-abcdefgwxyz")
        val saved = vm.providers.first { it[0].settings.hasApiKey }[0]
        assertEquals("wxyz", saved.keyTail)

        vm.clearKey(ProviderKind.ANTHROPIC)
        val cleared = vm.providers.first { !it[0].settings.hasApiKey }[0]
        assertNull(cleared.keyTail)
        assertNull(settings.resolve(ProviderKind.ANTHROPIC))
    }
}
