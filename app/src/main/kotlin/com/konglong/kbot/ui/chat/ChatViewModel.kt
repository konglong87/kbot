package com.konglong.kbot.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.confirm.ConfirmationDecision
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.event.forSession
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.model.Role
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.core.session.UserTurn
import com.konglong.kbot.core.session.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 需要提示用户的一次性消息，界面按种类映射成文案。 */
enum class ChatNotice { ALREADY_RUNNING, SEND_FAILED, IMAGE_FAILED, IMAGE_LIMIT }

data class ChatUiState(
    /** 仓库里的第一份数据还没到。 */
    val loading: Boolean = true,
    val session: Session? = null,
    val bot: BotConfig? = null,
    val items: List<ChatItem> = emptyList(),
    /** 新 session 还没有任何消息时显示的 bot 开场白。 */
    val greeting: String? = null,
    /** 助手正在生成、还没落库的文字。 */
    val streamingText: String = "",
    val pendingConfirmation: ConfirmationRequest? = null,
    val draftImages: List<ContentBlock.Image> = emptyList(),
    val notice: ChatNotice? = null,
) {
    val isActive: Boolean get() = session?.state?.isActive == true

    /** 状态是「等你确认」，但这个页面没见过对应的请求（比如请求发生在页面创建之前）。 */
    val confirmationLost: Boolean
        get() = session?.state == SessionState.AWAITING_CONFIRMATION && pendingConfirmation == null

    /** 失败，或被停下且留有原因时，底部要显示提示条和「继续」。 */
    val showStopped: Boolean
        get() = session?.let { it.state == SessionState.FAILED || (it.state == SessionState.IDLE && !it.lastError.isNullOrBlank()) } == true

    val lastError: String? get() = session?.lastError?.takeIf { it.isNotBlank() }

}

/**
 * 聊天页的逻辑。消息和 session 状态以仓库为准；事件只负责流式文字、确认请求、工具摘要这些临时信息。
 * 事件在创建时就开始收，页面离开后 ViewModel 还在（挂在 Activity 上），所以回到页面时仍能看到待确认的请求。
 */
class ChatViewModel(
    private val sessionId: String,
    private val sessions: SessionRepository,
    private val messages: MessageRepository,
    private val bots: BotRepository,
    private val events: EventBus,
    private val runtime: SessionRuntime,
) : ViewModel() {

    /** 输入框内容放在 Compose 状态里，打字时立刻生效，不经过异步管道。 */
    var input: String by mutableStateOf("")
        private set

    private data class Local(
        val streaming: String = "",
        val pending: ConfirmationRequest? = null,
        val draftImages: List<ContentBlock.Image> = emptyList(),
        val notice: ChatNotice? = null,
        val toolSummaries: Map<String, String> = emptyMap(),
    )

    private val local = MutableStateFlow(Local())

    init {
        viewModelScope.launch { events.forSession(sessionId).collect(::onEvent) }
    }

    private fun onEvent(event: KbotEvent) {
        when (event) {
            is KbotEvent.TextDelta -> local.update { it.copy(streaming = it.streaming + event.text) }
            is KbotEvent.MessageAppended ->
                if (event.message.role == Role.ASSISTANT) local.update { it.copy(streaming = "") }
            is KbotEvent.ConfirmationRequested -> local.update { it.copy(pending = event.request) }
            is KbotEvent.ConfirmationResolved ->
                local.update { if (it.pending?.id == event.requestId) it.copy(pending = null) else it }
            is KbotEvent.StateChanged -> local.update {
                var next = it
                if (!event.to.isActive) next = next.copy(streaming = "")
                if (event.to != SessionState.AWAITING_CONFIRMATION) next = next.copy(pending = null)
                next
            }
            is KbotEvent.ToolStarted ->
                local.update { it.copy(toolSummaries = it.toolSummaries + (event.toolUseId to event.summary)) }
            is KbotEvent.ToolFinished ->
                local.update { it.copy(toolSummaries = it.toolSummaries + (event.toolUseId to event.summary)) }
            else -> Unit
        }
    }

    private val sessionFlow = sessions.observe(sessionId)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val botFlow = sessionFlow.map { it?.botId }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else bots.observe(id) }

    private val itemsFlow = combine(messages.observe(sessionId), local.map { it.toolSummaries }.distinctUntilChanged()) { stored, summaries ->
        buildChatItems(stored, summaries) to stored.isEmpty()
    }

    val state: StateFlow<ChatUiState> = combine(sessionFlow, botFlow, itemsFlow, local) { session, bot, (items, empty), l ->
        ChatUiState(
            loading = false,
            session = session,
            bot = bot,
            items = items,
            greeting = if (empty) bot?.greeting?.takeIf { it.isNotBlank() } else null,
            streamingText = l.streaming,
            pendingConfirmation = l.pending,
            draftImages = l.draftImages,
            notice = l.notice,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    fun onInputChange(text: String) {
        input = text
    }

    /** 发送输入框里的文字和待发图片。 */
    fun send() {
        val text = input.trim()
        val images = local.value.draftImages
        if (text.isEmpty() && images.isEmpty()) return
        viewModelScope.launch {
            if (deliver(UserTurn(text, images))) {
                input = ""
                local.update { it.copy(draftImages = emptyList()) }
            }
        }
    }

    /** 失败或停下之后，让它接着干：再发一句「继续」。 */
    fun continueRun() {
        viewModelScope.launch { deliver(UserTurn(CONTINUE_TEXT)) }
    }

    private suspend fun deliver(turn: UserTurn): Boolean {
        val ok = try {
            runtime.send(sessionId, turn)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            setNotice(ChatNotice.SEND_FAILED)
            return false
        }
        if (!ok) setNotice(ChatNotice.ALREADY_RUNNING)
        return ok
    }

    fun stop() = runtime.stop(sessionId)

    fun resolveConfirmation(approved: Boolean) {
        val request = local.value.pending ?: return
        local.update { it.copy(pending = null) }
        runtime.resolveConfirmation(request.id, if (approved) ConfirmationDecision.APPROVED else ConfirmationDecision.DENIED)
    }

    /** 切换主屏 / 虚拟屏。运行中不允许切（界面上也禁用）。 */
    fun setDisplayMode(mode: DisplayMode) {
        viewModelScope.launch {
            val current = sessions.get(sessionId) ?: return@launch
            if (current.state.isActive || current.displayMode == mode) return@launch
            sessions.update(current.copy(displayMode = mode))
        }
    }

    /** 选好的图片（已经缩放编码）加进待发区，最多 [MAX_DRAFT_IMAGES] 张；[failed] 是读不出来的张数。 */
    fun addImages(images: List<ContentBlock.Image>, failed: Int = 0) {
        local.update {
            val room = MAX_DRAFT_IMAGES - it.draftImages.size
            val overflow = images.size > room
            it.copy(
                draftImages = it.draftImages + images.take(room.coerceAtLeast(0)),
                notice = when {
                    overflow -> ChatNotice.IMAGE_LIMIT
                    failed > 0 -> ChatNotice.IMAGE_FAILED
                    else -> it.notice
                },
            )
        }
    }

    fun removeImage(index: Int) {
        local.update { it.copy(draftImages = it.draftImages.filterIndexed { i, _ -> i != index }) }
    }

    fun dismissNotice() = local.update { it.copy(notice = null) }

    private fun setNotice(notice: ChatNotice) = local.update { it.copy(notice = notice) }

    companion object {
        const val MAX_DRAFT_IMAGES = 4
        const val CONTINUE_TEXT = "继续"
    }
}
