package com.konglong.kbot.ui.automations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.TriggerClock
import com.konglong.kbot.core.bot.BotConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class AutomationRow(val automation: Automation, val bot: BotConfig?)

internal class AutomationListViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.data.automations
    private val scheduler = container.automation.scheduler

    val rows: StateFlow<List<AutomationRow>?> = combine(repo.observeAll(), container.data.bots.observeAll()) { list, bots ->
        val byId = bots.associateBy { it.id }
        list.map { AutomationRow(it, byId[it.botId]) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** 要弹给用户看的一句话（字符串资源 id）。 */
    val messages: SharedFlow<Int> = _messages

    // 写操作放在应用级作用域里，页面关掉也不会半途取消。
    fun setEnabled(a: Automation, enabled: Boolean) {
        container.appScope.launch {
            val now = System.currentTimeMillis()
            if (enabled && TriggerClock.validate(a.trigger, now) != null) {
                _messages.tryEmit(R.string.automations_enable_failed)
                return@launch
            }
            val updated = a.copy(enabled = enabled, updatedAtMillis = now, nextRunAtMillis = if (enabled) a.nextRunAtMillis else null)
            repo.upsert(updated)
            if (enabled) scheduler.reschedule(updated) else scheduler.cancel(a.id)
        }
    }

    fun delete(a: Automation) {
        container.appScope.launch {
            scheduler.cancel(a.id)
            repo.delete(a.id)
        }
    }

    fun runNow(a: Automation) {
        container.appScope.launch {
            val ok = container.automation.runNow(a.id)
            _messages.tryEmit(if (ok) R.string.automations_run_now_started else R.string.automations_run_now_failed)
        }
    }
}
