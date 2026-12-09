package com.konglong.kbot.core.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 把工具名和参数翻成给人看的短句，聊天页的步骤卡片和悬浮进度条都用它。 */
object ToolLabels {
    private val names = mapOf(
        "read_screen" to "读屏",
        "tap" to "点击",
        "long_press" to "长按",
        "input_text" to "输入",
        "swipe" to "滑动",
        "scroll" to "滚动",
        "press_back" to "返回",
        "go_home" to "回桌面",
        "open_app" to "打开应用",
        "take_screenshot" to "截屏",
    )

    fun displayName(tool: String): String = names[tool] ?: tool

    /** 「点击 #36」「打开应用 com.android.settings」「输入「你好」」这样的一句话。 */
    fun describeCall(tool: String, input: JsonObject): String {
        fun s(key: String) = (input[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
        val name = displayName(tool)
        val detail = when (tool) {
            "tap", "long_press" -> s("node_id")?.let { "#$it" } ?: listOfNotNull(s("x"), s("y")).takeIf { it.size == 2 }?.joinToString(",", "(", ")")
            "input_text" -> s("text")?.let { "「${it.take(20)}${if (it.length > 20) "…" else ""}」" }
            "scroll" -> when (s("direction")?.lowercase()) {
                "up" -> "向上"; "down" -> "向下"; "left" -> "向左"; "right" -> "向右"; else -> null
            }
            "open_app" -> s("package_name")
            else -> null
        }
        return if (detail == null) name else "$name $detail"
    }

    /** 工具结果的第一句：去掉附带的整屏文字，只留「点击「显示」 已执行。」这样的结论。 */
    fun briefResult(text: String, max: Int = 80): String {
        val head = text.substringBefore("当前屏幕：").lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        return if (head.length <= max) head else head.take(max) + "…"
    }
}
