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
    /** 全局连续输错太多次，暂停配对，直到用户在手机上换码或重开服务。 */
    data object Paused : PairResult
}

/**
 * 配对和令牌。
 * - 配对码 6 位数字，只能用一次：配对成功立刻换新码；[codeTtlMillis] 内没人用也会作废换新。
 * - 全局连续输错 [globalFailureLimit] 次后暂停配对（这时输对也不行），只有用户在手机上「换一个」或重开服务才恢复（防多台设备轮流猜）。
 * - 令牌有效期 [tokenTtlMillis]，每次使用自动顺延；过期的令牌失效，必须重新配对。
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
    private val codeTtlMillis: Long = CODE_TTL_MILLIS,
    private val tokenTtlMillis: Long = TOKEN_TTL_MILLIS,
) {
    private val lock = Any()
    private var records: MutableList<StoredClient> = mutableListOf()
    private var globalFailures = 0
    private var lastPersistedSeen = HashMap<String, Long>()

    private var codeIssuedAt = clock()
    private val _code = MutableStateFlow(newCode())
    val pairingCode: StateFlow<String> = _code.asStateFlow()

    private val _paused = MutableStateFlow(false)
    /** 配对是否因为连续输错太多而暂停。 */
    val pairingPaused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _clients = MutableStateFlow<List<RemoteClient>>(emptyList())
    val clients: StateFlow<List<RemoteClient>> = _clients.asStateFlow()

    fun load() = synchronized(lock) {
        records = store.load().toMutableList()
        publish()
    }

    /** 用户手动换码或重开服务：换新码，同时解除暂停。 */
    fun refreshCode() {
        synchronized(lock) {
            globalFailures = 0
            _paused.value = false
            rotateCode()
        }
    }

    /** 配对码放太久就换掉；由定时器和每次配对请求调用。不会解除暂停。 */
    fun expireCodeIfNeeded() {
        synchronized(lock) { if (clock() - codeIssuedAt >= codeTtlMillis) rotateCode() }
    }

    private fun rotateCode() {
        codeIssuedAt = clock()
        _code.value = newCode()
    }

    fun pair(code: String, clientName: String, source: String): PairResult {
        synchronized(lock) {
            if (_paused.value) return PairResult.Paused
            if (clock() - codeIssuedAt >= codeTtlMillis) rotateCode()
            val locked = limiter.lockedForMillis(source)
            if (locked > 0) return PairResult.Locked(((locked + 999) / 1000).toInt())

            val matched = constantTimeEquals(code.trim(), _code.value)
            if (!matched) {
                val lockMs = limiter.recordFailure(source)
                if (++globalFailures >= globalFailureLimit) {
                    _paused.value = true
                    rotateCode()
                }
                return if (lockMs > 0) PairResult.Locked(((lockMs + 999) / 1000).toInt())
                else PairResult.WrongCode(limiter.remainingAttempts(source))
            }
            if (records.size >= maxClients) return PairResult.TooManyClients

            limiter.recordSuccess(source)
            globalFailures = 0
            val token = newToken()
            val now = clock()
            records.add(StoredClient(UUID.randomUUID().toString(), sanitizeName(clientName), hash(token), now, now, now + tokenTtlMillis))
            persist()
            publish()
            rotateCode()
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
            if (expiresAt(r) <= now) {
                // 过期的令牌顺手清掉，必须重新配对
                records.removeAt(idx)
                lastPersistedSeen.remove(r.id)
                persist()
                publish()
                return null
            }
            records[idx] = r.copy(lastSeenAtMillis = now, expiresAtMillis = now + tokenTtlMillis)
            // 最近出现时间和有效期每分钟最多落一次盘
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

    fun isValidClient(clientId: String): Boolean = synchronized(lock) {
        val now = clock()
        records.any { it.id == clientId && expiresAt(it) > now }
    }

    private fun expiresAt(r: StoredClient): Long = r.expiresAtMillis ?: ((r.lastSeenAtMillis ?: r.pairedAtMillis) + tokenTtlMillis)

    private fun persist() {
        try { store.save(records.toList()) } catch (_: Exception) { /* 存不上也不影响本次使用 */ }
    }

    private fun publish() {
        _clients.value = records.map { RemoteClient(it.id, it.name, it.pairedAtMillis, it.lastSeenAtMillis, expiresAt(it)) }
    }

    private fun newCode(): String = "%06d".format(random.nextInt(1_000_000))

    private fun newToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        const val CODE_TTL_MILLIS = 5 * 60_000L
        const val TOKEN_TTL_MILLIS = 30 * 24 * 3_600_000L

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
