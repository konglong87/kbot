package com.konglong.kbot.core.model.openai

import com.konglong.kbot.core.model.ChatMessage
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.ModelErrors
import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ModelProvider
import com.konglong.kbot.core.model.ModelRequest
import com.konglong.kbot.core.model.ModelResponse
import com.konglong.kbot.core.model.ModelStreamEvent
import com.konglong.kbot.core.model.ProviderConfig
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.model.StopReason
import com.konglong.kbot.core.model.Usage
import com.konglong.kbot.core.model.lenientJson
import com.konglong.kbot.core.model.parseToolInput
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OpenAI 兼容接口（`POST {baseUrl}/chat/completions`，SSE 流式）。
 * 自己解析 SSE，容忍国内模型的各种偏差：不返回 usage、工具参数分很多段、缺 index、直接返回非流式 JSON 等。
 */
class OpenAiCompatibleProvider(
    private val config: ProviderConfig,
    private val http: OkHttpClient = defaultClient(),
) : ModelProvider {
    override val kind = ProviderKind.OPENAI_COMPATIBLE

    private val endpoint: String? =
        config.baseUrl?.takeIf { it.isNotBlank() }?.trimEnd('/')?.plus("/chat/completions")

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val endpoint = endpoint ?: throw ModelException(ModelException.Kind.BAD_REQUEST, "OpenAI 兼容接口还没填写服务地址")
        val body = buildRequestBody(request).toString().toRequestBody(JSON_TYPE)
        val httpRequest = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Accept", "text/event-stream")
            .post(body)
            .build()
        val call = http.newCall(httpRequest)
        val onCancel = currentCoroutineContext().job.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("已取消")
                throw ModelErrors.network(e)
            }
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val text = runCatching { resp.peekBody(MAX_ERROR_BYTES).string() }.getOrNull()
                    throw ModelErrors.fromHttp(resp.code, text, resp.header("Retry-After"))
                }
                try {
                    readBody(resp) { emit(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelException) {
                    throw e
                } catch (e: IOException) {
                    if (!currentCoroutineContext().isActive) throw CancellationException("已取消")
                    throw ModelErrors.network(e)
                }
            }
        } finally {
            onCancel.dispose()
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun readBody(resp: Response, emit: suspend (ModelStreamEvent) -> Unit) {
        val responseBody = resp.body ?: throw ModelException(ModelException.Kind.SERVER, "模型服务返回了空响应")
        val contentType = responseBody.contentType()?.toString().orEmpty()
        if (contentType.contains("json", ignoreCase = true) && !contentType.contains("event-stream", ignoreCase = true)) {
            // 有的服务不认 stream=true，直接给整个 JSON。
            val text = responseBody.string()
            val acc = ChunkAccumulator()
            acc.acceptWhole(parseJson(text), emit)
            emit(ModelStreamEvent.Completed(acc.finish(sawDone = true)))
            return
        }
        val acc = ChunkAccumulator()
        val source = responseBody.source()
        var sawDone = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty()) continue
            if (data == "[DONE]") {
                sawDone = true
                break
            }
            acc.acceptChunk(parseJson(data), emit)
        }
        emit(ModelStreamEvent.Completed(acc.finish(sawDone)))
    }

    private fun parseJson(text: String): JsonObject =
        try {
            lenientJson.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw ModelException(ModelException.Kind.SERVER, "模型服务返回了无法解析的数据：${text.take(120)}", cause = e)
        }

    // ---- 请求翻译 ----

    /** 怎么请这家服务缓存提示词。多数服务自动缓存，不需要也不一定认识额外参数，所以只对确定支持的地址和模型加。 */
    private enum class CacheStyle { AUTOMATIC, SESSION_KEY, MARK_SYSTEM, MARK_ALL }

    private val host = config.baseUrl?.toHttpUrlOrNull()?.host

    private fun cacheStyle(request: ModelRequest): CacheStyle = when {
        !request.worthCaching -> CacheStyle.AUTOMATIC
        host == "api.openai.com" && !routesByItself(request.model) -> CacheStyle.SESSION_KEY
        host == "openrouter.ai" && request.model.startsWith("anthropic/") -> CacheStyle.MARK_ALL
        host == "openrouter.ai" && request.model.startsWith("qwen/") -> CacheStyle.MARK_SYSTEM
        else -> CacheStyle.AUTOMATIC
    }

    /** GPT-5.6 起不再靠会话标识来提高命中率。 */
    private fun routesByItself(model: String): Boolean {
        val (major, minor) = Regex("^gpt-(\\d+)(?:\\.(\\d+))?").find(model)?.destructured ?: return false
        return major.toInt() > 5 || (major.toInt() == 5 && (minor.toIntOrNull() ?: 0) >= 6)
    }

    private fun systemMessage(request: ModelRequest, style: CacheStyle): JsonObject = buildJsonObject {
        put("role", "system")
        val cut = request.stableSystemLength.coerceIn(0, request.system.length)
        if ((style != CacheStyle.MARK_ALL && style != CacheStyle.MARK_SYSTEM) || cut == 0) {
            put("content", request.system)
            return@buildJsonObject
        }
        putJsonArray("content") {
            add(buildJsonObject { put("type", "text"); put("text", request.system.substring(0, cut)); put("cache_control", EPHEMERAL) })
            val rest = request.system.substring(cut)
            if (rest.isNotBlank()) add(buildJsonObject { put("type", "text"); put("text", rest) })
        }
    }

    internal fun buildRequestBody(request: ModelRequest): JsonObject = buildJsonObject {
        val style = cacheStyle(request)
        if (style == CacheStyle.SESSION_KEY) request.cacheKey?.let { put("prompt_cache_key", it) }
        // 由 OpenRouter 自动标在对话最后一块上，只有 Claude 模型支持
        if (style == CacheStyle.MARK_ALL) put("cache_control", EPHEMERAL)
        put("model", request.model)
        put("stream", true)
        putJsonObject("stream_options") { put("include_usage", true) }
        put("max_tokens", request.maxTokens)
        request.temperature?.let { put("temperature", it) }
        putJsonArray("messages") {
            if (request.system.isNotBlank()) {
                add(systemMessage(request, style))
            }
            request.messages.forEach { m -> toWireMessages(m).forEach { add(it) } }
        }
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray { request.tools.forEach { add(toWireTool(it)) } })
        }
    }

    private fun toWireTool(spec: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", spec.name)
            put("description", spec.description)
            put("parameters", spec.inputSchema)
        }
    }

    private fun toWireMessages(message: ChatMessage): List<JsonObject> = when (message.role) {
        Role.ASSISTANT -> listOf(assistantMessage(message))
        Role.USER -> userMessages(message)
    }

    private fun assistantMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", "assistant")
        val text = message.text
        if (text.isEmpty()) put("content", JsonNull) else put("content", text)
        val calls = message.toolUses
        if (calls.isNotEmpty()) {
            putJsonArray("tool_calls") {
                calls.forEach { call ->
                    add(
                        buildJsonObject {
                            put("id", call.id)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", call.name)
                                put("arguments", call.input.toString())
                            }
                        },
                    )
                }
            }
        }
    }

    /** 工具结果变成 role=tool 消息；结果里的图片和普通图文另起 user 消息。 */
    private fun userMessages(message: ChatMessage): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val extraImages = mutableListOf<ContentBlock.Image>()
        for (block in message.content) {
            if (block !is ContentBlock.ToolResult) continue
            val text = block.content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
            val images = block.content.filterIsInstance<ContentBlock.Image>()
            extraImages += images
            val shown = when {
                text.isNotEmpty() -> text
                images.isNotEmpty() -> "（结果是图片，见下一条消息）"
                else -> "（没有输出）"
            }
            out += buildJsonObject {
                put("role", "tool")
                put("tool_call_id", block.toolUseId)
                put("content", if (block.isError) "错误：$shown" else shown)
            }
        }
        val plain = message.content.filter { it is ContentBlock.Text || it is ContentBlock.Image }
        val plainImages = plain.filterIsInstance<ContentBlock.Image>()
        val allImages = extraImages + plainImages
        val plainText = plain.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
        if (allImages.isEmpty() && plainText.isNotEmpty()) {
            out += buildJsonObject { put("role", "user"); put("content", plainText) }
        } else if (allImages.isNotEmpty()) {
            out += buildJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    val lead = if (extraImages.isNotEmpty() && plainText.isEmpty()) "（工具返回的图片）" else plainText
                    if (lead.isNotEmpty()) add(buildJsonObject { put("type", "text"); put("text", lead) })
                    allImages.forEach { img ->
                        add(
                            buildJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", "data:${img.mediaType};base64,${img.base64}") }
                            },
                        )
                    }
                }
            }
        }
        return out
    }

    companion object {
        private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
        private const val MAX_ERROR_BYTES = 4096L
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            // 流式响应两个片段之间的最长间隔。
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/** 把流式片段（或一整个非流式响应）攒成助手消息。 */
internal class ChunkAccumulator {
    private class ToolBuilder(var id: String?, var name: String?) {
        val args = StringBuilder()
        var announced = false
    }

    private val text = StringBuilder()
    private val tools = sortedMapOf<Int, ToolBuilder>()
    private var lastToolIndex = -1
    private var finishReason: String? = null
    private var usage = Usage()
    private var generatedIds = 0

    suspend fun acceptChunk(chunk: JsonObject, emit: suspend (ModelStreamEvent) -> Unit) {
        checkError(chunk)
        parseUsage(chunk)?.let { usage = it }
        val choice = chunk["choices"]?.takeIf { it is JsonArray }?.jsonArray?.firstOrNull() as? JsonObject ?: return
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finishReason = it }
        val delta = choice["delta"] as? JsonObject ?: return
        acceptContent(delta["content"], emit)
        (delta["tool_calls"] as? JsonArray)?.forEach { acceptToolCall(it as? JsonObject, emit) }
    }

    /** 非流式响应：message 代替 delta，其余一样。 */
    suspend fun acceptWhole(response: JsonObject, emit: suspend (ModelStreamEvent) -> Unit) {
        checkError(response)
        parseUsage(response)?.let { usage = it }
        val choice = response["choices"]?.takeIf { it is JsonArray }?.jsonArray?.firstOrNull() as? JsonObject
            ?: throw ModelException(ModelException.Kind.SERVER, "模型服务的响应里没有 choices")
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finishReason = it }
        val message = choice["message"] as? JsonObject ?: return
        acceptContent(message["content"], emit)
        (message["tool_calls"] as? JsonArray)?.forEachIndexed { i, call ->
            val obj = call as? JsonObject ?: return@forEachIndexed
            // 非流式没有 index，按出现顺序。
            val withIndex = JsonObject(obj + ("index" to JsonPrimitive(i)))
            acceptToolCall(withIndex, emit)
        }
    }

    private suspend fun acceptContent(content: JsonElement?, emit: suspend (ModelStreamEvent) -> Unit) {
        val piece = when (content) {
            is JsonPrimitive -> content.contentOrNull
            // 个别服务把内容拆成 [{type:text,text:..}] 数组。
            is JsonArray -> content.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.joinToString("")
            else -> null
        }
        if (!piece.isNullOrEmpty()) {
            text.append(piece)
            emit(ModelStreamEvent.TextDelta(piece))
        }
    }

    private suspend fun acceptToolCall(call: JsonObject?, emit: suspend (ModelStreamEvent) -> Unit) {
        call ?: return
        val id = (call["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        val function = call["function"] as? JsonObject
        val name = (function?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        val args = (function?.get("arguments") as? JsonPrimitive)?.contentOrNull
        val explicitIndex = (call["index"] as? JsonPrimitive)?.intOrNull
        val index = explicitIndex ?: when {
            // 没给 index 时：带了新 id 或新名字就是新的一个调用，否则接着上一个。
            lastToolIndex < 0 -> 0
            id != null && tools[lastToolIndex]?.id != id && tools[lastToolIndex]?.id != null -> lastToolIndex + 1
            else -> lastToolIndex
        }
        lastToolIndex = index
        val builder = tools.getOrPut(index) { ToolBuilder(null, null) }
        if (id != null && builder.id == null) builder.id = id
        if (name != null && builder.name == null) builder.name = name
        if (!args.isNullOrEmpty()) builder.args.append(args)
        if (!builder.announced && builder.name != null) {
            builder.announced = true
            val useId = builder.id ?: "call_${++generatedIds}".also { builder.id = it }
            emit(ModelStreamEvent.ToolUseStarted(useId, builder.name!!))
        }
    }

    private fun checkError(chunk: JsonObject) {
        val error = chunk["error"] ?: return
        if (error is JsonNull) return
        val obj = error as? JsonObject
        val message = (obj?.get("message") as? JsonPrimitive)?.contentOrNull ?: (error as? JsonPrimitive)?.contentOrNull
        val type = (obj?.get("type") as? JsonPrimitive)?.contentOrNull ?: (obj?.get("code") as? JsonPrimitive)?.contentOrNull
        throw ModelErrors.fromStreamError(type, message)
    }

    private fun parseUsage(chunk: JsonObject): Usage? {
        val u = chunk["usage"] as? JsonObject ?: return null
        val input = (u["prompt_tokens"] as? JsonPrimitive)?.longOrNull ?: 0
        val output = (u["completion_tokens"] as? JsonPrimitive)?.longOrNull ?: 0
        // 各家字段名不同：多数放在 prompt_tokens_details 里，DeepSeek 直接放在外层
        val details = u["prompt_tokens_details"] as? JsonObject
        fun count(from: JsonObject?, vararg names: String) = names.firstNotNullOfOrNull { (from?.get(it) as? JsonPrimitive)?.longOrNull }
        return Usage(
            input, output,
            cacheReadTokens = count(details, "cached_tokens") ?: count(u, "prompt_cache_hit_tokens"),
            cacheWriteTokens = count(details, "cache_write_tokens", "cache_creation_input_tokens"),
        )
    }

    /**
     * 流结束时调用。收到 [DONE] 或者拿到了 finish_reason 都算正常结束；
     * 两样都没有说明连接中途断了，交给重试。
     */
    fun finish(sawDone: Boolean): ModelResponse {
        if (!sawDone && finishReason == null) {
            throw ModelException(ModelException.Kind.NETWORK, "模型的流式响应中途断开了")
        }
        val content = buildList<ContentBlock> {
            if (text.isNotEmpty()) add(ContentBlock.Text(text.toString()))
            tools.values.filter { it.name != null }.forEach { t ->
                add(ContentBlock.ToolUse(t.id ?: "call_${++generatedIds}", t.name!!, parseToolInput(t.args.toString())))
            }
        }
        val hasTools = content.any { it is ContentBlock.ToolUse }
        val reason = when (finishReason) {
            "tool_calls", "function_call" -> StopReason.TOOL_USE
            "length" -> StopReason.MAX_TOKENS
            "content_filter" -> StopReason.REFUSAL
            "stop" -> if (hasTools) StopReason.TOOL_USE else StopReason.END_TURN
            null -> if (hasTools) StopReason.TOOL_USE else StopReason.END_TURN
            else -> if (hasTools) StopReason.TOOL_USE else StopReason.OTHER
        }
        return ModelResponse(ChatMessage(Role.ASSISTANT, content), reason, usage)
    }
}
