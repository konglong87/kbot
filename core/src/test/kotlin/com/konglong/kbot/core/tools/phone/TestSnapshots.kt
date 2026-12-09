package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.UiNode

internal fun uiNode(
    id: Int,
    text: String? = null,
    parent: Int? = null,
    cls: String = "android.widget.TextView",
    b: Bounds = Bounds(0, id * 100, 1080, id * 100 + 90),
    block: (UiNode) -> UiNode = { it },
) = block(UiNode(id = id, parentId = parent, className = cls, text = text, bounds = b))

internal fun button(id: Int, text: String, b: Bounds = Bounds(0, id * 100, 1080, id * 100 + 90)) =
    uiNode(id, text, cls = "android.widget.Button", b = b) { it.copy(clickable = true) }

internal fun snapshotOf(
    vararg nodes: UiNode,
    target: DisplayTarget = DisplayTarget.Main,
    pkg: String? = "com.example.app",
    text: String = "屏幕文字",
) = ScreenSnapshot(target, pkg, 1080, 2340, nodes.toList(), text, 0L)
