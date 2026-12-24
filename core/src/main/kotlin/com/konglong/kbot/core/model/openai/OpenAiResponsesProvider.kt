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
import com.konglong.kbot.core.model.parseToolInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * OpenAI 自家的 Responses 接口（`POST {baseUrl}/responses`，SSE 流式）。GPT 和 Codex 系列的新模型只有在这里才能调用工具。
 *
 * 服务端不留对话（store=false），每次带上完整历史；模型的推理内容由服务端加密后给我们，下一步原样带回去。
 */
class OpenAiResponsesProvider(
    private val config: ProviderConfig,
    // 推理模型开口前可能安静很久，读取超时要比通用接口长
    private val http: OkHttpClient = OpenAiCompatibleProvider.defaultClient().newBuilder().readTimeout(5, TimeUnit.MINUTES).build(),
) : ModelProvider {
    override val kind = ProviderKind.OPENAI

    private val endpoint = (config.baseUrl?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL).trimEnd('/') + "/responses"

    private val relayed = endpoint.toHttpUrlOrNull()?.host != "api.openai.com"

    /** 请求里可有可无的部分。服务不接受时逐个去掉。 */
    internal data class Extras(val cache: Boolean, val oldReasoning: Boolean)

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val extras = Extras(
            cache = request.worthCaching && endpoint !in refusesCacheHints,
            oldReasoning = request.cacheKey.orEmpty() !in staleReasoning,
        )
        var started = false
        suspend fun attempt(with: Extras) = call(request, with) { started = true; emit(it) }
        try {
            attempt(extras)
        } catch (e: ModelException) {
            // 已经给出过内容就不能重来，否则同一段话会出现两遍
            if (e.kind != ModelException.Kind.BAD_REQUEST || started) throw e
            // 换过密钥或模型后，以前那几轮的推理内容解不开：只带这一轮的
            if (extras.oldReasoning && "encrypted" in e.message.orEmpty().lowercase() && hasOldReasoning(request)) {
                request.cacheKey?.let { staleReasoning += it }
                attempt(extras.copy(oldReasoning = false))
                return@flow
            }
            // 有的中转不认识缓存参数：去掉再试，行就记住这个地址；还是不行说明另有原因，报最初的错
            if (!extras.cache) throw e
            try {
                attempt(extras.copy(cache = false))
                refusesCacheHints += endpoint
            } catch (second: ModelException) {
                throw if (second.kind == ModelException.Kind.BAD_REQUEST) e else second
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun call(request: ModelRequest, extras: Extras, emit: suspend (ModelStreamEvent) -> Unit) =
        http.postForStream(endpoint, config, buildRequestBody(request, extras)) { resp ->
            val acc = ResponseAccumulator()
            val whole = resp.wholeJson()
            if (whole != null) acc.acceptWhole(whole, emit) else resp.forEachData { event -> acc.accept(event, emit) }
            emit(ModelStreamEvent.Completed(acc.finish()))
        }

    // ---- 请求翻译 ----

    internal fun buildRequestBody(request: ModelRequest, extras: Extras = Extras(request.worthCaching, oldReasoning = true)): JsonObject = buildJsonObject {
        val breakpoints = usesCacheBreakpoints(request.model)
        put("model", request.model)
        put("stream", true)
        put("store", false)
        // 这个上限包含推理用掉的部分，给少了会还没开口就被截断
        put("max_output_tokens", maxOf(request.maxTokens, MIN_OUTPUT_TOKENS))
        request.temperature?.let { put("temperature", it) }
        // 官方的新模型不靠它；中转背后有多个账号，靠它把同一个会话送到同一处，实测命中明显更稳
        if (extras.cache && (!breakpoints || relayed)) request.cacheKey?.let { put("prompt_cache_key", it) }
        putJsonArray("input") {
            // 新模型会把顶层的 instructions 排到最后、每次按原价算，所以系统提示词放成最前面的 developer 消息
            val cut = request.stableSystemLength.coerceIn(0, request.system.length)
            val stable = request.system.substring(0, cut)
            if (stable.isNotBlank()) add(developer(stable, mark = extras.cache && breakpoints))
            request.system.substring(cut).takeIf { it.isNotBlank() }?.let { add(developer(it, mark = false)) }
            val turn = currentTurn(request)
            request.messages.forEachIndexed { i, m ->
                toItems(m, withReasoning = extras.oldReasoning || i > turn).forEach { add(it) }
            }
        }
        if (request.tools.isNotEmpty()) {
            putJsonArray("tools") {
                request.tools.forEach { spec ->
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put("name", spec.name)
                            put("description", spec.description)
                            put("parameters", spec.inputSchema)
                            // 我们的工具有可省略的参数，严格模式不允许
                            put("strict", false)
                        },
                    )
                }
            }
        }
    }

    private fun developer(text: String, mark: Boolean) = buildJsonObject {
        put("role", "developer")
        putJsonArray("content") {
            add(
                buildJsonObject {
                    inputText(text)
                    if (mark) putJsonObject("prompt_cache_breakpoint") { put("mode", "explicit") }
                },
            )
        }
    }

    private fun JsonObjectBuilder.inputText(text: String) { put("type", "input_text"); put("text", text) }

    /** 这一轮是从哪条消息开始的：最后一条用户自己说的话。 */
    private fun currentTurn(request: ModelRequest) =
        request.messages.indexOfLast { m -> m.role == Role.USER && m.content.none { it is ContentBlock.ToolResult } }

    private fun hasOldReasoning(request: ModelRequest) =
        request.messages.take(currentTurn(request).coerceAtLeast(0)).any { m -> m.content.any { it is ContentBlock.Reasoning } }

    private fun toItems(message: ChatMessage, withReasoning: Boolean): List<JsonObject> = when (message.role) {
        Role.ASSISTANT -> message.content.mapNotNull { block ->
            when (block) {
                is ContentBlock.Text -> block.text.takeIf { it.isNotEmpty() }?.let { text ->
                    buildJsonObject { put("role", "assistant"); put("content", text) }
                }
                is ContentBlock.ToolUse -> buildJsonObject {
                    put("type", "function_call")
                    put("call_id", block.id)
                    put("name", block.name)
                    put("arguments", block.input.toString())
                }
                is ContentBlock.Reasoning -> block.item.takeIf { withReasoning && block.owner == kind }
                is ContentBlock.Image, is ContentBlock.ToolResult -> null
            }
        }
        Role.USER -> buildList {
            message.content.filterIsInstance<ContentBlock.ToolResult>().forEach { add(toolOutput(it)) }
            val said = message.content.filter { (it is ContentBlock.Text && it.text.isNotEmpty()) || it is ContentBlock.Image }
            if (said.isNotEmpty()) add(buildJsonObject { put("role", "user"); putParts("content", said) })
        }
    }

    private fun toolOutput(result: ContentBlock.ToolResult) = buildJsonObject {
        put("type", "function_call_output")
        put("call_id", result.toolUseId)
        val prefix = if (result.isError) "错误：" else ""
        val text = result.content.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
        val images = result.content.filterIsInstance<ContentBlock.Image>()
        if (images.isEmpty()) put("output", prefix + text.ifEmpty { "（没有输出）" })
        else putParts("output", listOfNotNull(ContentBlock.Text(prefix + text).takeIf { it.text.isNotEmpty() }) + images)
    }

    private fun JsonObjectBuilder.putParts(name: String, blocks: List<ContentBlock>) = putJsonArray(name) {
        blocks.forEach { block ->
            add(
                buildJsonObject {
                    if (block is ContentBlock.Image) {
                        put("type", "input_image")
                        put("image_url", "data:${block.mediaType};base64,${block.base64}")
                    } else {
                        inputText((block as ContentBlock.Text).text)
                    }
                },
            )
        }
    }

    private companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
        const val MIN_OUTPUT_TOKENS = 25_000
        /** 试过、确认不认识缓存参数的地址。只记在内存里，重启后会再试一次。 */
        val refusesCacheHints: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** 旧推理内容已经解不开的会话。 */
        val staleReasoning: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}

