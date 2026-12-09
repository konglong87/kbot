package com.konglong.kbot.ui.chat

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.voice.hasMicPermission
import com.konglong.kbot.voice.ListenState
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** W5 实现。签名不要改。 */
@Composable
fun ChatScreen(container: AppContainer, nav: Navigator, sessionId: String) {
    // 以 sessionId 为 key，ViewModel 挂在 Activity 上：离开页面后仍在收事件，回来时还能看到待确认的请求。
    val vm: ChatViewModel = viewModel(
        key = "chat-$sessionId",
        factory = viewModelFactoryOf {
            ChatViewModel(sessionId, container.data.sessions, container.data.messages, container.data.bots, container.events, container.sessionRuntime)
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ChatViewModel.MAX_DRAFT_IMAGES)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val encoded = withContext(Dispatchers.Default) { uris.map { encodePickedImage(resolver, it) } }
            vm.addImages(encoded.filterNotNull(), failed = encoded.count { it == null })
        }
    }

    // 麦克风：按一下说一句，识别出的文字追加进输入框，由用户看过再发送
    val voice = container.voice
    val context = LocalContext.current
    var micJob by remember { mutableStateOf<Job?>(null) }
    val listenState by voice.listenState.collectAsStateWithLifecycle()
    var micListening by remember { mutableStateOf(false) }
    fun startListening() {
        if (!voice.recognitionAvailable()) { vm.showNotice(ChatNotice.VOICE_UNAVAILABLE); return }
        micJob = scope.launch {
            micListening = true
            try {
                val heard = voice.listenOnce()
                if (heard.isNullOrBlank()) vm.showNotice(ChatNotice.VOICE_FAILED)
                else vm.onInputChange(if (vm.input.isBlank()) heard else vm.input.trimEnd() + " " + heard)
            } finally {
                micListening = false
            }
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else vm.showNotice(ChatNotice.VOICE_DENIED)
    }

    ChatContent(
        state = state,
        input = vm.input,
        actions = ChatActions(
            micListening = micListening,
            micPartial = (listenState as? ListenState.Partial)?.text.orEmpty(),
            onMic = {
                when {
                    micListening -> micJob?.cancel()
                    hasMicPermission(context) -> startListening()
                    else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onOpenVoice = { nav.push(Route.Voice(sessionId)) },
            onBack = { nav.pop() },
            onInputChange = vm::onInputChange,
            onSend = vm::send,
            onStop = vm::stop,
            onContinue = vm::continueRun,
            onApprove = { vm.resolveConfirmation(true) },
            onDeny = { vm.resolveConfirmation(false) },
            onSetMode = vm::setDisplayMode,
            onPickImages = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onRemoveImage = vm::removeImage,
            onDismissNotice = vm::dismissNotice,
        ),
    )
}

class ChatActions(
    val onBack: () -> Unit = {},
    val onInputChange: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onContinue: () -> Unit = {},
    val onApprove: () -> Unit = {},
    val onDeny: () -> Unit = {},
    val onSetMode: (DisplayMode) -> Unit = {},
    val onPickImages: () -> Unit = {},
    val onRemoveImage: (Int) -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val micListening: Boolean = false,
    val micPartial: String = "",
    val onMic: () -> Unit = {},
    val onOpenVoice: () -> Unit = {},
)

/** 无状态的聊天页内容，方便预览和测试。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatContent(state: ChatUiState, input: String, actions: ChatActions) {
    val snackbar = remember { SnackbarHostState() }
    val noticeText = state.notice?.let { notice ->
        stringResource(
            when (notice) {
                ChatNotice.ALREADY_RUNNING -> R.string.chat_notice_already_running
                ChatNotice.SEND_FAILED -> R.string.chat_notice_send_failed
                ChatNotice.IMAGE_FAILED -> R.string.chat_notice_image_failed
                ChatNotice.IMAGE_LIMIT -> R.string.chat_notice_image_limit
                ChatNotice.VOICE_UNAVAILABLE -> R.string.voice_err_unavailable
                ChatNotice.VOICE_DENIED -> R.string.voice_err_permission
                ChatNotice.VOICE_FAILED -> R.string.voice_notice_not_heard
            },
        )
    }
    LaunchedEffect(state.notice) {
        if (noticeText != null) {
            snackbar.showSnackbar(noticeText)
            actions.onDismissNotice()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { ChatTitle(state) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) }
                },
                actions = {
                    if (state.isActive) {
                        IconButton(onClick = actions.onStop) {
                            Icon(Icons.Filled.Stop, stringResource(R.string.chat_stop), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    IconButton(onClick = actions.onOpenVoice, enabled = state.session != null) {
                        Icon(Icons.Filled.RecordVoiceOver, stringResource(R.string.voice_enter))
                    }
                    DisplayModeMenu(state.session, enabled = !state.isActive, onSelect = actions.onSetMode)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!state.loading && state.session == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.chat_session_missing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                MessageList(state, Modifier.weight(1f))
                BottomPanel(state, input, actions)
            }
        }
    }
}

// ---------- 顶栏 ----------

@Composable
private fun ChatTitle(state: ChatUiState) {
    val name = state.bot?.name ?: state.session?.title ?: stringResource(R.string.chat_unknown_bot)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ChatAvatar(state.bot?.avatar, name)
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            state.session?.let { StatusLabel(it.state) }
        }
    }
}

@Composable
private fun StatusLabel(state: SessionState) {
    val (res, color) = when (state) {
        SessionState.IDLE -> R.string.chat_state_idle to MaterialTheme.colorScheme.outline
        SessionState.RUNNING -> R.string.chat_state_running to MaterialTheme.colorScheme.primary
        SessionState.AWAITING_CONFIRMATION -> R.string.chat_state_awaiting to Color(0xFFE65100)
        SessionState.COMPLETED -> R.string.chat_state_completed to Color(0xFF2E7D32)
        SessionState.FAILED -> R.string.chat_state_failed to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(stringResource(res), style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun DisplayModeMenu(session: Session?, enabled: Boolean, onSelect: (DisplayMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val mode = session?.displayMode ?: DisplayMode.MAIN
    Box {
        IconButton(onClick = { open = true }, enabled = enabled && session != null) {
            Icon(
                if (mode == DisplayMode.MAIN) Icons.Filled.Smartphone else Icons.Filled.Layers,
                stringResource(R.string.chat_display_menu),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DisplayMode.entries.forEach { m ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(if (m == DisplayMode.MAIN) R.string.chat_display_main else R.string.chat_display_virtual),
                            color = if (m == mode) MaterialTheme.colorScheme.primary else Color.Unspecified,
                        )
                    },
                    onClick = { open = false; onSelect(m) },
                )
            }
        }
    }
}

// ---------- 消息列表 ----------

@Composable
private fun MessageList(state: ChatUiState, modifier: Modifier) {
    val listState = rememberLazyListState()
    // 列表末尾额外的几行：流式文字、思考提示
    val showStreaming = state.streamingText.isNotEmpty()
    val showThinking = state.isActive && !showStreaming && state.pendingConfirmation == null && !state.confirmationLost
    val count = state.items.size + (if (state.greeting != null) 1 else 0) + (if (showStreaming) 1 else 0) + (if (showThinking) 1 else 0)

    ScrollToBottomOnChange(listState, count, state.streamingText.length, state.loading)

    LazyColumn(
        modifier.fillMaxWidth(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        state.greeting?.let { greeting -> item(key = "greeting") { AssistantBubble(greeting) } }
        itemsIndexed(state.items, key = { _, item -> item.key }) { index, item ->
            when (item) {
                is ChatItem.User -> UserBubble(item)
                is ChatItem.Assistant -> AssistantBubble(item.text)
                is ChatItem.ToolGroup -> ToolGroupCard(item, live = state.isActive && index == state.items.lastIndex)
            }
        }
        if (showStreaming) item(key = "streaming") { AssistantBubble(state.streamingText) }
        if (showThinking) item(key = "thinking") { ThinkingRow() }
    }
}

/** 有新内容时滚到底；但用户正往上翻看历史时不打扰。 */
@Composable
private fun ScrollToBottomOnChange(listState: LazyListState, count: Int, streamingLength: Int, loading: Boolean) {
    var firstDone by remember { mutableStateOf(false) }
    LaunchedEffect(count, streamingLength, loading) {
        // 消息还没从库里读出来时别急着算「首次已滚动」，否则读出来后会停在顶部
        if (count == 0 || loading) return@LaunchedEffect
        // 等列表把新条目排好版再判断，否则拿到的是旧的布局信息
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it >= count }
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        val nearBottom = lastVisible >= listState.layoutInfo.totalItemsCount - 2
        if (!firstDone || nearBottom) {
            listState.scrollToItem(count - 1)
            firstDone = true
        }
    }
}

// ---------- 底部：确认、错误、输入 ----------

@Composable
private fun BottomPanel(state: ChatUiState, input: String, actions: ChatActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.pendingConfirmation?.let {
            Box(Modifier.padding(horizontal = 12.dp)) { ConfirmationCard(it, actions.onApprove, actions.onDeny) }
        }
        if (state.confirmationLost) LostConfirmationBar(actions.onStop)
        if (state.showStopped) StoppedBar(state, actions.onContinue)
        InputBar(state, input, actions)
    }
}

