package com.konglong.kbot.shell.adb

import com.konglong.kbot.shell.proto.SelfSignedCert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalAddressTest {
    private val own = { setOf(InetAddress.getByName("192.168.1.23"), InetAddress.getByName("fe80::1234")) }

    private val identity: AdbIdentity by lazy {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        AdbIdentity(kp, SelfSignedCert.create(kp, "t", ZonedDateTime.now().minusDays(1), ZonedDateTime.now().plusDays(1), BigInteger.ONE))
    }

    @Test fun `回环和本机网卡地址放行`() {
        for (h in listOf("127.0.0.1", "::1", "[::1]", "192.168.1.23", "fe80::1234%wlan0")) assertTrue(LocalAddress.isLocal(h, own), h)
    }

    @Test fun `别的主机和域名一律不认`() {
        for (h in listOf("192.168.1.99", "10.0.0.5", "8.8.8.8", "fe80::9999", "example.com", "localhost", "", "999.1.1.1")) {
            assertFalse(LocalAddress.isLocal(h, own), h)
        }
        assertFalse(LocalAddress.isLocal(null, own))
    }

    @Test fun `发现结果混入非本机地址时只取本机的`() {
        assertEquals("127.0.0.1", LocalAddress.pickLocal(listOf("192.168.1.99", "127.0.0.1"), own))
        assertEquals("192.168.1.23", LocalAddress.pickLocal(listOf("192.168.1.99", "192.168.1.23"), own))
        assertNull(LocalAddress.pickLocal(listOf("192.168.1.99", "10.0.0.8"), own))
        assertEquals("127.0.0.1", LocalAddress.pickLocal(emptyList(), own))
    }

    @Test fun `连接 adbd 拒绝非本机地址且不发起网络连接`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val e = assertFailsWith<AdbConnectException> {
            runBlocking { AdbConnector(identity).connect("203.0.113.7", 5555, scope) { } }
        }
        assertEquals(AdbConnectException.Reason.NOT_LOCAL, e.reason)
    }

    @Test fun `配对拒绝非本机地址`() {
        val e = assertFailsWith<PairingException> {
            runBlocking { PairingClient(identity).pair("203.0.113.7", 5555, "123456") }
        }
        assertTrue(e.message!!.contains("不在本机"))
    }
}
