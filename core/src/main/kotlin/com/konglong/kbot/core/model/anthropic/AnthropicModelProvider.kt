package com.konglong.kbot.core.model.anthropic

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.Timeout
import com.anthropic.core.http.StreamResponse
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicRetryableException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.SseException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.RawMessageStreamEvent
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.ToolUseBlockParam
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
import com.konglong.kbot.core.model.toPlain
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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import com.anthropic.models.messages.StopReason as SdkStopReason

/**
 * Claude 提供方，走官方 Java SDK。SDK 是阻塞的：整条流放在 IO 线程上读，
 * 协程被取消时把底层响应关掉，阻塞的读就会立刻抛出来。
 */
class AnthropicModelProvider(
    private val config: ProviderConfig,
    clientOverride: AnthropicClient? = null,
) : ModelProvider {
    override val kind = ProviderKind.ANTHROPIC

    private val client: AnthropicClient by lazy {
        clientOverride ?: AnthropicOkHttpClient.builder()
            .apiKey(config.apiKey)
            .apply { config.baseUrl?.takeIf { it.isNotBlank() }?.let { baseUrl(it.trimEnd('/')) } }
            // 重试交给智能体循环，SDK 自己不重试，免得两层叠在一起。
            .maxRetries(0)
            .timeout(TIMEOUT)
            .build()
    }

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val job = currentCoroutineContext().job
        val response = openAdapting(request)
        val onCancel = job.invokeOnCompletion { cause -> if (cause != null) runCatching { response.close() } }
        try {
            val acc = StreamAccumulator()
            try {
                for (event in response) {
                    currentCoroutineContext().ensureActive()
                    acc.accept(event) { emit(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!currentCoroutineContext().isActive) throw CancellationException("已取消")
                throw translate(e)
            }
            emit(ModelStreamEvent.Completed(acc.finish()))
        } finally {
            onCancel.dispose()
            runCatching { response.close() }
        }
    }.flowOn(Dispatchers.IO)

    /** 走的不是官方地址。 */
    private val relayed = !config.baseUrl.isNullOrBlank() && "api.anthropic.com" !in config.baseUrl

    /** 先按最合适的方式发；服务不接受其中某一项时，去掉那一项再试，并记到应用重启。 */
    private fun openAdapting(request: ModelRequest): StreamResponse<RawMessageStreamEvent> {
        val model = "${config.baseUrl.orEmpty()} ${request.model}"
        // 思考也算在回复上限里，给少了会还没说完就被截断。调用方特意给得很小的（比如测试连接）照原样
        val roomy = request.maxTokens in ORDINARY_OUTPUT_TOKENS until ROOMY_OUTPUT_TOKENS && model !in lowOutputLimit
        val sent = if (roomy) request.copy(maxTokens = ROOMY_OUTPUT_TOKENS) else request
        val caching = request.worthCaching && config.baseUrl.orEmpty() !in refusesCacheMarks
        try {
            return open(sent, caching)
        } catch (e: ModelException) {
            if (e.kind != ModelException.Kind.BAD_REQUEST) throw e
            if (roomy && "max_tokens" in e.message.orEmpty()) {
                lowOutputLimit += model
                return openAdapting(request)
            }
            if (!caching || !relayed) throw e
            // 有的中转不认识缓存标记。去掉再试一次，行就记住这个地址；还是不行说明另有原因，报最初的错
            val plain = try { open(sent, caching = false) } catch (_: ModelException) { throw e }
            refusesCacheMarks += config.baseUrl.orEmpty()
            return plain
        }
    }

    private fun open(request: ModelRequest, caching: Boolean): StreamResponse<RawMessageStreamEvent> {
        val params = try {
            buildParams(request, caching)
        } catch (e: Exception) {
            throw ModelException(ModelException.Kind.BAD_REQUEST, "组装请求失败：${e.message}", cause = e)
        }
        return try {
            client.messages().createStreaming(params)
        } catch (e: Throwable) {
            throw translate(e)
        }
    }

    // ---- 请求翻译 ----

    /**
     * [caching] 时加三处缓存标记：系统提示词里每轮不变的部分（工具说明排在它前面，一起缓存）、整段系统提示词、对话的最后一块。
     * 对话每一步都往后长，下一步会读到上一步写下的那份。太短的内容服务端会忽略标记，不会报错。
     */
    internal fun buildParams(request: ModelRequest, caching: Boolean = false): MessageCreateParams {
        val builder = MessageCreateParams.builder()
            .model(request.model)
            .maxTokens(request.maxTokens.toLong())
        if (request.system.isNotBlank()) {
            if (caching) builder.systemOfTextBlockParams(cachedSystem(request)) else builder.system(request.system)
        }
        // 接口不接受空文本块；别家的推理内容它也看不懂
        val sendable = request.messages
            .map { m -> m.role to m.content.filterNot { (it is ContentBlock.Text && it.text.isEmpty()) || it is ContentBlock.Reasoning } }
            .filter { (_, blocks) -> blocks.isNotEmpty() }
        sendable.forEachIndexed { i, (role, blocks) ->
            val params = blocks.mapIndexed { j, block -> toBlockParam(block, mark = caching && i == sendable.lastIndex && j == blocks.lastIndex) }
            builder.addMessage(
                when (role) {
                    Role.USER -> MessageParam.ofUserOfContentBlockParams(params)
                    Role.ASSISTANT -> MessageParam.ofAssistantOfContentBlockParams(params)
                },
            )
        }
        request.tools.forEach { builder.addTool(toTool(it)) }
        return builder.build()
    }

    private fun cachedSystem(request: ModelRequest): List<TextBlockParam> {
        val cut = request.stableSystemLength.coerceIn(0, request.system.length)
        return listOf(request.system.substring(0, cut), request.system.substring(cut))
            .filter { it.isNotBlank() }
            .map { TextBlockParam.builder().text(it).cacheControl(CACHE).build() }
    }

    private fun toBlockParam(block: ContentBlock, mark: Boolean): ContentBlockParam = when (block) {
        is ContentBlock.Text -> ContentBlockParam.ofText(
            TextBlockParam.builder().text(block.text).apply { if (mark) cacheControl(CACHE) }.build(),
        )
        is ContentBlock.Image -> ContentBlockParam.ofImage(
            ImageBlockParam.builder().source(base64Source(block)).apply { if (mark) cacheControl(CACHE) }.build(),
        )
        is ContentBlock.ToolUse -> ContentBlockParam.ofToolUse(
            ToolUseBlockParam.builder()
                .id(block.id)
                .name(block.name)
                .input(
                    ToolUseBlockParam.Input.builder()
                        .putAllAdditionalProperties(block.input.mapValues { JsonValue.from(it.value.toPlain()) })
                        .build(),
                )
                .apply { if (mark) cacheControl(CACHE) }
                .build(),
        )
        is ContentBlock.ToolResult -> ContentBlockParam.ofToolResult(toolResultParam(block, mark))
        is ContentBlock.Reasoning -> error("发送前应当已经去掉")
    }

    private fun base64Source(block: ContentBlock.Image): Base64ImageSource =
        Base64ImageSource.builder()
            .data(block.base64)
            .mediaType(Base64ImageSource.MediaType.of(block.mediaType))
            .build()

    private fun toolResultParam(block: ContentBlock.ToolResult, mark: Boolean): ToolResultBlockParam {
        val builder = ToolResultBlockParam.builder().toolUseId(block.toolUseId)
        if (mark) builder.cacheControl(CACHE)
        if (block.isError) builder.isError(true)
        val parts = block.content.filter { (it is ContentBlock.Text && it.text.isNotEmpty()) || it is ContentBlock.Image }
        when {
            parts.isEmpty() -> builder.content("（没有输出）")
            parts.none { it is ContentBlock.Image } ->
                builder.content(parts.joinToString("\n") { (it as ContentBlock.Text).text })
            else -> builder.contentOfBlocks(
                parts.map {
                    when (it) {
                        is ContentBlock.Image -> ToolResultBlockParam.Content.Block.ofImage(base64Source(it))
                        else -> ToolResultBlockParam.Content.Block.ofText((it as ContentBlock.Text).text)
                    }
                },
            )
        }
        return builder.build()
    }

    private fun toTool(spec: ToolSpec): Tool {
        val schema = spec.inputSchema
        val inputSchema = Tool.InputSchema.builder().type(JsonValue.from("object"))
        (schema["properties"] as? JsonObject)?.let { props ->
            inputSchema.properties(
                Tool.InputSchema.Properties.builder()
                    .putAllAdditionalProperties(props.mapValues { JsonValue.from(it.value.toPlain()) })
                    .build(),
            )
        }
        (schema["required"] as? JsonArray)?.let { req ->
            inputSchema.required(req.mapNotNull { it.jsonPrimitive.contentOrNull })
        }
        // 其余字段（additionalProperties 等）原样带上。
        schema.filterKeys { it != "type" && it != "properties" && it != "required" }.forEach { (k, v) ->
            inputSchema.putAdditionalProperty(k, JsonValue.from(v.toPlain()))
        }
        return Tool.builder().name(spec.name).description(spec.description).inputSchema(inputSchema.build()).build()
    }

    // ---- 错误翻译 ----

    internal fun translate(e: Throwable): ModelException = when (e) {
        is ModelException -> e
        is SseException -> mapSse(e)
        is AnthropicServiceException -> ModelErrors.fromHttp(
            status = e.statusCode(),
            body = bodyText(e),
            retryAfterHeader = runCatching { e.headers().values("retry-after").firstOrNull() }.getOrNull(),
        )
        is IOException, is AnthropicIoException, is AnthropicRetryableException -> ModelErrors.network(e)
        else -> ModelErrors.asModelException(e)
    }

    /** 流中途的 error 事件，状态码不可靠，按事件里的 type 判断。 */
    private fun mapSse(e: SseException): ModelException {
        val body = bodyText(e).orEmpty()
        val type = Regex("\"type\"\\s*:\\s*\"([a-z_]*error)\"").findAll(body).map { it.groupValues[1] }.lastOrNull()
        return ModelErrors.fromStreamError(type, ModelErrors.upstreamMessage(body))
    }

    /** SDK 的错误体是它自己的 JsonValue，转成标准 JSON 文本再交给统一的解析。 */
    private fun bodyText(e: AnthropicServiceException): String? = runCatching {
        toJsonElement(e.body().convert(Any::class.java)).toString()
    }.getOrNull()

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to toJsonElement(it.value) })
        is Iterable<*> -> JsonArray(value.map { toJsonElement(it) })
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    internal companion object {
        /** 这里的 request 是整个回复的总时长，长回复要好几分钟；真断了靠 read（两段数据之间的间隔）发现。 */
        val TIMEOUT: Timeout = Timeout.builder().read(Duration.ofMinutes(5)).request(Duration.ofMinutes(30)).build()
        private const val ORDINARY_OUTPUT_TOKENS = 4_096
        private const val ROOMY_OUTPUT_TOKENS = 25_000
        /** 试过、确认接受不了大上限的「地址 + 模型」。 */
        private val lowOutputLimit: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** 默认有效期 5 分钟，每次读到都会重新计时；任务的步与步之间远小于这个间隔。 */
        private val CACHE: CacheControlEphemeral = CacheControlEphemeral.builder().build()
        /** 试过、确认不认识缓存标记的中转地址。只记在内存里，重启后会再试一次。 */
        private val refusesCacheMarks: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}

