package com.konglong.kbot.core.screen.compress

import com.konglong.kbot.core.screen.UiNode

/** 压缩结果：[text] 给模型看，[shownIds] 是出现在文字里的控件 id，[omitted] 是因为超长被省略的控件数。 */
data class CompressedScreen(val text: String, val shownIds: Set<Int>, val omitted: Int)

/**
 * 把一屏控件压成给模型看的紧凑文字，每行一个控件：
 *
 *     #12 开关 "无线网络" [开] @540,820
 *
 * 规则：只留可交互的和带文字的；可点击容器里纯文字的子控件并进容器一行；
 * 空容器丢掉；重复的丢掉；太长时优先留可交互控件，并说明省略了多少。
 */
object ScreenCompressor {
    const val DEFAULT_MAX_CHARS = 6000
    private const val MAX_LABEL_CHARS = 80
    private const val FOOTER_RESERVE = 90

    private class Entry(val node: UiNode, val label: String, val interactive: Boolean, val line: String)

    fun compress(
        packageName: String?,
        width: Int,
        height: Int,
        nodes: List<UiNode>,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): CompressedScreen {
        val entries = buildEntries(nodes)
        val header = buildString {
            append("屏幕 ${width}x$height")
            if (!packageName.isNullOrBlank()) append("，应用 $packageName")
            append("，共 ${entries.size} 个有效控件")
        }
        val budget = maxChars - header.length - 1
        val keep = selectWithinBudget(entries, budget)
        val shown = entries.filter { it in keep }
        val omitted = entries.size - shown.size
        val omittedInteractive = entries.count { it !in keep && it.interactive }

        val text = buildString {
            append(header)
            if (shown.isEmpty()) append("\n（屏幕上没有可见的文字或可操作控件）")
            for (e in shown) append('\n').append(e.line)
            if (omitted > 0) {
                append("\n（因篇幅省略了 $omitted 个控件，其中可交互 $omittedInteractive 个；可滚动后重新读屏查看更多）")
            }
        }
        return CompressedScreen(text, shown.map { it.node.id }.toSet(), omitted)
    }

    private fun selectWithinBudget(entries: List<Entry>, budget: Int): Set<Entry> {
        val total = entries.sumOf { it.line.length + 1 }
        if (total <= budget) return entries.toSet()
        var left = budget - FOOTER_RESERVE
        val keep = HashSet<Entry>()
        // 先保证可交互的，再用剩下的空间放纯文字
        for (pass in listOf(true, false)) {
            for (e in entries) {
                if (e.interactive != pass) continue
                val cost = e.line.length + 1
                if (cost <= left) {
                    keep += e
                    left -= cost
                }
            }
        }
        return keep
    }

    private fun buildEntries(nodes: List<UiNode>): List<Entry> {
        val children = nodes.groupBy { it.parentId }
        val byId = nodes.associateBy { it.id }
        val consumed = HashSet<Int>()
        val mergedTexts = HashMap<Int, List<String>>()

        // 可点击的容器：把里面不可交互的子控件的文字并进来
        for (n in nodes) {
            if (!(n.clickable || n.longClickable) || n.editable) continue
            val texts = ArrayList<String>()
            fun walk(parent: Int) {
                for (c in children[parent].orEmpty()) {
                    if (isInteractive(c)) continue
                    consumed += c.id
                    ownLabel(c)?.let { texts += it }
                    walk(c.id)
                }
            }
            walk(n.id)
            if (texts.isNotEmpty()) mergedTexts[n.id] = texts
        }

        val result = ArrayList<Entry>()
        val seen = HashSet<String>()
        val labelOfEntry = HashMap<Int, String>()
        for (n in nodes) {
            if (n.id in consumed) continue
            val own = ownLabel(n)
            val merged = mergedTexts[n.id].orEmpty()
            val label = (listOfNotNull(own) + merged).distinct().joinToString(" / ").let(::cut)
            val interactive = isInteractive(n)
            val type = typeName(n)

            val keepIt = when {
                n.editable || n.checkable || n.scrollable -> true
                interactive -> label.isNotEmpty() || isLeafWidget(n)
                else -> label.isNotEmpty()
            }
            if (!keepIt) continue
            // 文字和父控件完全一样，没有信息量
            if (!interactive && label.isNotEmpty() && n.parentId != null && labelOfEntry[n.parentId] == label) continue
            val key = "$type|$label|${n.bounds.centerX},${n.bounds.centerY}"
            if (!seen.add(key)) continue

            labelOfEntry[n.id] = label
            result += Entry(n, label, interactive, line(n, type, label))
        }
        return result
    }

