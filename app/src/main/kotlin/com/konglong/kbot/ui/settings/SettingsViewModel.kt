package com.konglong.kbot.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.ModelRoute
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.ProviderSettings
import com.konglong.kbot.core.settings.SecretStore
import com.konglong.kbot.settings.PrefsModelSettings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 设置页里一家模型的展示数据。密钥本身不出现，只有后 4 位。 */
data class ProviderUi(val settings: ProviderSettings, val keyTail: String?)

enum class FormError { KEY_REQUIRED, BASE_URL_REQUIRED, BASE_URL_INVALID, MODEL_REQUIRED }

/** 保存前的校验。返回 null 表示可以保存。 */
fun validateProviderForm(kind: ProviderKind, baseUrl: String, model: String, hasSavedKey: Boolean, newKey: String): FormError? {
    val url = baseUrl.trim()
    if (kind == ProviderKind.OPENAI_COMPATIBLE) {
        if (url.isEmpty()) return FormError.BASE_URL_REQUIRED
        if (!url.startsWith("http://") && !url.startsWith("https://")) return FormError.BASE_URL_INVALID
        if (model.isBlank()) return FormError.MODEL_REQUIRED
    } else if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
        return FormError.BASE_URL_INVALID
    }
    if (kind == ProviderKind.ANTHROPIC && model.isBlank()) return FormError.MODEL_REQUIRED
    if (!hasSavedKey && newKey.isBlank()) return FormError.KEY_REQUIRED
    return null
}

/** 已保存密钥只露出后 4 位；太短的不露，免得等于泄露整把。 */
fun keyTail(key: String?): String? = key?.trim()?.takeIf { it.length >= 12 }?.takeLast(4)

class SettingsViewModel(
    private val settings: ModelSettings,
    private val secrets: SecretStore,
) : ViewModel() {

    val providers: StateFlow<List<ProviderUi>> = settings.observe()
        .map { all ->
            all.filter { it.kind != ProviderKind.FAKE }.map { s ->
                ProviderUi(s, if (s.hasApiKey) keyTail(secrets.get(PrefsModelSettings.secretKey(s.kind))) else null)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 备用模型，按顺序。 */
    val fallbacks: StateFlow<List<ModelRoute>> = settings.observeFallbacks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addFallback(kind: ProviderKind, model: String) {
        val name = model.trim()
        if (name.isEmpty()) return
        viewModelScope.launch { settings.saveFallbacks(settings.fallbacks() + ModelRoute(kind, name)) }
    }

    fun removeFallback(index: Int) {
        viewModelScope.launch {
            val now = settings.fallbacks()
            if (index in now.indices) settings.saveFallbacks(now.filterIndexed { i, _ -> i != index })
        }
    }

    /** [newKey] 为空白表示不改密钥。 */
    fun save(kind: ProviderKind, baseUrl: String, model: String, newKey: String) {
        viewModelScope.launch {
            settings.save(
                ProviderSettings(kind, baseUrl.trim().ifEmpty { null }, model.trim(), hasApiKey = false),
                apiKey = newKey.trim().ifEmpty { null },
            )
        }
    }

    fun clearKey(kind: ProviderKind) {
        viewModelScope.launch {
            val current = settings.observe().first().firstOrNull { it.kind == kind }
            settings.save(
                current?.copy(hasApiKey = false) ?: ProviderSettings(kind, null, "", false),
                apiKey = "",
            )
        }
    }
}
