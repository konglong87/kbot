package com.konglong.kbot.shell.display

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class HostStateStoreTest {
    private val file = File.createTempFile("host", ".state").also { it.deleteOnExit() }

    @Test fun `开机次数没变时能读回端口和口令`() {
        HostStateStore(file) { 7 }.save(31234, "abc")
        val s = HostStateStore(file) { 7 }.load()
        assertNotNull(s)
        assertEquals(31234, s.port)
        assertEquals("abc", s.token)
    }

    @Test fun `开机次数变了状态作废并删掉文件`() {
        HostStateStore(file) { 7 }.save(31234, "abc")
        assertNull(HostStateStore(file) { 8 }.load())
        assertFalse(file.exists())
    }

    @Test fun `旧格式或损坏的状态作废`() {
        file.writeText("31234\nabc")
        assertNull(HostStateStore(file) { 7 }.load())
    }
}
