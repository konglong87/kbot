package com.konglong.kbot.core.realtime

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Provider-neutral custom function descriptor; mapping is performed only by the Qwen adapter. */
data class RealtimeFunction(val name: String, val description: String, val parameters: JsonObject) {
    init {
        require(name.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
        require(description.length <= MAX_DESCRIPTION_CHARS)
    }

    fun qwenWireValue() = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", description)
            put("parameters", parameters)
        }
    }

    private companion object { const val MAX_DESCRIPTION_CHARS = 2_000 }
}
