package com.konglong.kbot.core.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

/** 把 HTTP 状态码和网络错误统一翻译成 [ModelException]。 */
internal object ModelErrors {
    private val contextMarkers = listOf(
        "context_length_exceeded", "prompt is too long", "maximum context length", "too many tokens",
        "context window", "input is too long", "input too long", "exceeds the maximum", "request too large",
        "上下文", "超出最大长度", "超过最大长度", "长度超限",
    )

    fun fromHttp(status: Int, body: String?, retryAfterHeader: String? = null): ModelException {
        val detail = upstreamMessage(body)
        val lower = (body ?: "").lowercase()
        val kind = when {
            status == 401 || status == 403 || status == 402 -> ModelException.Kind.AUTH
            status == 429 -> ModelException.Kind.RATE_LIMIT
            status == 529 || lower.contains("overloaded") -> ModelException.Kind.OVERLOADED
            status == 408 || status == 504 -> ModelException.Kind.NETWORK
            status in 500..599 -> ModelException.Kind.SERVER
            status == 413 || (status in 400..422 && contextMarkers.any { lower.contains(it) }) -> ModelException.Kind.CONTEXT_TOO_LONG
            status in 400..499 -> ModelException.Kind.BAD_REQUEST
            else -> ModelException.Kind.UNKNOWN
        }
        val text = if (detail.isBlank()) "模型服务返回 $status" else "模型服务返回 $status：$detail"
        return ModelException(kind, text, retryAfterMillis = parseRetryAfter(retryAfterHeader))
    }

    fun network(cause: Throwable): ModelException =
        ModelException(ModelException.Kind.NETWORK, "网络连接失败：${cause.message ?: cause.javaClass.simpleName}", cause = cause)

    /** 流中途出现 error 事件。 */
    fun fromStreamError(type: String?, message: String?): ModelException {
        val text = message?.takeIf { it.isNotBlank() } ?: type ?: "未知错误"
        val kind = when {
            type?.contains("overloaded", ignoreCase = true) == true -> ModelException.Kind.OVERLOADED
            type?.contains("rate", ignoreCase = true) == true -> ModelException.Kind.RATE_LIMIT
            type?.contains("auth", ignoreCase = true) == true || type?.contains("permission", ignoreCase = true) == true -> ModelException.Kind.AUTH
            type?.contains("invalid_request", ignoreCase = true) == true -> ModelException.Kind.BAD_REQUEST
            type?.contains("api_error", ignoreCase = true) == true || type?.contains("server", ignoreCase = true) == true -> ModelException.Kind.SERVER
            contextMarkers.any { text.lowercase().contains(it) } -> ModelException.Kind.CONTEXT_TOO_LONG
            else -> ModelException.Kind.UNKNOWN
        }
        return ModelException(kind, "模型服务出错：$text")
    }

    fun asModelException(e: Throwable): ModelException = when (e) {
        is ModelException -> e
        is IOException -> network(e)
        else -> ModelException(ModelException.Kind.UNKNOWN, "调用模型失败：${e.message ?: e.javaClass.simpleName}", cause = e)
    }

    /** 从错误响应体里取一句人话；解析不了就截一段原文。 */
    fun upstreamMessage(body: String?): String {
        if (body.isNullOrBlank()) return ""
        val parsed = runCatching { lenientJson.parseToJsonElement(body) }.getOrNull()
        if (parsed is JsonObject) {
            val error = parsed["error"]
            val fromError = when (error) {
                is JsonObject -> error["message"]?.runCatching { jsonPrimitive.contentOrNull }?.getOrNull()
                is JsonPrimitive -> error.contentOrNull
                else -> null
            }
            val msg = fromError ?: parsed["message"]?.runCatching { jsonPrimitive.contentOrNull }?.getOrNull()
            if (!msg.isNullOrBlank()) return msg.take(300)
        }
        return body.trim().take(300)
    }

    private fun parseRetryAfter(header: String?): Long? {
        val seconds = header?.trim()?.toDoubleOrNull() ?: return null
        return if (seconds < 0) null else (seconds * 1000).toLong()
    }
}