/** 把 Responses 的事件流攒成助手消息。不认识的事件一律忽略。 */
internal class ResponseAccumulator {
    /** 按 output_index 排好的完整输出项。 */
    private val items = sortedMapOf<Int, JsonObject>()
    private val streamed = StringBuilder()
    private val announced = HashSet<String>()
    private var usage = Usage()
    private var stop: StopReason? = null

    suspend fun accept(event: JsonObject, emit: suspend (ModelStreamEvent) -> Unit) {
        when (event.string("type")) {
            "response.output_text.delta", "response.refusal.delta" -> text(event.string("delta"), emit)
            "response.output_item.added" -> announce(event.obj("item"), emit)
            "response.output_item.done" -> event.obj("item")?.let { item ->
                items[(event["output_index"] as? JsonPrimitive)?.intOrNull ?: items.size] = item
                announce(item, emit)
            }
            "response.completed", "response.incomplete", "response.failed" -> event.obj("response")?.let { finishWith(it) }
            "error" -> fail(event.obj("error") ?: event)
        }
    }

    /** 没按流式返回：整个响应对象一次给全。 */
    suspend fun acceptWhole(response: JsonObject, emit: suspend (ModelStreamEvent) -> Unit) {
        response.obj("error")?.let { fail(it) }
        finishWith(response)
        items.values.forEach { item ->
            announce(item, emit)
            if (item.string("type") == "message") text(spoken(item), emit)
        }
    }

