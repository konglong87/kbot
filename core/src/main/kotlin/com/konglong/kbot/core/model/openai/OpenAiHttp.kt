package com.konglong.kbot.core.model.openai

import com.konglong.kbot.core.model.ModelErrors
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.lenientJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
private const val MAX_ERROR_BYTES = 4096L

/** 发一个流式请求并读完响应。协程取消时断开连接；HTTP 错误和网络错误都翻译成 [ModelException]。 */
internal suspend fun <T> OkHttpClient.postForStream(url: String, config: ProviderConfig, body: JsonObject, read: suspend (Response) -> T): T {
    val request = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer ${config.apiKey}")
        .header("Accept", "text/event-stream")
        .post(body.toString().toRequestBody(JSON_TYPE))
        .build()
    val call = newCall(request)
    val onCancel = currentCoroutineContext().job.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
    try {
        val response = try {
            call.execute()
        } catch (e: IOException) {
            if (!currentCoroutineContext().isActive) throw CancellationException("已取消")
            throw ModelErrors.network(e)
        }
        return response.use { resp ->
            if (!resp.isSuccessful) {
                val text = runCatching { resp.peekBody(MAX_ERROR_BYTES).string() }.getOrNull()
                throw ModelErrors.fromHttp(resp.code, text, resp.header("Retry-After"))
            }
            try {
                read(resp)
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("已取消")
                throw ModelErrors.network(e)
            }
        }
    } finally {
        onCancel.dispose()
    }
}

/** 有的服务不认 stream=true，直接给整个 JSON；这时返回它，正常的事件流返回 null。 */
internal fun Response.wholeJson(): JsonObject? {
    val type = body?.contentType()?.toString().orEmpty()
    if (!type.contains("json", ignoreCase = true) || type.contains("event-stream", ignoreCase = true)) return null
    return parseJson(body!!.string())
}

/** 逐条读 SSE 的 data。返回 true 表示收到了 [DONE]。 */
internal suspend fun Response.forEachData(accept: suspend (JsonObject) -> Unit): Boolean {
    val source = body?.source() ?: throw ModelException(ModelException.Kind.SERVER, "模型服务返回了空响应")
    while (true) {
        currentCoroutineContext().ensureActive()
        val line = source.readUtf8Line() ?: return false
        if (!line.startsWith("data:")) continue
        val data = line.removePrefix("data:").trim()
        if (data.isEmpty()) continue
        if (data == "[DONE]") return true
        accept(parseJson(data))
    }
}

private fun parseJson(text: String): JsonObject =
    try {
        lenientJson.parseToJsonElement(text).jsonObject
    } catch (e: Exception) {
        throw ModelException(ModelException.Kind.SERVER, "模型服务返回了无法解析的数据：${text.take(120)}", cause = e)
    }

/** GPT-5.6 起在内容块上标缓存断点，不再靠会话标识提高命中率。认不出版本的按旧模型算。 */
internal fun usesCacheBreakpoints(model: String): Boolean {
    val (major, minor) = Regex("^gpt-(\\d+)(?:\\.(\\d+))?").find(model)?.destructured ?: return false
    return major.toInt() > 5 || (major.toInt() == 5 && (minor.toIntOrNull() ?: 0) >= 6)
}