/** 把 SDK 的原始流事件攒成完整的助手消息，同时把文字片段往外发。 */
internal class StreamAccumulator {
    private sealed interface Part {
        class Text(val sb: StringBuilder = StringBuilder()) : Part
        class Tool(val id: String, val name: String, val json: StringBuilder = StringBuilder()) : Part
    }

    private val parts = sortedMapOf<Long, Part>()
    private var usage = Usage()
    private var stopReason: SdkStopReason? = null
    private var stopped = false

    suspend fun accept(event: RawMessageStreamEvent, emit: suspend (ModelStreamEvent) -> Unit) {
        when {
            event.isMessageStart() -> {
                val u = event.asMessageStart().message().usage()
                val read = u.cacheReadInputTokens().orElse(null)
                val write = u.cacheCreationInputTokens().orElse(null)
                // 接口的 input_tokens 不含缓存部分，加起来才是整个提示词
                usage = Usage(u.inputTokens() + (read ?: 0) + (write ?: 0), u.outputTokens(), read, write)
            }
            event.isContentBlockStart() -> {
                val start = event.asContentBlockStart()
                val block = start.contentBlock()
                when {
                    block.isText() -> parts[start.index()] = Part.Text().also { it.sb.append(block.asText().text()) }
                    block.isToolUse() -> {
                        val tool = block.asToolUse()
                        parts[start.index()] = Part.Tool(tool.id(), tool.name())
                        emit(ModelStreamEvent.ToolUseStarted(tool.id(), tool.name()))
                    }
                }
            }
            event.isContentBlockDelta() -> {
                val delta = event.asContentBlockDelta()
                val d = delta.delta()
                val part = parts[delta.index()]
                when {
                    d.isText() -> {
                        val text = d.asText().text()
                        if (text.isNotEmpty()) {
                            val target = part as? Part.Text ?: Part.Text().also { parts[delta.index()] = it }
                            target.sb.append(text)
                            emit(ModelStreamEvent.TextDelta(text))
                        }
                    }
                    d.isInputJson() -> (part as? Part.Tool)?.json?.append(d.asInputJson().partialJson())
                }
            }
            event.isMessageDelta() -> {
                val md = event.asMessageDelta()
                md.delta().stopReason().ifPresent { stopReason = it }
                usage = usage.copy(outputTokens = md.usage().outputTokens())
            }
            event.isMessageStop() -> stopped = true
        }
    }

