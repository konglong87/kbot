package com.konglong.kbot.remote

import com.konglong.kbot.remote.auth.FailureLimiter
import com.konglong.kbot.remote.auth.FileClientStore
import com.konglong.kbot.remote.auth.PairResult
import com.konglong.kbot.remote.auth.RemoteAuth
import com.konglong.kbot.remote.auth.StoredClient
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FailureLimiterTest {
    private var now = 0L
    private fun limiter() = FailureLimiter({ now }, maxFailures = 3, baseLockMillis = 1000, maxLockMillis = 5000)

    @Test fun `连续错到上限就锁住 到时间自动解开`() {
        val l = limiter()
        assertEquals(0, l.recordFailure("a"))
        assertEquals(0, l.recordFailure("a"))
        assertEquals(1000, l.recordFailure("a"))
        assertEquals(1000, l.lockedForMillis("a"))
        now += 400
        assertEquals(600, l.lockedForMillis("a"))
        now += 600
        assertEquals(0, l.lockedForMillis("a"))
    }

    @Test fun `再犯锁的时间翻倍 有上限`() {
        val l = limiter()
        val locks = (1..5).map { round ->
            repeat(2) { l.recordFailure("a") }
            val lock = l.recordFailure("a")
            now += lock
            lock
        }
        assertEquals(listOf(1000L, 2000L, 4000L, 5000L, 5000L), locks)
    }

    @Test fun `不同来源互不影响 成功后清零`() {
        val l = limiter()
        repeat(3) { l.recordFailure("a") }
        assertEquals(0, l.lockedForMillis("b"))
        now += 1000
        l.recordSuccess("a")
        assertEquals(3, l.remainingAttempts("a"))
        repeat(2) { l.recordFailure("a") }
        assertEquals(1000, l.recordFailure("a"), "清零后从头计，锁定等级也重置")
    }

    @Test fun `记录的来源数有上限`() {
        val l = FailureLimiter({ now }, maxTracked = 10)
        repeat(100) { l.recordFailure("ip$it") }
        // 不崩、不无限增长即可；最早的被忘掉
        assertEquals(5, l.remainingAttempts("ip0"))
    }
}

class RemoteAuthTest {
    private var now = 1_000_000L
    private val store = InMemoryClientStore()
    private fun auth(globalLimit: Int = 10, max: Int = 20) =
        RemoteAuth(store, { now }, globalFailureLimit = globalLimit, maxClients = max).also { it.load() }

    @Test fun `配对码是 6 位数字`() {
        repeat(50) { assertTrue(Regex("\\d{6}").matches(auth().pairingCode.value)) }
    }

    @Test fun `正确配对发令牌 令牌能认出电脑 配对码随即作废`() {
        val a = auth()
        val code = a.pairingCode.value
        val r = assertIs<PairResult.Success>(a.pair(code, "我的 Mac", "10.0.0.2"))
        assertEquals(r.clientId, a.authenticate(r.token))
        assertNotEquals(code, a.pairingCode.value, "配对成功后换新码")
        assertEquals("我的 Mac", a.clients.value.single().name)
        // 旧码不能再用
        assertIs<PairResult.WrongCode>(a.pair(code, "别的电脑", "10.0.0.3"))
    }

