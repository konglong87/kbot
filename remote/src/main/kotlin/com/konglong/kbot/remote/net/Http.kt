package com.konglong.kbot.remote.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** 一个解析好的 HTTP 请求。头部名统一小写。 */
class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val keepAlive: Boolean,
) {
    val isWebSocketUpgrade: Boolean
        get() = headers["upgrade"]?.equals("websocket", ignoreCase = true) == true &&
            headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", ignoreCase = true) } == true

    /** 取 `Authorization: Bearer xxx` 里的令牌。 */
    val bearerToken: String?
        get() = headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()?.takeIf { it.isNotEmpty() }
}

/** 请求不合法。[status] 是该回给对方的状态码。 */
class HttpParseException(val status: Int, message: String) : Exception(message)

object HttpParser {
    const val MAX_LINE = 8 * 1024
    const val MAX_HEADERS = 64
    const val DEFAULT_MAX_BODY = 256 * 1024

    /** 读一个请求。连接在第一个字节之前就关了，返回 null。 */
    fun read(input: InputStream, maxBody: Int = DEFAULT_MAX_BODY): HttpRequest? {
        var line = readLine(input, allowEofAtStart = true) ?: return null
        // 容忍请求之间多余的空行
        while (line.isEmpty()) line = readLine(input, allowEofAtStart = true) ?: return null

        val parts = line.split(' ')
        if (parts.size != 3) throw HttpParseException(400, "请求行格式不对")
        val (method, target, version) = parts
        if (!method.all { it in 'A'..'Z' } || method.length > 10) throw HttpParseException(400, "请求方法不对")
        if (version != "HTTP/1.1" && version != "HTTP/1.0") throw HttpParseException(505, "只支持 HTTP/1.0 和 1.1")
        if (!target.startsWith("/")) throw HttpParseException(400, "请求路径必须以 / 开头")

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val h = readLine(input, allowEofAtStart = false) ?: throw EOFException()
            if (h.isEmpty()) break
            if (headers.size >= MAX_HEADERS) throw HttpParseException(431, "头部太多")
            val idx = h.indexOf(':')
            if (idx <= 0) throw HttpParseException(400, "头部格式不对")
            val name = h.substring(0, idx).trim().lowercase()
            val value = h.substring(idx + 1).trim()
            val old = headers[name]
            if (old != null && name == "content-length" && old != value) throw HttpParseException(400, "Content-Length 冲突")
            headers[name] = value
        }
        if (headers.containsKey("transfer-encoding")) throw HttpParseException(501, "不支持分块上传")

        val length = headers["content-length"]?.let {
            if (it.isEmpty() || !it.all { c -> c in '0'..'9' } || it.length > 9) throw HttpParseException(400, "Content-Length 不对")
            it.toInt()
        } ?: 0
        if (length > maxBody) throw HttpParseException(413, "内容太大")
        val body = if (length == 0) ByteArray(0) else readFully(input, length)

        val qIdx = target.indexOf('?')
        val rawPath = if (qIdx >= 0) target.substring(0, qIdx) else target
        val rawQuery = if (qIdx >= 0) target.substring(qIdx + 1) else ""
        val path = decode(rawPath, plusIsSpace = false)
        if (path.contains('\u0000')) throw HttpParseException(400, "路径不合法")

        val connection = headers["connection"]?.lowercase().orEmpty()
        val keepAlive = if (version == "HTTP/1.0") connection.contains("keep-alive") else !connection.contains("close")
        return HttpRequest(method, path, parseQuery(rawQuery), headers, body, keepAlive)
    }

    fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val i = pair.indexOf('=')
            val k = decode(if (i >= 0) pair.substring(0, i) else pair, plusIsSpace = true)
            val v = if (i >= 0) decode(pair.substring(i + 1), plusIsSpace = true) else ""
            out.putIfAbsent(k, v)
        }
        return out
    }

    private fun decode(s: String, plusIsSpace: Boolean): String {
        val src = if (plusIsSpace) s else s.replace("+", "%2B")
        return try {
            URLDecoder.decode(src, "UTF-8")
        } catch (e: IllegalArgumentException) {
            throw HttpParseException(400, "地址编码不对")
        }
    }

    private fun readLine(input: InputStream, allowEofAtStart: Boolean): String? {
        val buf = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (buf.size() == 0 && allowEofAtStart) return null
                throw EOFException()
            }
            if (b == '\n'.code) break
            if (buf.size() >= MAX_LINE) throw HttpParseException(414, "一行太长")
            buf.write(b)
        }
        val bytes = buf.toByteArray()
        val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
        return String(bytes, 0, end, Charsets.ISO_8859_1)
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return out
    }
}

class HttpResponse(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    fun write(out: OutputStream, keepAlive: Boolean, headOnly: Boolean = false) {
        val head = StringBuilder()
        head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        contentType?.let { head.append("Content-Type: ").append(it).append("\r\n") }
        head.append("Content-Length: ").append(body.size).append("\r\n")
        head.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
        head.append("Cache-Control: no-store\r\n")
        head.append("X-Content-Type-Options: nosniff\r\n")
        head.append("Referrer-Policy: no-referrer\r\n")
        head.append("X-Frame-Options: DENY\r\n")
        for ((k, v) in headers) {
            require(k.none { it == '\r' || it == '\n' } && v.none { it == '\r' || it == '\n' }) { "头部里不能有换行" }
            head.append(k).append(": ").append(v).append("\r\n")
        }
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        if (!headOnly && body.isNotEmpty()) out.write(body)
        out.flush()
    }

    companion object {
        fun reason(status: Int): String = when (status) {
            101 -> "Switching Protocols"
            200 -> "OK"
            204 -> "No Content"
            304 -> "Not Modified"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            414 -> "URI Too Long"
            423 -> "Locked"
            426 -> "Upgrade Required"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"
            501 -> "Not Implemented"
            503 -> "Service Unavailable"
            505 -> "HTTP Version Not Supported"
            else -> "Status"
        }
    }
}
