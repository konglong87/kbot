package com.konglong.kbot.security

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * debug 包里给开发验证用的组件（能以 shell 身份执行命令、改剪贴板等）必须只对 shell 开放：
 * 导出的组件都要求 android.permission.DUMP，普通应用拿不到这个权限，adb shell 有。
 */
class DebugComponentsProtectedTest {
    private val manifests = listOf("src/debug/AndroidManifest.xml", "../shell/src/debug/AndroidManifest.xml")

    @Test
    fun `debug 清单里导出的组件都要求 DUMP 权限`() {
        var checked = 0
        for (path in manifests) {
            val file = File(path)
            if (!file.exists()) fail("找不到 $path（工作目录 ${File(".").absolutePath}）")
            val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
            for (tag in listOf("receiver", "activity", "service", "provider")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val e = nodes.item(i) as Element
                    val name = e.getAttributeNS(ANDROID, "name")
                    val exported = e.getAttributeNS(ANDROID, "exported") == "true"
                    if (!exported) continue
                    checked++
                    assertTrue(
                        e.getAttributeNS(ANDROID, "permission") == DUMP,
                        "$path 里的 $tag $name 导出了，但没有要求 $DUMP",
                    )
                }
            }
        }
        assertTrue(checked > 0, "没检查到任何导出组件，测试本身可能失效了")
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
        const val DUMP = "android.permission.DUMP"
    }
}