    fun finish(): ModelResponse {
        val reason = stop ?: throw ModelException(ModelException.Kind.NETWORK, "模型的流式响应中途断开了")
        var refused = false
        val blocks = items.values.mapNotNull { item ->
            when (item.string("type")) {
                "reasoning" -> ContentBlock.Reasoning(ProviderKind.OPENAI, item)
                "function_call" -> ContentBlock.ToolUse(
                    item.string("call_id") ?: item.string("id") ?: return@mapNotNull null,
                    item.string("name") ?: return@mapNotNull null,
                    parseToolInput(item.string("arguments").orEmpty()),
                )
                "message" -> {
                    if (item.parts().any { it.string("type") == "refusal" }) refused = true
                    spoken(item)?.let { ContentBlock.Text(it) }
                }
                else -> null
            }
        }.toMutableList()
        // 个别中转只转发文字片段，不给完整的输出项
        if (streamed.isNotEmpty() && blocks.none { it is ContentBlock.Text }) blocks += ContentBlock.Text(streamed.toString())
        // 推理后面必须跟着它引出的回复或调用，单独一段带回去会被拒绝
        val content = if (blocks.all { it is ContentBlock.Reasoning }) emptyList() else blocks
        return ModelResponse(
            message = ChatMessage(Role.ASSISTANT, content),
            stopReason = when {
                reason != StopReason.END_TURN -> reason
                refused -> StopReason.REFUSAL
                content.any { it is ContentBlock.ToolUse } -> StopReason.TOOL_USE
                else -> StopReason.END_TURN
            },
            usage = usage,
        )
    }

    private fun finishWith(response: JsonObject) {
        response.obj("usage")?.let { u ->
            val details = u.obj("input_tokens_details")
            usage = Usage(u.long("input_tokens") ?: 0, u.long("output_tokens") ?: 0, details?.long("cached_tokens"), details?.long("cache_write_tokens"))
        }
        if (items.isEmpty()) (response["output"] as? JsonArray)?.forEachIndexed { i, item -> (item as? JsonObject)?.let { items[i] = it } }
        stop = when (response.string("status")) {
            "failed" -> fail(response.obj("error"))
            // 没说完就停了，里面的工具调用可能只有半截，一律按截断处理
            "incomplete" -> if (response.obj("incomplete_details")?.string("reason") == "content_filter") StopReason.REFUSAL else StopReason.MAX_TOKENS
            else -> StopReason.END_TURN
        }
    }

    private suspend fun text(piece: String?, emit: suspend (ModelStreamEvent) -> Unit) {
        if (piece.isNullOrEmpty()) return
        streamed.append(piece)
        emit(ModelStreamEvent.TextDelta(piece))
    }

    private suspend fun announce(item: JsonObject?, emit: suspend (ModelStreamEvent) -> Unit) {
        if (item?.string("type") != "function_call") return
        val id = item.string("call_id") ?: return
        val name = item.string("name") ?: return
        if (announced.add(id)) emit(ModelStreamEvent.ToolUseStarted(id, name))
    }

    private fun fail(error: JsonObject?): Nothing = throw ModelErrors.fromStreamError(error?.string("code") ?: error?.string("type"), error?.string("message"))

    private fun spoken(item: JsonObject): String? =
        item.parts().joinToString("") { it.string("text") ?: it.string("refusal").orEmpty() }.takeIf { it.isNotEmpty() }

    private fun JsonObject.parts() = (this["content"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    private fun JsonObject.obj(name: String) = this[name] as? JsonObject
    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(name: String) = (this[name] as? JsonPrimitive)?.longOrNull
}
