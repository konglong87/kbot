package com.konglong.kbot.settings

import android.content.Context
import com.konglong.kbot.core.settings.SecretStore

/** W5 实现：Android Keystore 里的 AES-GCM 密钥加密后存进私有 SharedPreferences。构造函数不要改。 */
class KeystoreSecretStore(context: Context) : SecretStore {
    override suspend fun get(key: String): String? = TODO("W5 实现")
    override suspend fun put(key: String, value: String): Unit = TODO("W5 实现")
    override suspend fun remove(key: String): Unit = TODO("W5 实现")
}
