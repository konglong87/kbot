package com.konglong.kbot.core.screen.compress

import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenCompressorTest {
    private fun node(
        id: Int,
        parent: Int? = null,
        cls: String = "android.view.View",
        text: String? = null,
        desc: String? = null,
        b: Bounds = Bounds(0, id * 100, 1080, id * 100 + 90),
        block: (UiNode) -> UiNode = { it },
    ) = block(UiNode(id = id, parentId = parent, className = cls, text = text, contentDescription = desc, bounds = b))

    private fun compress(vararg nodes: UiNode, max: Int = 6000) =
        ScreenCompressor.compress("com.example.app", 1080, 2340, nodes.toList(), max)

    private fun lines(c: CompressedScreen) = c.text.lines()

    @Test
    fun `头部带尺寸和包名`() {
        val c = compress(node(0, text = "你好", cls = "android.widget.TextView"))
        assertTrue(lines(c)[0].startsWith("屏幕 1080x2340，应用 com.example.app"))
    }

    @Test
    fun `空容器被丢掉`() {
        val c = compress(
            node(0, cls = "android.widget.FrameLayout"),
            node(1, parent = 0, cls = "android.widget.LinearLayout"),
            node(2, parent = 1, cls = "android.widget.TextView", text = "标题"),
        )
        assertEquals(setOf(2), c.shownIds)
    }

    @Test
    fun `可点击容器合并纯文字子控件`() {
        val row = node(0, cls = "android.widget.LinearLayout", b = Bounds(0, 100, 1080, 300)) { it.copy(clickable = true) }
        val t1 = node(1, parent = 0, cls = "android.widget.TextView", text = "无线网络")
        val t2 = node(2, parent = 0, cls = "android.widget.TextView", text = "已连接")
        val c = compress(row, t1, t2)
        assertEquals(setOf(0), c.shownIds)
        assertTrue(c.text.contains("\"无线网络 / 已连接\""))
        assertTrue(c.text.contains("@540,200"))
    }

    @Test
    fun `合并时不吞掉可交互的子控件`() {
        val row = node(0, cls = "android.widget.LinearLayout") { it.copy(clickable = true) }
        val label = node(1, parent = 0, cls = "android.widget.TextView", text = "蓝牙")
        val sw = node(2, parent = 0, cls = "android.widget.Switch") { it.copy(checkable = true, checked = true, clickable = true) }
        val c = compress(row, label, sw)
        assertEquals(setOf(0, 2), c.shownIds)
        assertTrue(c.text.contains("开关 (") || c.text.contains("开关 [开]"))
        assertTrue(c.text.contains("[开]"))
    }

    @Test
    fun `开关和复选框状态`() {
        val c = compress(
            node(0, cls = "android.widget.Switch", text = "飞行模式") { it.copy(checkable = true, checked = false) },
            node(1, cls = "android.widget.CheckBox", text = "记住我") { it.copy(checkable = true, checked = true) },
        )
        assertTrue(c.text.contains("开关 \"飞行模式\" [关]"))
        assertTrue(c.text.contains("复选框 \"记住我\" [已勾选]"))
    }

    @Test
    fun `输入框显示可输入和提示`() {
        val c = compress(
            node(0, cls = "android.widget.EditText") { it.copy(editable = true, hint = "搜索设置", focused = true) },
            node(1, cls = "android.widget.EditText", text = "你好") { it.copy(editable = true) },
        )
        assertTrue(c.text.contains("输入框 提示:\"搜索设置\" [可输入,焦点]"))
        assertTrue(c.text.contains("输入框 \"你好\" [可输入]"))
    }

    @Test
    fun `没有文字的图标按钮用资源名兜底`() {
        val c = compress(
            node(0, cls = "android.widget.ImageButton") { it.copy(clickable = true, resourceId = "com.example:id/btn_search") },
        )
        assertTrue(c.text.contains("图标按钮 (id:btn_search)"))
    }

    @Test
    fun `没有文字的可点击空容器丢掉`() {
        val c = compress(node(0, cls = "android.widget.FrameLayout") { it.copy(clickable = true) })
        assertTrue(c.shownIds.isEmpty())
        assertTrue(c.text.contains("没有可见的文字"))
    }

    @Test
    fun `可滚动区域保留并标注`() {
        val c = compress(node(0, cls = "androidx.recyclerview.widget.RecyclerView") { it.copy(scrollable = true) })
        assertTrue(c.text.contains("列表 [可滚动]"))
    }

    @Test
    fun `不可用控件有标注`() {
        val c = compress(node(0, cls = "android.widget.Button", text = "提交") { it.copy(clickable = true, enabled = false) })
        assertTrue(c.text.contains("[不可用]"))
    }

    @Test
    fun `重复控件去重`() {
        val b = Bounds(0, 0, 100, 100)
        val c = compress(
            node(0, cls = "android.widget.TextView", text = "重复", b = b),
            node(1, cls = "android.widget.TextView", text = "重复", b = b),
        )
        assertEquals(setOf(0), c.shownIds)
    }

    @Test
    fun `文字和父控件相同时去掉`() {
        val c = compress(
            node(0, cls = "android.widget.TextView", text = "标题", b = Bounds(0, 0, 100, 100)),
            node(1, parent = 0, cls = "android.widget.TextView", text = "标题", b = Bounds(10, 10, 90, 90)),
        )
        assertEquals(setOf(0), c.shownIds)
    }

    @Test
    fun `文字和描述不同时都保留`() {
        val c = compress(node(0, cls = "android.widget.Button", text = "更多", desc = "更多选项") { it.copy(clickable = true) })
        assertTrue(c.text.contains("\"更多（更多选项）\""))
    }

    @Test
    fun `多余空白和换行被折叠`() {
        val c = compress(node(0, cls = "android.widget.TextView", text = "第一行\n  第二行"))
        assertTrue(c.text.contains("\"第一行 第二行\""))
    }

    @Test
    fun `超长文字被截断`() {
        val c = compress(node(0, cls = "android.widget.TextView", text = "字".repeat(300)))
        val line = lines(c).first { it.startsWith("#0") }
        assertTrue(line.length < 130)
        assertTrue(line.contains("…"))
    }

    @Test
    fun `超长时优先保留可交互控件并说明省略数`() {
        val nodes = ArrayList<UiNode>()
        // 40 个纯文字 + 5 个按钮，预算很小
        for (i in 0 until 40) nodes += node(i, cls = "android.widget.TextView", text = "说明文字第${i}条，内容比较长一点点")
        for (i in 40 until 45) nodes += node(i, cls = "android.widget.Button", text = "按钮$i") { it.copy(clickable = true) }
        val c = ScreenCompressor.compress("p", 1080, 2340, nodes, maxChars = 900)
        assertTrue(c.text.length <= 900, "长度 ${c.text.length}")
        for (i in 40 until 45) assertTrue(i in c.shownIds, "按钮 $i 应保留")
        assertTrue(c.omitted > 0)
        assertTrue(c.text.contains("省略了 ${c.omitted} 个控件，其中可交互 0 个"))
        // 保留的行保持原来的先后顺序
        val ids = lines(c).filter { it.startsWith("#") }.map { it.substringAfter('#').substringBefore(' ').toInt() }
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun `可交互也放不下时说明其中可交互数`() {
        val nodes = (0 until 60).map { node(it, cls = "android.widget.Button", text = "按钮编号$it") { n -> n.copy(clickable = true) } }
        val c = ScreenCompressor.compress("p", 1080, 2340, nodes, maxChars = 700)
        assertTrue(c.omitted > 0)
        assertTrue(c.text.contains("其中可交互 ${c.omitted} 个"))
    }

    @Test
    fun `预算够时一个都不省略`() {
        val c = compress(
            node(0, cls = "android.widget.TextView", text = "a"),
            node(1, cls = "android.widget.Button", text = "b") { it.copy(clickable = true) },
        )
        assertEquals(0, c.omitted)
        assertFalse(c.text.contains("省略"))
    }

    @Test
    fun `密码框有专门类型`() {
        val c = compress(node(0, cls = "android.widget.EditText\$Password", text = "••••") { it.copy(editable = true) })
        assertTrue(c.text.contains("密码框"))
    }
}
