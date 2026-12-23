package com.konglong.kbot.live

import com.konglong.kbot.core.realtime.ScreenContextProjector
import com.konglong.kbot.core.realtime.ScreenShareConsent
import com.konglong.kbot.core.realtime.SeenScreen
import com.konglong.kbot.core.screen.ActionOutcome
import com.konglong.kbot.core.screen.ModelAwareScreenController
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenController
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.tools.phone.TargetCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** 现在的屏幕能不能共享，由 :device 回答。 */
internal interface ShareSurface {
    fun locked(): Boolean
    /** 前台只有 [pkg] 这一个应用，而且不是 kbot 自己或系统权限窗口。 */
    fun canOperate(pkg: String?): Boolean
    /** 除此之外，整屏画面上也没有盖着通知、输入法或别的悬浮内容。 */
    fun canFrame(pkg: String?): Boolean
}

/**
 * 云端通话里的手机工具看到和操作的屏幕，每次工具调用一个。
 * 读到的都是去掉敏感内容的一屏；动手之前（包括等用户确认之后）再读一次，目标控件变了就不做。
 */
internal class SharedScreen(
    private val delegate: ScreenController,
    private val surface: ShareSurface,
    private val consent: ScreenShareConsent,
    private val seenByModel: SeenScreen,
) : ModelAwareScreenController {
    override val target = delegate.target
    override val seen get() = seenByModel.current
    private val projector = ScreenContextProjector()
    private var last: ScreenSnapshot? = null
    private var lastPage: List<Any?>? = null

    override suspend fun read(): ScreenSnapshot {
        for (attempt in 1..READ_ATTEMPTS) {
            check(consent.permitsCapture()) { "屏幕共享已停止" }
            val raw = delegate.read()
            if (surface.canOperate(raw.packageName)) {
                val safe = projector.sanitizeForTools(raw, consent)
                    ?: error("当前页面可能有密码、付款或账户信息，不能共享。请让用户自己操作")
                if (surface.canOperate(raw.packageName)) {
                    lastPage = fingerprint(raw)
                    return safe.also { last = it }
                }
            }
            // 切换页面的瞬间会同时有两个窗口，稍等再看
            if (attempt < READ_ATTEMPTS) delay(READ_RETRY_MS)
        }
        error("当前页面不能共享：可能是 kbot 自己的界面、系统权限窗口、锁屏或分屏")
    }

    override suspend fun perform(action: ScreenAction): ActionOutcome {
        if (!consent.permitsCapture()) return ActionOutcome(false, "屏幕共享已停止")
        if (surface.locked()) return ActionOutcome(false, "手机锁着")
        // 打开应用和回桌面不碰当前页面上的东西；其余动作都要确认页面还是刚才那一页
        if (action !is ScreenAction.LaunchApp && action != ScreenAction.Home) {
            val judged = if (action == ScreenAction.Back) seen else last
            val now = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return ActionOutcome(false, e.message ?: "读不到当前页面")
            }
            if (judged == null || TargetCheck.changed(action, judged, now)) {
                return ActionOutcome(false, "页面在动手之前变了，没有执行。请重新读屏")
            }
        }
        currentCoroutineContext().ensureActive()
        return delegate.perform(action)
    }

    override suspend fun pageUnchanged(): Boolean {
        val was = lastPage ?: return false
        read()
        return lastPage == was
    }

    /**
     * 整页的内容指纹，只留在本机。用过滤前的原文比对，打过码的手机号、账号换了也看得出来。
     * 倒计时和时钟一直在跳，不算变化。
     */
    private fun fingerprint(page: ScreenSnapshot): List<Any?> = listOf<Any?>(page.packageName) + page.nodes.map {
        listOf(it.className, steady(it.text), steady(it.contentDescription), it.checked, it.selected)
    }

    private fun steady(text: String?) = text?.replace(TICKING, "#")

    /** 画面由 [ScreenStream] 统一检查后发送，工具不能直接截屏。 */
    override suspend fun screenshot(): Screenshot? = null

    /** 工具结果发给模型时调用：结果里真的带着最近读到的一屏，才算模型看过它。 */
    fun shown(output: String) {
        last?.takeIf { it.modelText.isNotEmpty() && it.modelText in output }?.let(seenByModel::saw)
    }

    private companion object {
        const val READ_ATTEMPTS = 3
        const val READ_RETRY_MS = 300L
        /** 「14:59」「1:02:03」「59 秒」「00时14分59秒」「30s」这类。金额不会写成这样。 */
        val TICKING = Regex("\\d{1,2}(?::\\d{2}){1,2}|(?:\\d+\\s*[时分]\\s*)*\\d+\\s*秒|\\d+\\s*s(?![A-Za-z])")
    }
}
