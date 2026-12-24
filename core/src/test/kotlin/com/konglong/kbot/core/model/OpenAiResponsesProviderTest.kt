package com.konglong.kbot.core.model

import com.konglong.kbot.core.model.openai.OpenAiResponsesProvider
import com.konglong.kbot.core.tool.ToolSpec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 用本机假服务验证格式，没有连过真实接口。 */
class OpenAiResponsesProviderTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun provider() = OpenAiResponsesProvider(ProviderConfig(ProviderKind.OPENAI, "sk-test", server.url("/v1/").toString(), "gpt-6.3-astra"))
    private fun sse(vararg events: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("") { "event: x\ndata: $it\n\n" })
    private fun error(status: Int, message: String) = MockResponse().setResponseCode(status)
        .setBody("""{"error":{"message":"$message","type":"invalid_request_error"}}""")

    private val reasoning = """{"id":"rs_1","type":"reasoning","summary":[],"encrypted_content":"密文"}"""
    private val call = """{"id":"fc_1","type":"function_call","call_id":"call_1","name":"tap","arguments":"{\"x\":5}"}"""
    private fun message(text: String) = """{"type":"message","role":"assistant","content":[{"type":"output_text","text":"$text"}]}"""
    private fun added(i: Int, item: String) = """{"type":"response.output_item.added","output_index":$i,"item":$item}"""
    private fun done(i: Int, item: String) = """{"type":"response.output_item.done","output_index":$i,"item":$item}"""
    private fun delta(text: String) = """{"type":"response.output_text.delta","output_index":0,"delta":"$text"}"""
    private val usage = """"usage":{"input_tokens":1000,"input_tokens_details":{"cached_tokens":800,"cache_write_tokens":50},"output_tokens":20}"""
    private val completed = """{"type":"response.completed","response":{"status":"completed",$usage}}"""
    private val ok get() = sse(delta("好"), done(0, message("好")), completed)

    private val tool = ToolSpec("tap", "点一下", buildJsonObject { put("type", "object") }, "phone")
    private val thought = ContentBlock.Reasoning(ProviderKind.OPENAI, Json.parseToJsonElement(reasoning).jsonObject)
    private val png = ContentBlock.Image("image/png", "QUJD")
    /** 上一轮有推理，这一轮也有。 */
    private fun request(model: String = "gpt-6.3-astra", key: String = "k1") = ModelRequest(
        model, "人设和规则现在是十点",
        listOf(
            ChatMessage.user("第一句"),
            ChatMessage(Role.ASSISTANT, listOf(thought, ContentBlock.Text("好的"))),
            ChatMessage(Role.USER, listOf(ContentBlock.Text("看图"), png)),
            ChatMessage(Role.ASSISTANT, listOf(thought, ContentBlock.ToolUse("call_1", "tap", buildJsonObject { put("x", 5) }))),
            ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("call_1", listOf(ContentBlock.Text("点了"), png), isError = true))),
        ),
        tools = listOf(tool), stableSystemLength = 5, cacheKey = key,
    )

    private fun collect(r: ModelRequest = request()) = runBlocking { provider().stream(r).toList() }
    private fun result(events: List<ModelStreamEvent>) = events.filterIsInstance<ModelStreamEvent.Completed>().single().response
    private fun sent() = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    private fun JsonElement.at(name: String) = jsonObject[name]?.jsonPrimitive?.content
    private fun input(body: JsonObject) = body["input"]!!.jsonArray.map { it.jsonObject }
    private fun thoughts(body: JsonObject) = input(body).count { it.at("type") == "reasoning" }

    @Test
    fun `推理、文字和工具调用按顺序收下，用量里有缓存命中`() {
        server.enqueue(sse(
            """{"type":"response.created","response":{"status":"in_progress"}}""",
            done(0, reasoning), delta("我来"), delta("点"), done(1, message("我来点")),
            added(2, call.replace("{\\\"x\\\":5}", "")), """{"type":"response.function_call_arguments.delta","output_index":2,"delta":"{"}""",
            done(2, call), completed,
        ))
        val events = collect()
        assertEquals(listOf("我来", "点"), events.filterIsInstance<ModelStreamEvent.TextDelta>().map { it.text })
        assertEquals(listOf("call_1" to "tap"), events.filterIsInstance<ModelStreamEvent.ToolUseStarted>().map { it.id to it.name })
        val r = result(events)
        assertEquals(StopReason.TOOL_USE, r.stopReason)
        assertEquals(listOf(thought, ContentBlock.Text("我来点")), r.message.content.take(2))
        assertEquals("5", r.message.toolUses.single().input["x"]!!.jsonPrimitive.content)
        assertEquals(Usage(1000, 20, cacheReadTokens = 800, cacheWriteTokens = 50), r.usage)
    }

    @Test
    fun `请求格式`() {
        server.enqueue(ok)
        collect()
        val recorded = server.takeRequest()
        assertEquals("/v1/responses", recorded.path)
        assertEquals("Bearer sk-test", recorded.getHeader("Authorization"))
        val body = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("false", body.at("store"))
        assertEquals("25000", body.at("max_output_tokens"))
        assertTrue("instructions" !in body && "temperature" !in body)
        val t = body["tools"]!!.jsonArray.single()
        assertEquals(listOf("function", "tap", "false"), listOf(t.at("type"), t.at("name"), t.at("strict")))

        val items = input(body)
        assertEquals(
            listOf("developer", "developer", "user", "reasoning", "assistant", "user", "reasoning", "function_call", "function_call_output"),
            items.map { it.at("type") ?: it.at("role") },
        )
        assertEquals(listOf("人设和规则", "现在是十点"), items.take(2).map { it["content"]!!.jsonArray.single().at("text") })
        assertEquals("data:image/png;base64,QUJD", items[5]["content"]!!.jsonArray[1].at("image_url"))
        assertEquals("{\"x\":5}", items[7].at("arguments"))
        val output = items[8]["output"]!!.jsonArray
        assertEquals("错误：点了", output[0].at("text"))
        assertEquals("input_image", output[1].at("type"))
    }

    @Test
    fun `新模型标缓存断点，旧模型带会话标识，单句问答都不带`() {
        val official = OpenAiResponsesProvider(ProviderConfig(ProviderKind.OPENAI, "k", null, "m"))
        fun body(r: ModelRequest) = official.buildRequestBody(r).toString()
        val new = body(request())
        assertEquals(1, Regex("prompt_cache_breakpoint").findAll(new).count())
        assertTrue("prompt_cache_key" !in new)
        val old = body(request("gpt-5.3-codex"))
        assertTrue("\"prompt_cache_key\":\"k1\"" in old && "prompt_cache_breakpoint" !in old)
        // 走中转时两样都带
        val relayed = provider().buildRequestBody(request()).toString()
        assertTrue("prompt_cache_key" in relayed && "prompt_cache_breakpoint" in relayed)
        assertTrue("cache" !in body(ModelRequest("gpt-6.3-astra", "s", listOf(ChatMessage.user("hi")), stableSystemLength = 1)))
    }

    @Test
    fun `别家的推理内容不发`() {
        val foreign = ChatMessage(Role.ASSISTANT, listOf(thought.copy(owner = ProviderKind.ANTHROPIC), ContentBlock.Text("好")))
        assertEquals(0, thoughts(provider().buildRequestBody(ModelRequest("gpt-6.3-astra", "", listOf(ChatMessage.user("a"), foreign, ChatMessage.user("b"))))))
    }

    @Test
    fun `没说完就停的按截断处理，只有推理时没有内容`() {
        fun stopped(reason: String) = """{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"$reason"}}}"""
        server.enqueue(sse(done(0, reasoning), stopped("max_output_tokens")))
        val r = result(collect())
        assertEquals(StopReason.MAX_TOKENS, r.stopReason)
        assertTrue(r.message.content.isEmpty())
        server.enqueue(sse(stopped("content_filter")))
        assertEquals(StopReason.REFUSAL, result(collect()).stopReason)
        server.enqueue(sse("""{"type":"response.refusal.delta","delta":"不行"}""", done(0, """{"type":"message","content":[{"type":"refusal","refusal":"不行"}]}"""), completed))
        assertEquals(StopReason.REFUSAL, result(collect()).stopReason)
    }

    @Test
    fun `中途断开、流里报错各有说法`() {
        server.enqueue(sse(delta("半句")))
        assertEquals(ModelException.Kind.NETWORK, assertFailsWith<ModelException> { collect() }.kind)
        server.enqueue(sse("""{"type":"response.failed","response":{"status":"failed","error":{"code":"rate_limit_exceeded","message":"慢点"}}}"""))
        assertEquals(ModelException.Kind.RATE_LIMIT, assertFailsWith<ModelException> { collect() }.kind)
        server.enqueue(sse("""{"type":"error","code":"server_error","message":"坏了"}"""))
        assertEquals(ModelException.Kind.SERVER, assertFailsWith<ModelException> { collect() }.kind)
    }

    @Test
    fun `不支持流式的中转直接给整段 JSON 也能处理`() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"status":"completed","error":null,"output":[${message("整段")},$call],$usage}"""))
        val events = collect()
        assertEquals("整段", result(events).message.text)
        assertEquals(StopReason.TOOL_USE, result(events).stopReason)
        assertEquals(1, events.count { it is ModelStreamEvent.TextDelta })
    }

    @Test
    fun `中转不认识缓存参数时去掉重试并记住`() {
        server.enqueue(error(400, "Unknown parameter: prompt_cache_breakpoint")); server.enqueue(ok); server.enqueue(ok)
        assertEquals("好", result(collect()).message.text)
        collect()
        assertEquals(listOf(true, false, false), List(3) { "prompt_cache" in sent().toString() })
    }

    @Test
    fun `和缓存无关的 400 报最初的错`() {
        server.enqueue(error(400, "模型不存在")); server.enqueue(error(400, "第二次"))
        assertTrue("模型不存在" in assertFailsWith<ModelException> { collect() }.message!!)
        server.enqueue(ok)
        collect()
        assertEquals(listOf(true, false, true), List(3) { "prompt_cache" in sent().toString() })
    }

    @Test
    fun `以前的推理内容解不开时只带这一轮的，之后这个会话都不再带旧的`() {
        val r = request(key = "stale-session")
        server.enqueue(error(400, "The encrypted content could not be verified.")); server.enqueue(ok); server.enqueue(ok)
        collect(r); collect(r)
        assertEquals(listOf(2, 1, 1), List(3) { thoughts(sent()) })
    }

    @Test
    fun `已经说出口的话不会因为重试出现两遍`() {
        server.enqueue(sse(delta("你好"), """{"type":"error","error":{"type":"invalid_request_error","message":"x"}}"""))
        assertFailsWith<ModelException> { collect() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `没填地址就用官方地址，工厂认得这一家`() {
        assertTrue(DefaultModelProviderFactory().create(ProviderConfig(ProviderKind.OPENAI, "k", null, "m")) is OpenAiResponsesProvider)
        assertNull(ProviderConfig(ProviderKind.OPENAI, "k", null, "m").baseUrl)
    }

    @Test
    fun `推理内容存库后读回来一字不差`() {
        val text = Json.encodeToString(ChatMessage.serializer(), ChatMessage(Role.ASSISTANT, listOf(thought)))
        assertEquals(thought, Json.decodeFromString(ChatMessage.serializer(), text).content.single())
    }

    @Test
    fun `没有会话标识也能用，比如设置里的测试连接`() {
        server.enqueue(ok); server.enqueue(ok)
        assertEquals("好", result(collect(ModelRequest("m", "s", listOf(ChatMessage.user("ping")), maxTokens = 4))).message.text)
        assertEquals("好", result(collect(request().copy(cacheKey = null))).message.text)
    }
}