    private fun line(n: UiNode, type: String, label: String): String = buildString {
        append('#').append(n.id).append(' ').append(type)
        if (label.isNotEmpty()) append(" \"").append(label).append('"')
        else if (n.editable && !n.hint.isNullOrBlank()) append(" 提示:\"").append(cut(clean(n.hint))).append('"')
        else n.resourceId?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { append(" (id:").append(it).append(')') }
        val states = states(n)
        if (states.isNotEmpty()) append(" [").append(states.joinToString(",")).append(']')
        append(" @").append(n.bounds.centerX).append(',').append(n.bounds.centerY)
    }

    private fun states(n: UiNode): List<String> {
        val s = ArrayList<String>()
        if (n.checkable) {
            val simple = simpleName(n)
            val onOff = "switch" in simple || "toggle" in simple
            s += if (n.checked) (if (onOff) "开" else "已勾选") else (if (onOff) "关" else "未勾选")
        }
        if (n.selected) s += "选中"
        if (n.editable) {
            s += "可输入"
            if (n.focused) s += "焦点"
        }
        if (n.scrollable) s += "可滚动"
        if (!n.enabled) s += "不可用"
        return s
    }

    private fun isInteractive(n: UiNode) =
        n.clickable || n.longClickable || n.editable || n.checkable || n.scrollable

    private fun isLeafWidget(n: UiNode): Boolean {
        val s = simpleName(n)
        return listOf("button", "image", "switch", "checkbox", "radio", "toggle", "seekbar", "spinner", "tab").any { it in s }
    }

    private fun ownLabel(n: UiNode): String? {
        val text = clean(n.text)
        val desc = clean(n.contentDescription)
        return when {
            text.isNotEmpty() && desc.isNotEmpty() && text != desc -> "$text（$desc）"
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            else -> null
        }
    }

    private fun clean(s: String?): String = s.orEmpty().replace(Regex("\\s+"), " ").trim()

    private fun cut(s: String): String = if (s.length <= MAX_LABEL_CHARS) s else s.take(MAX_LABEL_CHARS) + "…"

    private fun simpleName(n: UiNode): String =
        n.className.substringAfterLast('.').substringAfterLast('$').lowercase()

    private fun typeName(n: UiNode): String {
        val s = simpleName(n)
        return when {
            "password" in s -> "密码框"
            n.editable || "edittext" in s -> "输入框"
            "imagebutton" in s -> "图标按钮"
            "button" in s && "radio" !in s && "toggle" !in s -> "按钮"
            "checkbox" in s -> "复选框"
            "radio" in s -> "单选"
            "switch" in s || "toggle" in s -> "开关"
            "seekbar" in s || "slider" in s -> "滑块"
            "spinner" in s -> "下拉框"
            "tab" in s -> "标签"
            "webview" in s -> "网页"
            "progress" in s -> "进度条"
            "recycler" in s || "listview" in s || "gridview" in s -> "列表"
            "scroll" in s || "pager" in s || n.scrollable -> "滚动区"
            "image" in s -> "图片"
            "textview" in s || "text" in s -> if (n.clickable) "可点击文字" else "文字"
            n.clickable || n.longClickable -> "可点击项"
            else -> "区域"
        }
    }
}
