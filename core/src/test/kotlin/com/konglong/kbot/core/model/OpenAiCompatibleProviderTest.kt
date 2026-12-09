package com.konglong.kbot.core.model

import com.konglong.kbot.core.model.openai.OpenAiCompatibleProvider
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OpenAiCompatibleProviderTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun provider(baseUrl: String? = server.url("/v1").toString().trimEnd('/')) =
        OpenAiCompatibleProvider(ProviderConfig(ProviderKind.OPENAI_COMPATIBLE, "sk-test", baseUrl, "m"))

    private fun sse(vararg data: String, done: Boolean = true) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(data.joinToString("") { "data: $it\n\n" } + if (done) "data: [DONE]\n\n" else "")

    private fun chunk(delta: String, finish: String? = null, extra: String = "") =
        """{"id":"c","choices":[{"index":0,"delta":$delta,"finish_reason":${finish?.let { "\"$it\"" } ?: "null"}}]$extra}"""

    private fun collect(request: ModelRequest = ModelRequest("m", "", listOf(ChatMessage.user("hi")))) =
        runBlocking { provider().stream(request).toList() }

    private fun completed(events: List<ModelStreamEvent>) = events.filterIsInstance<ModelStreamEvent.Completed>().single().response

    @Test
    fun `文字片段逐个转发，结束时带完整消息和用量`() {
        server.enqueue(
            sse(
                chunk("""{"role":"assistant","content":""}"""),
                chunk("""{"content":"你"}"""),
                chunk("""{"content":"好"}"""),
                chunk("{}", finish = "stop"),
                """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":2}}""",
            ),
        )
        val events = collect()
        assertEquals(listOf("你", "好"), events.filterIsInstance<ModelStreamEvent.TextDelta>().map { it.text })
        val response = completed(events)
        assertEquals("你好", response.message.text)
        assertEquals(StopReason.END_TURN, response.stopReason)
        assertEquals(Usage(11, 2), response.usage)
        assertIs<ModelStreamEvent.Completed>(events.last())
    }

    @Test
    fun `没有 usage 也没有 finish_reason，只靠 DONE 也能正常结束`() {
        server.enqueue(sse(chunk("""{"content":"嗯"}""")))
        val response = completed(collect())
        assertEquals("嗯", response.message.text)
        assertEquals(StopReason.END_TURN, response.stopReason)
        assertEquals(Usage(), response.usage)
    }

    @Test
    fun `工具参数分很多段，按 index 拼起来`() {
        server.enqueue(
            sse(
                chunk("""{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"tap","arguments":""}}]}"""),
                chunk("""{"tool_calls":[{"index":0,"function":{"arguments":"{\"x\""}}]}"""),
                chunk("""{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"back","arguments":"{}"}}]}"""),
                chunk("""{"tool_calls":[{"index":0,"function":{"arguments":": 12, \"y\":"}}]}"""),
                chunk("""{"tool_calls":[{"index":0,"function":{"arguments":" 34}"}}]}"""),
                chunk("{}", finish = "tool_calls"),
            ),
        )
        val events = collect()
        val started = events.filterIsInstance<ModelStreamEvent.ToolUseStarted>()
        assertEquals(listOf("call_a" to "tap", "call_b" to "back"), started.map { it.id to it.name })
        val response = completed(events)
        assertEquals(StopReason.TOOL_USE, response.stopReason)
        val uses = response.message.toolUses
        assertEquals(listOf("call_a", "call_b"), uses.map { it.id })
        assertEquals("12", uses[0].input["x"]!!.jsonPrimitive.content)
        assertEquals("34", uses[0].input["y"]!!.jsonPrimitive.content)
        assertEquals(JsonObject(emptyMap()), uses[1].input)
    }

    @Test
    fun `缺 index 的服务按 id 区分不同调用`() {
        server.enqueue(
            sse(
                chunk("""{"tool_calls":[{"id":"call_a","function":{"name":"tap","arguments":"{\"x\":"}}]}"""),
                chunk("""{"tool_calls":[{"function":{"arguments":"1}"}}]}"""),
                chunk("""{"tool_calls":[{"id":"call_b","function":{"name":"back","arguments":"{}"}}]}"""),
                chunk("{}", finish = "stop"),
            ),
        )
        val response = completed(collect())
        // finish_reason=stop 但有工具调用，按工具调用处理
        assertEquals(StopReason.TOOL_USE, response.stopReason)
        assertEquals(listOf("call_a", "call_b"), response.message.toolUses.map { it.id })
        assertEquals("1", response.message.toolUses[0].input["x"]!!.jsonPrimitive.content)
    }

    @Test
    fun `没有 id 的工具调用会生成 id`() {
        server.enqueue(sse(chunk("""{"tool_calls":[{"index":0,"function":{"name":"tap","arguments":"{}"}}]}"""), chunk("{}", "tool_calls")))
        val use = completed(collect()).message.toolUses.single()
        assertTrue(use.id.isNotBlank())
    }

    @Test
    fun `finish_reason 映射`() {
        listOf("length" to StopReason.MAX_TOKENS, "content_filter" to StopReason.REFUSAL, "weird" to StopReason.OTHER).forEach { (raw, expected) ->
            server.enqueue(sse(chunk("""{"content":"x"}"""), chunk("{}", finish = raw)))
            assertEquals(expected, completed(collect()).stopReason, raw)
        }
    }

    @Test
    fun `请求格式：端点、鉴权、工具、消息和图片`() {
        server.enqueue(sse(chunk("{}", finish = "stop")))
        val schema = buildJsonObject { put("type", "object"); putJsonObject("properties") { putJsonObject("x") { put("type", "integer") } } }
        val png = ContentBlock.Image("image/png", "QUJD")
        val request = ModelRequest(
            model = "compat-model-x",
            system = "系统提示",
            messages = listOf(
                ChatMessage.user("点一下"),
                ChatMessage(Role.ASSISTANT, listOf(ContentBlock.Text("好"), ContentBlock.ToolUse("call_1", "tap", buildJsonObject { put("x", "1") }))),
                ChatMessage(
                    Role.USER,
                    listOf(
                        ContentBlock.ToolResult("call_1", listOf(ContentBlock.Text("已点击"), png)),
                        ContentBlock.ToolResult("call_2", listOf(ContentBlock.Text("坏了")), isError = true),
                    ),
                ),
                ChatMessage(Role.USER, listOf(png, ContentBlock.Text("看这张图"))),
            ),
            tools = listOf(ToolSpec("tap", "点击", schema, "phone")),
            maxTokens = 777,
        )
        collect(request)
        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer sk-test", recorded.getHeader("Authorization"))
        val body = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("compat-model-x", body["model"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream"]!!.jsonPrimitive.content)
        assertEquals("777", body["max_tokens"]!!.jsonPrimitive.content)
        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("function", tool["type"]!!.jsonPrimitive.content)
        assertEquals(schema, tool["function"]!!.jsonObject["parameters"])

        val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool", "tool", "user", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        val assistant = messages[2]
        assertEquals("好", assistant["content"]!!.jsonPrimitive.content)
        val call = assistant["tool_calls"]!!.jsonArray.single().jsonObject
        assertEquals("call_1", call["id"]!!.jsonPrimitive.content)
        assertEquals("""{"x":"1"}""", call["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)
        assertEquals("call_1", messages[3]["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("已点击", messages[3]["content"]!!.jsonPrimitive.content)
        assertEquals("错误：坏了", messages[4]["content"]!!.jsonPrimitive.content)
        // 工具结果里的图片另起一条 user 消息
        val toolImage = messages[5]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("data:image/png;base64,QUJD", toolImage.last()["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)
        // 用户自己发的图文
        val userParts = messages[6]["content"]!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content }
        assertEquals(listOf("text", "image_url"), userParts)
    }

    @Test
    fun `只有工具调用的助手消息 content 为 null`() {
        server.enqueue(sse(chunk("{}", finish = "stop")))
        collect(
            ModelRequest(
                "m", "",
                listOf(ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("c", "tap", JsonObject(emptyMap()))))),
            ),
        )
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val assistant = body["messages"]!!.jsonArray.single().jsonObject
        assertEquals(JsonNull, assistant["content"])
    }

    @Test
    fun `HTTP 错误映射`() {
        val cases = listOf(
            Triple(401, """{"error":{"message":"bad key"}}""", ModelException.Kind.AUTH),
            Triple(429, """{"error":{"message":"slow down"}}""", ModelException.Kind.RATE_LIMIT),
            Triple(529, "overloaded", ModelException.Kind.OVERLOADED),
            Triple(500, "oops", ModelException.Kind.SERVER),
            Triple(502, "bad gateway", ModelException.Kind.SERVER),
            Triple(400, """{"error":{"message":"This model's maximum context length is 8192 tokens"}}""", ModelException.Kind.CONTEXT_TOO_LONG),
            Triple(400, """{"error":{"message":"bad param"}}""", ModelException.Kind.BAD_REQUEST),
        )
        cases.forEach { (status, body, kind) ->
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "2").setBody(body))
            val e = assertFailsWith<ModelException> { collect() }
            assertEquals(kind, e.kind, "状态码 $status")
            if (status == 429) assertEquals(2000L, e.retryAfterMillis)
        }
    }

    @Test
    fun `错误信息里带上服务端的话`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key"}}"""))
        val e = assertFailsWith<ModelException> { collect() }
        assertTrue(e.message!!.contains("Incorrect API key"))
        assertTrue(!e.message!!.contains("sk-test"))
    }

    @Test
    fun `连不上算网络错误，可重试`() {
        val dead = provider(baseUrl = "http://127.0.0.1:1/v1")
        val e = assertFailsWith<ModelException> { runBlocking { dead.stream(ModelRequest("m", "", listOf(ChatMessage.user("hi")))).toList() } }
        assertEquals(ModelException.Kind.NETWORK, e.kind)
        assertTrue(e.retryable)
    }

    @Test
    fun `流被截断（没有 DONE 也没有 finish_reason）算网络错误`() {
        server.enqueue(sse(chunk("""{"content":"半句"}"""), done = false))
        val e = assertFailsWith<ModelException> { collect() }
        assertEquals(ModelException.Kind.NETWORK, e.kind)
    }

    @Test
    fun `200 响应里的 error 片段也能识别`() {
        server.enqueue(sse("""{"error":{"message":"server is overloaded","type":"overloaded_error"}}"""))
        val e = assertFailsWith<ModelException> { collect() }
        assertEquals(ModelException.Kind.OVERLOADED, e.kind)
    }

    @Test
    fun `服务不支持流式、直接返回整段 JSON 也能处理`() {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"choices":[{"message":{"role":"assistant","content":"整段回复","tool_calls":[{"id":"c1","type":"function","function":{"name":"tap","arguments":"{\"x\":1}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":5,"completion_tokens":6}}""",
            ),
        )
        val events = collect()
        val response = completed(events)
        assertEquals("整段回复", response.message.text)
        assertEquals("c1", response.message.toolUses.single().id)
        assertEquals(StopReason.TOOL_USE, response.stopReason)
        assertEquals(Usage(5, 6), response.usage)
        assertEquals(listOf("整段回复"), events.filterIsInstance<ModelStreamEvent.TextDelta>().map { it.text })
    }

    @Test
    fun `收到第一个事件就取消，会断开连接而不是等整条流`() {
        val many = Array(300) { chunk("""{"content":"字$it"}""") }
        server.enqueue(sse(*many).throttleBody(60, 50, java.util.concurrent.TimeUnit.MILLISECONDS))
        val started = System.nanoTime()
        val first = runBlocking { provider().stream(ModelRequest("m", "", listOf(ChatMessage.user("hi")))).first() }
        val seconds = (System.nanoTime() - started) / 1e9
        assertIs<ModelStreamEvent.TextDelta>(first)
        assertTrue(seconds < 5, "取消太慢：$seconds 秒")
    }
}