@Composable
private fun LostConfirmationBar(onStop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.chat_confirm_lost), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onStop) { Text(stringResource(R.string.chat_stop)) }
        }
    }
}

@Composable
private fun StoppedBar(state: ChatUiState, onContinue: () -> Unit) {
    val failed = state.session?.state == SessionState.FAILED
    Surface(
        color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.lastError ?: stringResource(if (failed) R.string.chat_failed_default else R.string.chat_stopped_default),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onContinue) { Text(stringResource(R.string.chat_continue)) }
        }
    }
}

@Composable
private fun InputBar(state: ChatUiState, input: String, actions: ChatActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        if (state.draftImages.isNotEmpty()) {
            LazyRow(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(state.draftImages) { index, image -> DraftThumbnail(image, onRemove = { actions.onRemoveImage(index) }) }
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            IconButton(
                onClick = actions.onPickImages,
                enabled = state.draftImages.size < ChatViewModel.MAX_DRAFT_IMAGES,
            ) { Icon(Icons.Filled.AddPhotoAlternate, stringResource(R.string.chat_add_image)) }
            OutlinedTextField(
                value = input,
                onValueChange = actions.onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        when {
                            actions.micListening -> actions.micPartial.ifEmpty { stringResource(R.string.voice_phase_listening) }
                            state.isActive -> stringResource(R.string.chat_input_hint_running)
                            else -> stringResource(R.string.chat_input_hint)
                        },
                    )
                },
                maxLines = 5,
                shape = RoundedCornerShape(22.dp),
            )
            IconButton(
                onClick = actions.onMic,
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = if (actions.micListening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Icon(
                    if (actions.micListening) Icons.Filled.Stop else Icons.Filled.Mic,
                    stringResource(if (actions.micListening) R.string.voice_mic_stop else R.string.voice_mic),
                )
            }
            val canSend = !state.isActive && (input.isNotBlank() || state.draftImages.isNotEmpty())
            IconButton(
                onClick = actions.onSend,
                enabled = canSend,
                colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send)) }
        }
    }
}

