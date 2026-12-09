package com.konglong.kbot.core.model.anthropic

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicRetryableException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.SseException
import com.anthropic.models.messages.Base64ImageSource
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
            .timeout(Duration.ofMinutes(5))
            .build()
    }

    override fun stream(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val params = try {
            buildParams(request)
        } catch (e: Exception) {
            throw ModelException(ModelException.Kind.BAD_REQUEST, "组装请求失败：${e.message}", cause = e)
        }
        val job = currentCoroutineContext().job
        val response = try {
            client.messages().createStreaming(params)
        } catch (e: Throwable) {
            throw translate(e)
        }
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

    // ---- 请求翻译 ----

    internal fun buildParams(request: ModelRequest): MessageCreateParams {
        val builder = MessageCreateParams.builder()
            .model(request.model)
            .maxTokens(request.maxTokens.toLong())
        if (request.system.isNotBlank()) builder.system(request.system)
        request.messages.mapNotNull(::toMessageParam).forEach { builder.addMessage(it) }
        request.tools.forEach { builder.addTool(toTool(it)) }
        return builder.build()
    }

    private fun toMessageParam(message: ChatMessage): MessageParam? {
        val blocks = message.content.mapNotNull(::toBlockParam)
        if (blocks.isEmpty()) return null
        return when (message.role) {
            Role.USER -> MessageParam.ofUserOfContentBlockParams(blocks)
            Role.ASSISTANT -> MessageParam.ofAssistantOfContentBlockParams(blocks)
        }
    }

    private fun toBlockParam(block: ContentBlock): ContentBlockParam? = when (block) {
        // 接口不接受空文本块。
        is ContentBlock.Text ->
            if (block.text.isEmpty()) null else ContentBlockParam.ofText(TextBlockParam.builder().text(block.text).build())
        is ContentBlock.Image -> ContentBlockParam.ofImage(imageParam(block))
        is ContentBlock.ToolUse -> ContentBlockParam.ofToolUse(
            ToolUseBlockParam.builder()
                .id(block.id)
                .name(block.name)
                .input(
                    ToolUseBlockParam.Input.builder()
                        .putAllAdditionalProperties(block.input.mapValues { JsonValue.from(it.value.toPlain()) })
                        .build(),
                )
                .build(),
        )
        is ContentBlock.ToolResult -> ContentBlockParam.ofToolResult(toolResultParam(block))
    }

    private fun imageParam(block: ContentBlock.Image): ImageBlockParam =
        ImageBlockParam.builder().source(base64Source(block)).build()

    private fun base64Source(block: ContentBlock.Image): Base64ImageSource =
        Base64ImageSource.builder()
            .data(block.base64)
            .mediaType(Base64ImageSource.MediaType.of(block.mediaType))
            .build()

    private fun toolResultParam(block: ContentBlock.ToolResult): ToolResultBlockParam {
        val builder = ToolResultBlockParam.builder().toolUseId(block.toolUseId)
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
}

/** 把 SDK 的原始流事件攒成完整的助手消息，同时把文字片段往外发。 */
internal class StreamAccumulator {
    private sealed interface Part {
        class Text(val sb: StringBuilder = StringBuilder()) : Part
        class Tool(val id: String, val name: String, val json: StringBuilder = StringBuilder()) : Part
    }

    private val parts = sortedMapOf<Long, Part>()
    private var inputTokens = 0L
    private var outputTokens = 0L
    private var stopReason: SdkStopReason? = null
    private var stopped = false

    suspend fun accept(event: RawMessageStreamEvent, emit: suspend (ModelStreamEvent) -> Unit) {
        when {
            event.isMessageStart() -> {
                val usage = event.asMessageStart().message().usage()
                inputTokens = usage.inputTokens()
                outputTokens = usage.outputTokens()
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
                outputTokens = md.usage().outputTokens()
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
            usage = Usage(inputTokens, outputTokens),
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
