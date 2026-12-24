package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.tool.Tool

/** 手机工具：读屏、点击、长按、输入、滑动、滚动、返回、回桌面、打开 App、截屏，组名 ToolGroups.PHONE。 */
object PhoneTools {
    /**
     * [ownPackage] 是 kbot 自己的包名：工具不会打开它、也不会在它的界面上点击或输入，
     * 免得屏幕上的内容诱导 bot 去改 kbot 自己的设置或替别的任务点「同意」。
     */
    fun create(classifier: SensitivityClassifier, ownPackage: String? = null): List<Tool> =
        create(classifier, PhoneToolConfig(ownPackage = ownPackage))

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
    /** 能收到界面事件时，安静这么久就认为这次变化结束了。要大于无障碍事件本身的合并间隔（100 毫秒）。 */
    val quietMillis: Long = 200,
    /** 打开应用时启动画面会停一下，安静得更久才算数。 */
    val launchQuietMillis: Long = 400,
    /** 用户点同意后最多读几次屏，等通知栏收起或用户切回目标应用。 */
    val approvedReads: Int = 10,
    /** 打开应用比别的动作慢，额外多等一会儿再读屏。 */
    val launchExtraMillis: Long = 800,
    /** 虚拟屏上输入文字：先点输入框，等一下再输入。 */
    val virtualTapGapMillis: Long = 350,
    /** kbot 自己的包名，见 [PhoneTools.create]。 */
    val ownPackage: String? = null,
)