    @Test fun `盘上只有令牌哈希`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        val saved = store.saved.single()
        assertNotEquals(r.token, saved.tokenHash)
        assertEquals(RemoteAuth.hash(r.token), saved.tokenHash)
        assertFalse(saved.toString().contains(r.token))
    }

    @Test fun `重启后凭令牌仍然有效`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        val b = RemoteAuth(store, { now }).also { it.load() }
        assertEquals(r.clientId, b.authenticate(r.token))
    }

    @Test fun `错令牌 空令牌 超长令牌都不通过`() {
        val a = auth()
        assertNull(a.authenticate(null))
        assertNull(a.authenticate(""))
        assertNull(a.authenticate("nope"))
        assertNull(a.authenticate("x".repeat(500)))
    }

    @Test fun `吊销后令牌立即失效`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        assertTrue(a.revoke(r.clientId))
        assertNull(a.authenticate(r.token))
        assertFalse(a.isValidClient(r.clientId))
        assertTrue(a.clients.value.isEmpty())
        assertTrue(store.saved.isEmpty())
        assertFalse(a.revoke(r.clientId))
    }

    @Test fun `输错 5 次被限流 即便后面输对也要等`() {
        val a = auth()
        repeat(4) { assertIs<PairResult.WrongCode>(a.pair("000000x", "x", "10.0.0.9")) }
        val locked = assertIs<PairResult.Locked>(a.pair("bad", "x", "10.0.0.9"))
        assertEquals(60, locked.retryAfterSeconds)
        assertIs<PairResult.Locked>(a.pair(a.pairingCode.value, "x", "10.0.0.9"))
        // 别的来源不受影响
        assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "10.0.0.10"))
        now += 61_000
        assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "10.0.0.9"))
    }

    @Test fun `多个来源轮流猜 全局累计到上限就换新码`() {
        val a = auth(globalLimit = 6)
        val before = a.pairingCode.value
        repeat(6) { assertIs<PairResult.WrongCode>(a.pair("x", "x", "ip$it")) }
        assertNotEquals(before, a.pairingCode.value)
    }

    @Test fun `手动刷新配对码`() {
        val a = auth()
        val c = a.pairingCode.value
        a.refreshCode()
        assertNotEquals(c, a.pairingCode.value)
        assertIs<PairResult.WrongCode>(a.pair(c, "x", "ip"))
    }

    @Test fun `已配对的电脑数有上限`() {
        val a = auth(max = 2)
        repeat(2) { assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip")) }
        assertIs<PairResult.TooManyClients>(a.pair(a.pairingCode.value, "x", "ip"))
    }

    @Test fun `电脑名字清洗`() {
        assertEquals("电脑", RemoteAuth.sanitizeName("  \u0007\n "))
        assertEquals("a".repeat(40), RemoteAuth.sanitizeName("a".repeat(100)))
        assertEquals("张三的 PC", RemoteAuth.sanitizeName(" 张三的\u0000 PC "))
    }

    @Test fun `最近出现时间随认证更新 但不是每次都落盘`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        a.authenticate(r.token) // 本次运行里第一次出现，会落一次盘
        val saves = store.saves
        now += 5_000
        a.authenticate(r.token)
        assertEquals(saves, store.saves)
        now += 61_000
        a.authenticate(r.token)
        assertEquals(saves + 1, store.saves)
        assertEquals(now, a.clients.value.single().lastSeenAtMillis)
    }
}

class FileClientStoreTest {
    @Test fun `读写和容错`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val f = File(dir, "c.json")
        val s = FileClientStore(f)
        assertTrue(s.load().isEmpty())
        val c = StoredClient("1", "mac", "hash", 5, null)
        s.save(listOf(c))
        assertEquals(listOf(c), FileClientStore(f).load())
        f.writeText("{坏掉的文件")
        assertTrue(s.load().isEmpty())
        dir.deleteRecursively()
    }
}

/** 令牌有效期、配对码有效期、全局失败暂停、限流表满。 */
class RemoteAuthHardeningTest {
    private var now = 1_000_000L
    private val store = InMemoryClientStore()
    private fun auth(globalLimit: Int = 10) =
        RemoteAuth(store, { now }, globalFailureLimit = globalLimit).also { it.load() }

