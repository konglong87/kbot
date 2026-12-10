package com.konglong.kbot.ui.automations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.TriggerClock
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.repo.SessionQuery
import com.konglong.kbot.core.session.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
internal class AutomationEditViewModel(
    private val container: AppContainer,
    private val automationId: String?,
    presetBotId: String?,
) : ViewModel() {
    private val repo = container.data.automations
    private val zone = ZoneId.systemDefault()
    private var existing: Automation? = null

    /** 加载完之前是 null。 */
    val form = MutableStateFlow<AutomationForm?>(null)
    val notFound = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    val bots: StateFlow<List<BotConfig>> = container.data.bots.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 选中 bot 名下最近的 session，给「任务跑完」挑要等的那一个。 */
    val sessionsOfBot: StateFlow<List<Session>> = form.map { it?.botId }.distinctUntilChanged().flatMapLatest { id ->
        if (id == null) kotlinx.coroutines.flow.flowOf(emptyList())
        else container.data.sessions.observe(SessionQuery(botId = id)).map { it.take(8) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            if (automationId == null) {
                val first = presetBotId ?: container.data.bots.observeAll().first().firstOrNull()?.id
                form.value = AutomationForm.fresh(first, now, zone)
            } else {
                val a = repo.get(automationId)
                if (a == null) notFound.value = true else {
                    existing = a
                    form.value = AutomationForm.from(a, zone)
                }
            }
        }
    }

    fun edit(change: (AutomationForm) -> AutomationForm) {
        form.value = form.value?.let(change)
        error.value = null
    }

    /** 校验通过后保存并排期，然后在主线程回调 [onDone]；有问题时把原因放进 [error]。 */
    fun save(onDone: () -> Unit) {
        val f = form.value ?: return
        val now = System.currentTimeMillis()
        f.problem(zone, now)?.let { error.value = it; return }
        val trigger = (f.toTrigger(zone, now) as TriggerResult.Valid).trigger
        val old = existing
        val automation = Automation(
            id = old?.id ?: UUID.randomUUID().toString(),
            botId = f.botId!!,
            title = f.effectiveTitle(),
            prompt = f.prompt.trim(),
            trigger = trigger,
            sessionId = old?.sessionId,
            displayMode = f.displayMode,
            enabled = f.enabled,
            lastRunAtMillis = old?.lastRunAtMillis,
            nextRunAtMillis = if (f.enabled) TriggerClock.nextRun(trigger, now, zone) else null,
            createdAtMillis = old?.createdAtMillis ?: now,
            updatedAtMillis = now,
        )
        viewModelScope.launch {
            // 排期要在应用级作用域里做完，页面马上关掉也不会半途取消。
            container.appScope.launch {
                repo.upsert(automation)
                if (automation.enabled) container.automation.scheduler.reschedule(automation)
                else container.automation.scheduler.cancel(automation.id)
            }.join()
            onDone()
        }
    }
}
