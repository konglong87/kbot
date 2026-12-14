package com.konglong.kbot.shell.display

import java.io.File

/**
 * 小进程的端口和口令，连同写入时的开机次数存在应用私有目录。
 * 开机次数变了说明原来的小进程肯定已经不在，这份记录不能再信，读取时直接作废。
 */
internal class HostStateStore(private val file: File, private val bootCount: () -> Int) {

    class State(val port: Int, val token: String)

    fun load(): State? {
        val state = runCatching {
            val lines = file.readLines()
            if (lines[2].toInt() != bootCount()) null else State(lines[0].toInt(), lines[1]).takeIf { it.port > 0 && it.token.isNotEmpty() }
        }.getOrNull()
        if (state == null) file.delete()
        return state
    }

    fun save(port: Int, token: String) {
        file.writeText("$port\n$token\n${bootCount()}")
    }
}
