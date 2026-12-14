package com.konglong.kbot.remote.auth

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** 落盘的配对记录：只存令牌的哈希，手机上拿不回令牌本身。 */
@Serializable
data class StoredClient(
    val id: String,
    val name: String,
    val tokenHash: String,
    val pairedAtMillis: Long,
    val lastSeenAtMillis: Long? = null,
    /** 令牌有效期的终点；旧版本存下的记录没有这个字段，按最近一次使用时间补算。 */
    val expiresAtMillis: Long? = null,
)

interface ClientStore {
    fun load(): List<StoredClient>
    fun save(clients: List<StoredClient>)
}

/** 存在应用私有目录的一个 JSON 文件里。先写临时文件再改名，避免写一半断电损坏。 */
class FileClientStore(private val file: File) : ClientStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): List<StoredClient> = try {
        if (file.exists()) json.decodeFromString<List<StoredClient>>(file.readText()) else emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    override fun save(clients: List<StoredClient>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(clients))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