    /** 流正常读完后调用。没收到结束标志说明连接中途断了，交给重试。 */
    fun finish(): ModelResponse {
        if (!stopped && stopReason == null) {
            throw ModelException(ModelException.Kind.NETWORK, "模型的流式响应中途断开了")
        }
        val content = parts.values.mapNotNull { part ->
            when (part) {
                is Part.Text -> part.sb.toString().takeIf { it.isNotEmpty() }?.let { ContentBlock.Text(it) }
                is Part.Tool -> ContentBlock.ToolUse(part.id, part.name, parseToolInput(part.json.toString()))
            }
        }
        return ModelResponse(
            message = ChatMessage(Role.ASSISTANT, content),
            stopReason = mapStopReason(stopReason),
            usage = usage,
        )
    }

    private fun mapStopReason(reason: SdkStopReason?): StopReason = when (reason) {
        null -> StopReason.OTHER
        SdkStopReason.END_TURN -> StopReason.END_TURN
        SdkStopReason.TOOL_USE -> StopReason.TOOL_USE
        SdkStopReason.MAX_TOKENS, SdkStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED -> StopReason.MAX_TOKENS
        SdkStopReason.STOP_SEQUENCE -> StopReason.STOP_SEQUENCE
        SdkStopReason.REFUSAL -> StopReason.REFUSAL
        else -> StopReason.OTHER
    }
}
