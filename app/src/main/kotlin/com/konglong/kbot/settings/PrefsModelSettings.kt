package com.konglong.kbot.settings

import android.content.Context
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.ProviderSettings
import com.konglong.kbot.core.settings.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** W5 实现：非敏感设置存 SharedPreferences，API Key 交给 [SecretStore]。构造函数不要改。 */
class PrefsModelSettings(context: Context, private val secrets: SecretStore) : ModelSettings {
    override fun observe(): Flow<List<ProviderSettings>> = flowOf(emptyList())
    override suspend fun save(settings: ProviderSettings, apiKey: String?): Unit = TODO("W5 实现")
    override suspend fun resolve(kind: ProviderKind): ProviderConfig? = TODO("W5 实现")
}
