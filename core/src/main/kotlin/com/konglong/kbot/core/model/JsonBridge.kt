package com.konglong.kbot.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** 两家接口共用的 JSON 小工具，只在 :core 内部使用。 */
internal val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** 转成普通的 Map / List / 基本类型，方便交给不认识 kotlinx 的库。 */
internal fun JsonElement.toPlain(): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> mapValues { it.value.toPlain() }
    is JsonArray -> map { it.toPlain() }
    is JsonPrimitive -> when {
        isString -> content
        else -> booleanOrNull ?: longOrNull ?: doubleOrNull ?: content
    }
}

/**
 * 把模型流式给出的工具参数文本解析成对象。空串当作没有参数；
 * 解析不了（比如被截断）时返回空对象，让工具自己报「缺少参数」，模型会重新来。
 */
internal fun parseToolInput(raw: String): JsonObject {
    val text = raw.trim()
    if (text.isEmpty()) return JsonObject(emptyMap())
    return try {
        lenientJson.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())
    } catch (_: Exception) {
        JsonObject(emptyMap())
    }
}
