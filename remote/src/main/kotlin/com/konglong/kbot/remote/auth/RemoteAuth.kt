package com.konglong.kbot.remote.auth

import com.konglong.kbot.remote.RemoteClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

sealed interface PairResult {
    data class Success(val clientId: String, val token: String) : PairResult
    data class WrongCode(val remainingAttempts: Int) : PairResult
    data class Locked(val retryAfterSeconds: Int) : PairResult
    data object TooManyClients : PairResult
}

/**
 * 配对和令牌。
 * - 配对码 6 位数字，只能用一次：配对成功立刻换新码；全局连续输错 [globalFailureLimit] 次也换新码（防多台设备轮流猜）。
 * - 令牌 32 字节随机，只在配对那一次发给电脑；手机上只存 SHA-256 哈希。
 * 令牌和配对码都不写日志。
 */
class RemoteAuth(
    private val store: ClientStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val limiter: FailureLimiter = FailureLimiter(clock),
    private val globalFailureLimit: Int = 10,
    private val maxClients: Int = 20,
) {
    private val lock = Any()
    private var records: MutableList<StoredClient> = mutableListOf()
    private var globalFailures = 0
    private var lastPersistedSeen = HashMap<String, Long>()

    private val _code = MutableStateFlow(newCode())
    val pairingCode: StateFlow<String> = _code.asStateFlow()

    private val _clients = MutableStateFlow<List<RemoteClient>>(emptyList())
    val clients: StateFlow<List<RemoteClient>> = _clients.asStateFlow()

    fun load() = synchronized(lock) {
        records = store.load().toMutableList()
        publish()
    }

    fun refreshCode() {
        synchronized(lock) { globalFailures = 0 }
        _code.value = newCode()
    }

    fun pair(code: String, clientName: String, source: String): PairResult {
        synchronized(lock) {
            val locked = limiter.lockedForMillis(source)
            if (locked > 0) return PairResult.Locked(((locked + 999) / 1000).toInt())

            val matched = constantTimeEquals(code.trim(), _code.value)
            if (!matched) {
                val lockMs = limiter.recordFailure(source)
                if (++globalFailures >= globalFailureLimit) {
                    globalFailures = 0
                    _code.value = newCode()
                }
                return if (lockMs > 0) PairResult.Locked(((lockMs + 999) / 1000).toInt())
                else PairResult.WrongCode(limiter.remainingAttempts(source))
            }
            if (records.size >= maxClients) return PairResult.TooManyClients

            limiter.recordSuccess(source)
            globalFailures = 0
            val token = newToken()
            val now = clock()
            records.add(StoredClient(UUID.randomUUID().toString(), sanitizeName(clientName), hash(token), now, now))
            persist()
            publish()
            _code.value = newCode()
            return PairResult.Success(records.last().id, token)
        }
    }

    /** 令牌有效就返回对应电脑的 id，并记一下最近一次出现。 */
    fun authenticate(token: String?): String? {
        if (token.isNullOrEmpty() || token.length > 200) return null
        val h = hash(token)
        synchronized(lock) {
            val idx = records.indexOfFirst { it.tokenHash == h }
            if (idx < 0) return null
            val now = clock()
            val r = records[idx]
            records[idx] = r.copy(lastSeenAtMillis = now)
            // 最近出现时间每分钟最多落一次盘
            if (now - (lastPersistedSeen[r.id] ?: 0L) >= 60_000) {
                lastPersistedSeen[r.id] = now
                persist()
                publish()
            }
            return r.id
        }
    }

    fun revoke(clientId: String): Boolean = synchronized(lock) {
        val removed = records.removeAll { it.id == clientId }
        if (removed) {
            lastPersistedSeen.remove(clientId)
            persist()
            publish()
        }
        removed
    }

    fun isValidClient(clientId: String): Boolean = synchronized(lock) { records.any { it.id == clientId } }

    private fun persist() {
        try { store.save(records.toList()) } catch (_: Exception) { /* 存不上也不影响本次使用 */ }
    }

    private fun publish() {
        _clients.value = records.map { RemoteClient(it.id, it.name, it.pairedAtMillis, it.lastSeenAtMillis) }
    }

    private fun newCode(): String = "%06d".format(random.nextInt(1_000_000))

    private fun newToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        fun hash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        fun sanitizeName(raw: String): String {
            val cleaned = raw.filter { !it.isISOControl() }.trim().take(40)
            return cleaned.ifEmpty { "电脑" }
        }
    }
}
