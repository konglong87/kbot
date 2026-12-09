package com.konglong.kbot.settings

import android.content.Context
import android.content.SharedPreferences
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.DefaultModels
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.ProviderSettings
import com.konglong.kbot.core.settings.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 非敏感设置（地址、模型名）存 SharedPreferences，API Key 交给 [SecretStore]。
 *
 * [save] 的 apiKey 约定：null = 保持原来的密钥不动；空串 = 清除；其他 = 覆盖。
 * ANTHROPIC 和 OPENAI_COMPATIBLE 都要有密钥才算配好；OPENAI_COMPATIBLE 还要有地址和模型名。
 * FAKE 永远可用，不存任何东西。
 */
class PrefsModelSettings internal constructor(
    private val prefs: SharedPreferences,
    private val secrets: SecretStore,
) : ModelSettings {

    constructor(context: Context, secrets: SecretStore) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        secrets,
    )

    /** 每次保存后加一，让 [observe] 重新读一遍。 */
    private val version = MutableStateFlow(0)

    override fun observe(): Flow<List<ProviderSettings>> = version.map { snapshot() }

    override suspend fun save(settings: ProviderSettings, apiKey: String?) {
        val kind = settings.kind
        if (kind == ProviderKind.FAKE) return
        withContext(Dispatchers.IO) {
            prefs.edit()
                .putString(baseUrlKey(kind), settings.baseUrl?.trim().orEmpty())
                .putString(modelKey(kind), settings.defaultModel.trim())
                .commit()
        }
        when {
            apiKey == null -> Unit
            apiKey.isBlank() -> secrets.remove(secretKey(kind))
            else -> secrets.put(secretKey(kind), apiKey.trim())
        }
        version.value++
    }

    override suspend fun resolve(kind: ProviderKind): ProviderConfig? {
        if (kind == ProviderKind.FAKE) return ProviderConfig(ProviderKind.FAKE, "", null, FAKE_MODEL)
        val apiKey = secrets.get(secretKey(kind))?.takeIf { it.isNotBlank() } ?: return null
        val s = read(kind, hasApiKey = true)
        if (kind == ProviderKind.OPENAI_COMPATIBLE && (s.baseUrl == null || s.defaultModel.isBlank())) return null
        return ProviderConfig(kind, apiKey, s.baseUrl, s.defaultModel)
    }

    private suspend fun snapshot(): List<ProviderSettings> = listOf(
        read(ProviderKind.ANTHROPIC, hasApiKey = hasKey(ProviderKind.ANTHROPIC)),
        read(ProviderKind.OPENAI_COMPATIBLE, hasApiKey = hasKey(ProviderKind.OPENAI_COMPATIBLE)),
        ProviderSettings(ProviderKind.FAKE, null, FAKE_MODEL, hasApiKey = false),
    )

    private suspend fun hasKey(kind: ProviderKind) = !secrets.get(secretKey(kind)).isNullOrBlank()

    private fun read(kind: ProviderKind, hasApiKey: Boolean): ProviderSettings {
        val fallbackModel = if (kind == ProviderKind.ANTHROPIC) DefaultModels.ANTHROPIC else ""
        return ProviderSettings(
            kind = kind,
            baseUrl = prefs.getString(baseUrlKey(kind), null)?.takeIf { it.isNotBlank() },
            defaultModel = prefs.getString(modelKey(kind), null)?.takeIf { it.isNotBlank() } ?: fallbackModel,
            hasApiKey = hasApiKey,
        )
    }

    companion object {
        private const val PREFS_NAME = "kbot_model_settings"
        private const val FAKE_MODEL = "fake"

        private fun baseUrlKey(kind: ProviderKind) = "${kind.name}.base_url"
        private fun modelKey(kind: ProviderKind) = "${kind.name}.model"

        /** 密钥在 [SecretStore] 里的条目名，设置页要读后 4 位时用。 */
        fun secretKey(kind: ProviderKind) = "api_key.${kind.name}"
    }
}
