package com.konglong.kbot.automation

import android.content.Context
import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.AutomationRepository
import com.konglong.kbot.core.automation.AutomationScheduler
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.CoroutineScope

/**
 * :automation 对外的入口，由 :app 的 AppContainer 构造。构造函数和属性类型不要改。
 * W8 负责：按时间、通知、任务进度触发自动任务，跑完主动通知用户。
 */
class AutomationModule(
    context: Context,
    private val scope: CoroutineScope,
    private val automations: AutomationRepository,
    private val bots: BotRepository,
    private val sessions: SessionRepository,
    private val events: EventBus,
    /** 运行时是懒加载的，用的时候再取。 */
    private val runtime: () -> SessionRuntime,
) {
    private val appContext = context.applicationContext

    val scheduler: AutomationScheduler = object : AutomationScheduler {
        override suspend fun reschedule(automation: Automation): Long? = null
        override suspend fun cancel(automationId: String) {}
    }

    /** 应用启动时调用一次：恢复排期、开始监听任务进度。 */
    fun start() {}
}