@Composable
private fun DraftThumbnail(image: ContentBlock.Image, onRemove: () -> Unit) {
    Box(Modifier.size(64.dp)) {
        Base64Image(image, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)), maxEdge = 256, contentScale = ContentScale.Crop)
        Box(
            Modifier.align(Alignment.TopEnd).padding(2.dp).size(20.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(onClick = onRemove, Modifier.size(20.dp)) {
                Icon(Icons.Filled.Close, stringResource(R.string.chat_remove_image), Modifier.size(14.dp), tint = Color.White)
            }
        }
    }
}

// ---------- 预览 ----------

private val previewBot = com.konglong.kbot.core.bot.BotConfig(
    id = "b", name = "小助", avatar = Avatar.Emoji("🤖", 0xFF90CAF9), persona = "", greeting = "你好，我是小助，想让我帮你做点什么？",
    createdAtMillis = 0, updatedAtMillis = 0,
)

private fun previewSession(state: SessionState, error: String? = null) = Session(
    id = "s", botId = "b", title = "整理相册", state = state, lastError = error, createdAtMillis = 0, updatedAtMillis = 0,
)

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun PreviewEmpty() {
    MaterialTheme { ChatContent(ChatUiState(loading = false, session = previewSession(SessionState.IDLE), bot = previewBot, greeting = previewBot.greeting), "", ChatActions()) }
}

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun PreviewConversation() {
    val step = { id: String, ok: Boolean ->
        ToolStep(id, "tap", "点击「设置」", JsonObject(emptyMap()), ToolOutcome(!ok, if (ok) "已点击" else "找不到该元素", emptyList()))
    }
    val state = ChatUiState(
        loading = false,
        session = previewSession(SessionState.AWAITING_CONFIRMATION),
        bot = previewBot,
        items = listOf(
            ChatItem.User("1", "帮我把微信里最新一条消息回复「收到」", emptyList()),
            ChatItem.Assistant("2", "好的，我先**打开微信**看看：\n\n- 找到最新对话\n- 输入 `收到`\n\n| 步骤 | 状态 |\n|---|---|\n| 打开 | 完成 |"),
            ChatItem.ToolGroup("3", listOf(step("a", true), step("b", false))),
        ),
        streamingText = "正在准备发送…",
        pendingConfirmation = ConfirmationRequest("r", "s", SensitiveKind.SEND_MESSAGE, "要在微信里给张三发送：收到"),
    )
    MaterialTheme { ChatContent(state, "", ChatActions()) }
}

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun PreviewFailed() {
    val state = ChatUiState(
        loading = false,
        session = previewSession(SessionState.FAILED, "已达到单次运行的步数上限"),
        bot = previewBot,
        items = listOf(ChatItem.User("1", "整理一下相册", emptyList())),
    )
    MaterialTheme { ChatContent(state, "继续整理", ChatActions()) }
}
