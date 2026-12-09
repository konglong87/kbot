package com.konglong.kbot.core.settings

import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import kotlinx.coroutines.flow.Flow

/** 加密存放密钥。Android 上用 Keystore 实现，密钥不出设备、不进数据库、不打日志。 */
interface SecretStore {
    suspend fun get(key: String): String?
    suspend fun put(key: String, value: String)
    suspend fun remove(key: String)
}

/** 每家模型的非敏感设置。 */
data class ProviderSettings(
    val kind: ProviderKind,
    val baseUrl: String? = null,
    val defaultModel: String,
    val hasApiKey: Boolean,
)

/** 模型设置：设置页读写它，session 运行时用 [resolve] 拿到能直接调用的配置。 */
interface ModelSettings {
    fun observe(): Flow<List<ProviderSettings>>
    suspend fun save(settings: ProviderSettings, apiKey: String? = null)
    /** 没配好（没有密钥）时返回 null。FAKE 不需要密钥。 */
    suspend fun resolve(kind: ProviderKind): ProviderConfig?
}

object DefaultModels {
    const val ANTHROPIC = "claude-opus-5-5"
}
