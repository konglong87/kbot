package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tool.Tool

/** 手机工具：读屏、点击、长按、输入、滑动、滚动、返回、回桌面、打开 App、截屏，组名 ToolGroups.PHONE。 */
object PhoneTools {
    fun create(classifier: SensitivityClassifier): List<Tool> = create(classifier, PhoneToolConfig())

    internal fun create(classifier: SensitivityClassifier, config: PhoneToolConfig): List<Tool> =
        PhoneToolkit(classifier, config).tools()
}

/** 动作后等界面稳定的节奏，单测里用虚拟时间，所以默认值不影响测试速度。 */
internal data class PhoneToolConfig(
    /** 动作后先等这么久再读屏。 */
    val settleMillis: Long = 600,
    /** 再读一次之前的间隔；两次读到一样就认为稳定。 */
    val stableMillis: Long = 400,
    /** 最多再多读几次。 */
    val extraReads: Int = 2,
    /** 打开应用比别的动作慢，额外多等一会儿再读屏。 */
    val launchExtraMillis: Long = 800,
    /** 虚拟屏上输入文字：先点输入框，等一下再输入。 */
    val virtualTapGapMillis: Long = 350,
)
