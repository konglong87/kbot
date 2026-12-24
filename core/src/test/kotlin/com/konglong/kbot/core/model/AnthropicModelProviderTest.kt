package com.konglong.kbot.core.model

import com.konglong.kbot.core.model.anthropic.AnthropicModelProvider
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AnthropicModelProviderTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun provider() = AnthropicModelProvider(
        ProviderConfig(ProviderKind.ANTHROPIC, "sk-ant-test", server.url("/").toString().trimEnd('/'), "claude-opus-5-5"),
    )

    private fun event(type: String, json: String) = "event: $type\ndata: $json\n\n"

    private fun stream(vararg events: String) =
        MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events.joinToString(""))

    private val start = event(
        "message_start",
        """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"m","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":25,"output_tokens":1}}}""",
    )
    private fun textStart(i: Int) = event("content_block_start", """{"type":"content_block_start","index":$i,"content_block":{"type":"text","text":""}}""")
    private fun textDelta(i: Int, t: String) = event("content_block_delta", """{"type":"content_block_delta","index":$i,"delta":{"type":"text_delta","text":"$t"}}""")
    private fun toolStart(i: Int, id: String, name: String) = event(
        "content_block_start",
        """{"type":"content_block_start","index":$i,"content_block":{"type":"tool_use","id":"$id","name":"$name","input":{}}}""",
    )
    private fun jsonDelta(i: Int, part: String) = event(
        "content_block_delta",
        """{"type":"content_block_delta","index":$i,"delta":{"type":"input_json_delta","partial_json":${Json.encodeToString(kotlinx.serialization.serializer<String>(), part)}}}""",
    )
    private fun stop(i: Int) = event("content_block_stop", """{"type":"content_block_stop","index":$i}""")
    private fun messageDelta(reason: String, out: Int) = event(
        "message_delta",
        """{"type":"message_delta","delta":{"stop_reason":"$reason","stop_sequence":null},"usage":{"output_tokens":$out}}""",
    )
    private val messageStop = event("message_stop", """{"type":"message_stop"}""")

    private fun collect(request: ModelRequest = ModelRequest("claude-opus-5-5", "", listOf(ChatMessage.user("hi")))) =
        runBlocking { provider().stream(request).toList() }

    private fun completed(events: List<ModelStreamEvent>) = events.filterIsInstance<ModelStreamEvent.Completed>().single().response

    @Test
    fun `流式文字和工具调用`() {
        server.enqueue(
            stream(
                start,
                textStart(0), textDelta(0, "我来"), textDelta(0, "点一下"), stop(0),
                toolStart(1, "toolu_1", "tap"), jsonDelta(1, "{\"x\":"), jsonDelta(1, " 5, \"y\": 6}"), stop(1),
                messageDelta("tool_use", 42), messageStop,
            ),
        )
        val events = collect()
        assertEquals(listOf("我来", "点一下"), events.filterIsInstance<ModelStreamEvent.TextDelta>().map { it.text })
        assertEquals(listOf("toolu_1" to "tap"), events.filterIsInstance<ModelStreamEvent.ToolUseStarted>().map { it.id to it.name })
        val response = completed(events)
        assertEquals(StopReason.TOOL_USE, response.stopReason)
        assertEquals(Usage(25, 42), response.usage)
        assertEquals("我来点一下", response.message.text)
        val use = response.message.toolUses.single()
        assertEquals("toolu_1", use.id)
        assertEquals("5", use.input["x"]!!.jsonPrimitive.content)
        assertEquals("6", use.input["y"]!!.jsonPrimitive.content)
        assertIs<ModelStreamEvent.Completed>(events.last())
    }

    @Test
    fun `没有参数的工具调用得到空对象`() {
        server.enqueue(stream(start, toolStart(0, "toolu_9", "back"), stop(0), messageDelta("tool_use", 3), messageStop))
        assertEquals(JsonObject(emptyMap()), completed(collect()).message.toolUses.single().input)
    }

    @Test
    fun `停止原因映射`() {
        listOf("end_turn" to StopReason.END_TURN, "max_tokens" to StopReason.MAX_TOKENS, "refusal" to StopReason.REFUSAL, "stop_sequence" to StopReason.STOP_SEQUENCE)
            .forEach { (raw, expected) ->
                server.enqueue(stream(start, textStart(0), textDelta(0, "x"), stop(0), messageDelta(raw, 1), messageStop))
                assertEquals(expected, completed(collect()).stopReason, raw)
            }
    }

    @Test
    fun `请求格式：端点、密钥、工具、图片和工具结果`() {
        server.enqueue(stream(start, textStart(0), textDelta(0, "好"), stop(0), messageDelta("end_turn", 1), messageStop))
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { putJsonObject("x") { put("type", "integer") } }
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("x")) })
        }
        val png = ContentBlock.Image("image/png", "QUJD")
        val request = ModelRequest(
            model = "claude-opus-5-5",
            system = "系统提示",
            messages = listOf(
                ChatMessage(Role.USER, listOf(png, ContentBlock.Text("看图"))),
                ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text("好"), ContentBlock.ToolUse("toolu_1", "tap", buildJsonObject { put("x", "1") }))),
                ChatMessage(
                    Role.USER,
                    listOf(
                        ContentBlock.ToolResult("toolu_1", listOf(ContentBlock.Text("已点击"), png)),
                        ContentBlock.ToolResult("toolu_2", listOf(ContentBlock.Text("坏了")), isError = true),
                    ),
                ),
            ),
            tools = listOf(ToolSpec("tap", "点击一下", schema, "phone")),
            maxTokens = 555,
        )
        collect(request)
        val recorded = server.takeRequest()
        assertEquals("/v1/messages", recorded.path)
        // 官方 SDK 把密钥放在 Authorization 头里
        assertEquals("Bearer sk-ant-test", recorded.getHeader("Authorization"))
        val body = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("claude-opus-5-5", body["model"]!!.jsonPrimitive.content)
        assertEquals("555", body["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        assertEquals("系统提示", body["system"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)

        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("tap", tool["name"]!!.jsonPrimitive.content)
        assertEquals("点击一下", tool["description"]!!.jsonPrimitive.content)
        assertEquals(schema, tool["input_schema"])

        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        val image = messages[0]["content"]!!.jsonArray[0].jsonObject
        assertEquals("image", image["type"]!!.jsonPrimitive.content)
        assertEquals("QUJD", image["source"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("image/png", image["source"]!!.jsonObject["media_type"]!!.jsonPrimitive.content)
        val toolUse = messages[1]["content"]!!.jsonArray[1].jsonObject
        assertEquals("tool_use", toolUse["type"]!!.jsonPrimitive.content)
        assertEquals("1", toolUse["input"]!!.jsonObject["x"]!!.jsonPrimitive.content)
        val results = messages[2]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("toolu_1", results[0]["tool_use_id"]!!.jsonPrimitive.content)
        // 含图片的工具结果是内容块数组
        val inner = results[0]["content"]!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content }
        assertEquals(listOf("text", "image"), inner)
        assertEquals("坏了", results[1]["content"]!!.jsonPrimitive.content)
        assertEquals("true", results[1]["is_error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `自定义 baseUrl 生效，空文本块不会发出去`() {
        server.enqueue(stream(start, textStart(0), textDelta(0, "好"), stop(0), messageDelta("end_turn", 1), messageStop))
        collect(ModelRequest("m", "", listOf(ChatMessage(Role.USER, listOf(ContentBlock.Text(""), ContentBlock.Text("真的内容"))))))
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val content = body["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray
        assertEquals(1, content.size)
    }

    private fun errorResponse(status: Int, type: String, message: String) = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody("""{"type":"error","error":{"type":"$type","message":"$message"}}""")

    @Test
    fun `HTTP 错误映射`() {
        val cases = listOf(
            Triple(401, errorResponse(401, "authentication_error", "invalid x-api-key"), ModelException.Kind.AUTH),
            Triple(403, errorResponse(403, "permission_error", "no access"), ModelException.Kind.AUTH),
            Triple(429, errorResponse(429, "rate_limit_error", "slow down").setHeader("retry-after", "3"), ModelException.Kind.RATE_LIMIT),
            Triple(529, errorResponse(529, "overloaded_error", "Overloaded"), ModelException.Kind.OVERLOADED),
            Triple(500, errorResponse(500, "api_error", "internal"), ModelException.Kind.SERVER),
            Triple(400, errorResponse(400, "invalid_request_error", "prompt is too long: 250000 tokens > 200000 maximum"), ModelException.Kind.CONTEXT_TOO_LONG),
            Triple(400, errorResponse(400, "invalid_request_error", "messages.0: bad"), ModelException.Kind.BAD_REQUEST),
        )
        cases.forEach { (status, response, kind) ->
            server.enqueue(response)
            val e = assertFailsWith<ModelException> { collect() }
            assertEquals(kind, e.kind, "状态码 $status")
            if (status == 429) assertEquals(3000L, e.retryAfterMillis)
        }
    }

    @Test
    fun `错误信息带服务端说明但不带密钥`() {
        server.enqueue(errorResponse(401, "authentication_error", "invalid x-api-key"))
        val e = assertFailsWith<ModelException> { collect() }
        assertTrue(e.message!!.contains("invalid x-api-key"))
        assertTrue(!e.message!!.contains("sk-ant-test"))
    }

    @Test
    fun `连不上算网络错误`() {
        val dead = AnthropicModelProvider(ProviderConfig(ProviderKind.ANTHROPIC, "k", "http://127.0.0.1:1", "m"))
        val e = assertFailsWith<ModelException> { runBlocking { dead.stream(ModelRequest("m", "", listOf(ChatMessage.user("hi")))).toList() } }
        assertEquals(ModelException.Kind.NETWORK, e.kind)
    }

    @Test
    fun `流中途断开算网络错误`() {
        server.enqueue(stream(start, textStart(0), textDelta(0, "半句")))
        val e = assertFailsWith<ModelException> { collect() }
        assertEquals(ModelException.Kind.NETWORK, e.kind)
    }

    @Test
    fun `流里的 overloaded 错误事件映射成 OVERLOADED`() {
        server.enqueue(
            stream(
                start,
                event("error", """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""),
            ),
        )
        val e = assertFailsWith<ModelException> { collect() }
        assertEquals(ModelException.Kind.OVERLOADED, e.kind)
    }

    @Test
    fun `收到第一个事件就取消，会断开连接而不是等整条流`() {
        val parts = Array(300) { textDelta(0, "字$it") }
        server.enqueue(stream(start, textStart(0), *parts, stop(0), messageDelta("end_turn", 1), messageStop).throttleBody(60, 50, TimeUnit.MILLISECONDS))
        val started = System.nanoTime()
        val first = runBlocking { provider().stream(ModelRequest("m", "", listOf(ChatMessage.user("hi")))).first() }
        val seconds = (System.nanoTime() - started) / 1e9
        assertIs<ModelStreamEvent.TextDelta>(first)
        assertTrue(seconds < 5, "取消太慢：$seconds 秒")
    }

    // ---- 提示词缓存 ----

    private val done get() = stream(start, textStart(0), textDelta(0, "好"), stop(0), messageDelta("end_turn", 1), messageStop)
    private val tap = ToolSpec("tap", "点", buildJsonObject { put("type", "object") }, "phone")
    private val step = ModelRequest(
        "m", "人设和规则现在是十点",
        listOf(
            ChatMessage.user("打开设置"),
            ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("t1", "tap", JsonObject(emptyMap())))),
            ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("t1", listOf(ContentBlock.Text("好了"))), ContentBlock.Text(""))),
        ),
        tools = listOf(tap), stableSystemLength = 5,
    )
    private fun body() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private fun marks(text: String) = Regex("cache_control").findAll(text).count()

    @Test
    fun `缓存标记加在不变的提示词、整段提示词和对话最后一块上`() {
        server.enqueue(done)
        collect(step)
        val body = body()
        assertEquals(3, marks(body.toString()))
        val system = body["system"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("人设和规则", "现在是十点"), system.map { it["text"]!!.jsonPrimitive.content })
        assertTrue(system.all { it["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content == "ephemeral" })
        val last = body["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_result", last["type"]!!.jsonPrimitive.content)
        assertTrue("cache_control" in last)
    }

    @Test
    fun `没有工具的单句问答不写缓存`() {
        server.enqueue(done)
        collect(ModelRequest("m", "系统提示", listOf(ChatMessage.user("hi")), stableSystemLength = 4))
        assertEquals(0, marks(server.takeRequest().body.readUtf8()))
    }

    @Test
    fun `中转不认识缓存标记时去掉重试，之后不再加`() {
        server.enqueue(errorResponse(400, "invalid_request_error", "cache_control: Extra inputs are not permitted"))
        server.enqueue(done); server.enqueue(done)
        assertEquals("好", completed(collect(step)).message.text)
        assertEquals(3, marks(server.takeRequest().body.readUtf8()))
        assertEquals(0, marks(server.takeRequest().body.readUtf8()))
        collect(step)
        assertEquals(0, marks(server.takeRequest().body.readUtf8()))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `和缓存无关的 400 报最初的错，下次照样带标记；密钥错不重试`() {
        server.enqueue(errorResponse(400, "invalid_request_error", "模型名不对"))
        server.enqueue(errorResponse(400, "invalid_request_error", "第二次"))
        val e = assertFailsWith<ModelException> { collect(step) }
        assertTrue("模型名不对" in e.message!!)
        server.enqueue(errorResponse(401, "authentication_error", "bad key"))
        assertFailsWith<ModelException> { collect(step) }
        assertEquals(3, server.requestCount)
        repeat(2) { server.takeRequest() }
        assertEquals(3, marks(server.takeRequest().body.readUtf8()))
    }

    @Test
    fun `用量里读出缓存命中，提示词总长包含缓存部分`() {
        val cached = start.replace("\"input_tokens\":25", "\"input_tokens\":25,\"cache_read_input_tokens\":900,\"cache_creation_input_tokens\":75")
        server.enqueue(stream(cached, textStart(0), textDelta(0, "好"), stop(0), messageDelta("end_turn", 7), messageStop))
        assertEquals(Usage(1000, 7, cacheReadTokens = 900, cacheWriteTokens = 75), completed(collect(step)).usage)
    }

    @Test
    fun `别家的推理内容不发给 Claude`() {
        server.enqueue(done)
        val thought = ContentBlock.Reasoning(ProviderKind.OPENAI, buildJsonObject { put("encrypted_content", "密文") })
        collect(ModelRequest("m", "", listOf(ChatMessage.user("a"), ChatMessage(Role.ASSISTANT, listOf(thought, ContentBlock.Text("好"))), ChatMessage.user("b"))))
        val sent = server.takeRequest().body.readUtf8()
        assertTrue("密文" !in sent && "reasoning" !in sent)
    }

    @Test
    fun `地址留空用官方地址时，带工具的请求也能发出去`() {
        // 不真的连官方：把客户端指到本机假服务，但配置里的地址是空的
        val client = com.anthropic.client.okhttp.AnthropicOkHttpClient.builder().apiKey("k").baseUrl(server.url("/").toString().trimEnd('/')).maxRetries(0).build()
        val official = AnthropicModelProvider(ProviderConfig(ProviderKind.ANTHROPIC, "k", null, "m"), client)
        server.enqueue(done)
        assertEquals("好", completed(runBlocking { official.stream(step).toList() }).message.text)
        assertEquals(3, marks(server.takeRequest().body.readUtf8()))
    }

    // ---- 回复上限和超时 ----

    private fun sentLimit() = body()["max_tokens"]!!.jsonPrimitive.content.toInt()

    @Test
    fun `平常的请求给足回复上限，特意给小的照原样`() {
        repeat(3) { server.enqueue(done) }
        collect(step)
        collect(step.copy(maxTokens = 4))
        collect(step.copy(maxTokens = 60_000))
        assertEquals(listOf(25_000, 4, 60_000), List(3) { sentLimit() })
    }

    @Test
    fun `模型接受不了大上限时退回原来的并记住，只影响这个模型`() {
        server.enqueue(errorResponse(400, "invalid_request_error", "max_tokens: 25000 > 8192, which is the maximum allowed number of output tokens for old-model"))
        repeat(3) { server.enqueue(done) }
        val old = step.copy(model = "old-model")
        assertEquals("好", completed(collect(old)).message.text)
        collect(old)
        collect(step.copy(model = "new-model"))
        assertEquals(listOf(25_000, 4_096, 4_096, 25_000), List(4) { sentLimit() })
    }

    @Test
    fun `大上限和缓存标记都不认的中转也能用`() {
        server.enqueue(errorResponse(400, "invalid_request_error", "max_tokens is too large"))
        server.enqueue(errorResponse(400, "invalid_request_error", "cache_control: Extra inputs are not permitted"))
        server.enqueue(done)
        assertEquals("好", completed(collect(step)).message.text)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `长回复不会在五分钟时被掐断，但断流仍能发现`() {
        assertEquals(java.time.Duration.ofMinutes(5), AnthropicModelProvider.TIMEOUT.read())
        assertTrue(AnthropicModelProvider.TIMEOUT.request() >= java.time.Duration.ofMinutes(30))
    }
}
