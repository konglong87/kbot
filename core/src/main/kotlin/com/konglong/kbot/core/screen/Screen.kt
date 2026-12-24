package com.konglong.kbot.core.screen

import com.konglong.kbot.core.confirm.SensitiveKind
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** session 操作哪块屏。 */
@Serializable
sealed interface DisplayTarget {
    /** 用户眼前的主屏（displayId 0）。 */
    @Serializable
    data object Main : DisplayTarget

    /** 后台虚拟屏，由 [VirtualDisplayHost] 创建。 */
    @Serializable
    data class Virtual(val displayId: Int) : DisplayTarget
}

/** 屏幕上的一个矩形，像素坐标，right/bottom 不含。 */
@Serializable
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** 读屏得到的一个控件。[id] 只在同一份 [ScreenSnapshot] 内有效。 */
@Serializable
data class UiNode(
    val id: Int,
    val parentId: Int?,
    val className: String,
    val text: String? = null,
    val contentDescription: String? = null,
    val hint: String? = null,
    val resourceId: String? = null,
    val bounds: Bounds,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val selected: Boolean = false,
)

/**
 * 一次读屏的结果。
 * [nodes] 是压缩前的控件（只保留可见的），[modelText] 是压缩后给模型看的文字。
 */
@Serializable
data class ScreenSnapshot(
    val target: DisplayTarget,
    val packageName: String?,
    val width: Int,
    val height: Int,
    val nodes: List<UiNode>,
    val modelText: String,
    val capturedAtMillis: Long,
)

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

/** 对屏幕做的动作。坐标是该屏的像素坐标；带 nodeId 的动作引用最近一次 [ScreenSnapshot] 里的控件。 */
@Serializable
sealed interface ScreenAction {
    @Serializable data class Tap(val x: Int, val y: Int) : ScreenAction
    @Serializable data class TapNode(val nodeId: Int) : ScreenAction
    @Serializable data class LongPress(val x: Int, val y: Int, val durationMillis: Long = 600) : ScreenAction
    /** 往 [nodeId] 指的输入框（为空时用当前焦点）里输入文字，[replace] 为 true 时先清空。 */
    @Serializable data class InputText(val text: String, val nodeId: Int? = null, val replace: Boolean = true) : ScreenAction
    @Serializable data class Swipe(val fromX: Int, val fromY: Int, val toX: Int, val toY: Int, val durationMillis: Long = 300) : ScreenAction
    @Serializable data class Scroll(val direction: ScrollDirection, val nodeId: Int? = null) : ScreenAction
    @Serializable data object Back : ScreenAction
    @Serializable data object Home : ScreenAction
    @Serializable data class LaunchApp(val packageName: String) : ScreenAction
}

data class ActionOutcome(val ok: Boolean, val message: String = "")

/** 读屏：按目标屏读出控件树并压缩。主屏和虚拟屏都由无障碍服务实现。 */
interface ScreenReader {
    suspend fun read(target: DisplayTarget): ScreenSnapshot
}

/** 执行动作。主屏用无障碍手势实现；虚拟屏用 shell 注入输入实现。 */
interface ScreenActuator {
    suspend fun perform(target: DisplayTarget, action: ScreenAction): ActionOutcome
}

/** 截屏，返回 PNG/JPEG 字节和类型；拿不到时返回 null。 */
data class Screenshot(val mediaType: String, val bytes: ByteArray, val width: Int, val height: Int)

interface ScreenCapturer {
    suspend fun capture(target: DisplayTarget): Screenshot?
}

/** 某一块屏的界面变化信号。只说明「有动静」，不说明变成了什么，也不保证每次变化都有信号。 */
interface ScreenWatch {
    /** 每收到一次界面事件就加一。 */
    val changes: StateFlow<Long>
    /** 现在前台是哪个应用；只看窗口，不读控件。 */
    fun foreground(): String?
}

/** 绑定到某一块屏的操作入口，工具通过 [com.konglong.kbot.core.tool.ToolContext.screen] 拿到。 */
interface ScreenController {
    val target: DisplayTarget
    suspend fun read(): ScreenSnapshot
    suspend fun perform(action: ScreenAction): ActionOutcome
    suspend fun screenshot(): Screenshot?
    /** 收不到这块屏的界面事件时返回 null，调用方按固定时间等。 */
    fun watch(): ScreenWatch? = null
}

/**
 * 模型不只靠工具读屏的场景（实时通话会主动推屏幕摘要）：由控制器说明模型最近一次真正看到的是哪一屏。
 * 工具拿它和执行前的最新一屏比对，[seen] 为空表示模型还没看过屏幕，不能凭空操作控件。
 */
interface ModelAwareScreenController : ScreenController {
    val seen: ScreenSnapshot?
    /** 重新读屏，整页内容和最近一次 [read] 时是否一样。用在用户确认之后：用户同意的是当时那一页上的事。 */
    suspend fun pageUnchanged(): Boolean
}

/** 只有具备明确后置条件的控制器可替代通用稳定等待，失败返回 null，不能补发点击。 */
interface VerifiedScreenController : ScreenController {
    suspend fun awaitVerifiedScreen(): ScreenSnapshot?
}

class CompositeScreenController(
    override val target: DisplayTarget,
    private val reader: ScreenReader,
    private val actuator: ScreenActuator,
    private val capturer: ScreenCapturer,
    private val watcher: (DisplayTarget) -> ScreenWatch? = { null },
) : ScreenController {
    override suspend fun read() = reader.read(target)
    override suspend fun perform(action: ScreenAction) = actuator.perform(target, action)
    override suspend fun screenshot() = capturer.capture(target)
    override fun watch() = watcher(target)
}

/** 判断一个动作是否敏感（付款、发消息等），敏感时返回种类和给用户看的说明。 */
data class Sensitivity(val kind: SensitiveKind, val summary: String)

fun interface SensitivityClassifier {
    fun classify(action: ScreenAction, snapshot: ScreenSnapshot?): Sensitivity?
}

/** 后台虚拟屏。由 :shell 在拿到 shell 权限后实现。 */
data class VirtualDisplaySpec(val name: String, val width: Int = 1080, val height: Int = 2340, val densityDpi: Int = 440)

data class VirtualDisplayHandle(val displayId: Int, val spec: VirtualDisplaySpec)

interface VirtualDisplayHost {
    /** 当前能不能建虚拟屏（shell 权限是否就绪）。 */
    suspend fun isAvailable(): Boolean
    suspend fun create(spec: VirtualDisplaySpec): VirtualDisplayHandle
    suspend fun release(displayId: Int)
    suspend fun launchApp(displayId: Int, packageName: String): ActionOutcome
}

/** 按目标屏造出 [ScreenController]，由 :app 组装（主屏和虚拟屏用不同的执行器）。 */
fun interface ScreenControllerFactory {
    fun create(target: DisplayTarget): ScreenController
}