    @Test fun `令牌过期后被拒 必须重新配对`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        assertEquals(now + RemoteAuth.TOKEN_TTL_MILLIS, a.clients.value.single().expiresAtMillis)
        now += RemoteAuth.TOKEN_TTL_MILLIS + 1
        assertNull(a.authenticate(r.token))
        assertFalse(a.isValidClient(r.clientId))
        assertTrue(a.clients.value.isEmpty())
        a.expireCodeIfNeeded()
        assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
    }

    @Test fun `常用的令牌会自动顺延有效期`() {
        val a = auth()
        val r = assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip"))
        repeat(3) {
            now += RemoteAuth.TOKEN_TTL_MILLIS - 1000
            assertEquals(r.clientId, a.authenticate(r.token))
        }
        assertEquals(now + RemoteAuth.TOKEN_TTL_MILLIS, a.clients.value.single().expiresAtMillis)
    }

    @Test fun `旧版本存下的没有有效期的记录按最近使用时间补算`() {
        val token = "old-token"
        store.save(listOf(StoredClient("1", "旧电脑", RemoteAuth.hash(token), now - 1000, now - 1000)))
        val a = auth()
        assertEquals(now - 1000 + RemoteAuth.TOKEN_TTL_MILLIS, a.clients.value.single().expiresAtMillis)
        assertEquals("1", a.authenticate(token))
        store.save(listOf(StoredClient("2", "很久没用", RemoteAuth.hash(token), now - 1000, now - 1000)))
        now += RemoteAuth.TOKEN_TTL_MILLIS
        assertNull(auth().authenticate(token))
    }

    @Test fun `配对码 5 分钟过期 旧码不能再用`() {
        val a = auth()
        val old = a.pairingCode.value
        now += RemoteAuth.CODE_TTL_MILLIS - 1
        assertEquals(old, a.pairingCode.value)
        now += 1
        assertIs<PairResult.WrongCode>(a.pair(old, "x", "ip"))
        assertNotEquals(old, a.pairingCode.value)
    }

    @Test fun `定时检查会把放太久的配对码换掉`() {
        val a = auth()
        val old = a.pairingCode.value
        now += RemoteAuth.CODE_TTL_MILLIS
        a.expireCodeIfNeeded()
        assertNotEquals(old, a.pairingCode.value)
    }

    @Test fun `全局连续输错到上限后暂停 输对也不行 直到换码`() {
        val a = auth(globalLimit = 6)
        repeat(6) { assertIs<PairResult.WrongCode>(a.pair("x", "x", "ip$it")) }
        assertTrue(a.pairingPaused.value)
        assertIs<PairResult.Paused>(a.pair(a.pairingCode.value, "x", "ip-new"))
        // 时间过去、定时换码都不会解除暂停
        now += RemoteAuth.CODE_TTL_MILLIS * 3
        a.expireCodeIfNeeded()
        assertIs<PairResult.Paused>(a.pair(a.pairingCode.value, "x", "ip-new"))
        a.refreshCode()
        assertFalse(a.pairingPaused.value)
        assertIs<PairResult.Success>(a.pair(a.pairingCode.value, "x", "ip-new"))
    }

    @Test fun `限流表满时仍在锁定期的记录不会被挤掉`() {
        val l = FailureLimiter({ now }, maxFailures = 1, baseLockMillis = 60_000, maxTracked = 4)
        repeat(4) { l.recordFailure("locked$it") }
        // 表里全是锁定中的：新来源被拒绝，老记录一条不少
        assertTrue(l.lockedForMillis("newcomer") > 0)
        assertTrue(l.recordFailure("newcomer") > 0)
        repeat(4) { assertTrue(l.lockedForMillis("locked$it") > 0, "locked$it 被挤掉了") }
    }

    @Test fun `限流表满时优先淘汰没锁定的旧记录`() {
        val l = FailureLimiter({ now }, maxFailures = 2, baseLockMillis = 60_000, maxTracked = 4)
        l.recordFailure("a"); l.recordFailure("a") // a 被锁
        l.recordFailure("b"); l.recordFailure("c"); l.recordFailure("d")
        l.recordFailure("e") // 表满，淘汰最旧的未锁定记录 b
        assertTrue(l.lockedForMillis("a") > 0)
        assertEquals(2, l.remainingAttempts("b"))
    }
}
