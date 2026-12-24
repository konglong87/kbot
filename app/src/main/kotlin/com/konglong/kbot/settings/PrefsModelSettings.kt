package com.konglong.kbot.settings

import android.content.Context
import android.content.SharedPreferences
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.DefaultModels
import com.konglong.kbot.core.settings.ModelRoute
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.ProviderSettings
import com.konglong.kbot.core.settings.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 非敏感设置（地址、模型名）存 SharedPreferences，API Key 交给 [SecretStore]。
 *
 * [save] 的 apiKey 约定：null = 保持原来的密钥不动；空串 = 清除；其他 = 覆盖。
 * ANTHROPIC、OPENAI 和 OPENAI_COMPATIBLE 都要有密钥才算配好；OPENAI_COMPATIBLE 还要有地址和模型名。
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
        // 服务地址换了 host：已存的密钥是给原来那家的，不能跟着发往新地址，作废后要求重新输入
        val oldHost = hostOf(prefs.getString(baseUrlKey(kind), null))
        val newHost = hostOf(settings.baseUrl)
        // OpenAI 兼容没有默认地址：原来没填地址时密钥还没发往过任何地方，补上地址不算换 host
        val hostChanged = oldHost != newHost && !(kind == ProviderKind.OPENAI_COMPATIBLE && oldHost.isEmpty())
        withContext(Dispatchers.IO) {
            prefs.edit()
                .putString(baseUrlKey(kind), settings.baseUrl?.trim().orEmpty())
                .putString(modelKey(kind), settings.defaultModel.trim())
                .commit()
        }
        when {
            apiKey == null && hostChanged -> secrets.remove(secretKey(kind))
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

    override fun observeFallbacks(): Flow<List<ModelRoute>> = version.map { readFallbacks() }

    override suspend fun fallbacks(): List<ModelRoute> = readFallbacks()

    override suspend fun saveFallbacks(routes: List<ModelRoute>) {
        val cleaned = routes.map { it.copy(model = it.model?.trim()?.takeIf { m -> m.isNotEmpty() }) }.distinct()
        withContext(Dispatchers.IO) {
            prefs.edit().putString(FALLBACKS_KEY, RoutesJson.encodeToString(routesSerializer, cleaned)).commit()
        }
        version.value++
    }

    private fun readFallbacks(): List<ModelRoute> {
        val raw = prefs.getString(FALLBACKS_KEY, null) ?: return emptyList()
        return runCatching { RoutesJson.decodeFromString(routesSerializer, raw) }.getOrDefault(emptyList())
    }

    private suspend fun snapshot(): List<ProviderSettings> = listOf(
        read(ProviderKind.ANTHROPIC, hasApiKey = hasKey(ProviderKind.ANTHROPIC)),
        read(ProviderKind.OPENAI, hasApiKey = hasKey(ProviderKind.OPENAI)),
        read(ProviderKind.OPENAI_COMPATIBLE, hasApiKey = hasKey(ProviderKind.OPENAI_COMPATIBLE)),
        ProviderSettings(ProviderKind.FAKE, null, FAKE_MODEL, hasApiKey = false),
    )

    private suspend fun hasKey(kind: ProviderKind) = !secrets.get(secretKey(kind)).isNullOrBlank()

    private fun read(kind: ProviderKind, hasApiKey: Boolean): ProviderSettings {
        val fallbackModel = when (kind) {
            ProviderKind.ANTHROPIC -> DefaultModels.ANTHROPIC
            ProviderKind.OPENAI -> DefaultModels.OPENAI
            else -> ""
        }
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
        private const val FALLBACKS_KEY = "fallback_routes"
        private val RoutesJson = Json { ignoreUnknownKeys = true }
        private val routesSerializer = ListSerializer(ModelRoute.serializer())

        private fun baseUrlKey(kind: ProviderKind) = "${kind.name}.base_url"
        private fun modelKey(kind: ProviderKind) = "${kind.name}.model"

        /** 地址里的 host（小写）；空地址表示用该家默认地址，记为空串。解析不了时原样比较。 */
        internal fun hostOf(url: String?): String {
            val u = url?.trim().orEmpty()
            if (u.isEmpty()) return ""
            return runCatching { java.net.URI(u).host?.lowercase() }.getOrNull() ?: u.lowercase()
        }

        /** 密钥在 [SecretStore] 里的条目名，设置页要读后 4 位时用。 */
        fun secretKey(kind: ProviderKind) = "api_key.${kind.name}"
    }
}
