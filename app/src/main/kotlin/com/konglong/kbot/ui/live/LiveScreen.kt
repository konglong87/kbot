@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.konglong.kbot.ui.live

import android.app.Activity
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.live.*
import com.konglong.kbot.core.screen.Bounds
import com.konglong.kbot.live.LiveInteraction
import com.konglong.kbot.live.VoiceMode
import com.konglong.kbot.live.TAG
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.voice.rememberMicPermission
import com.konglong.kbot.voice.VoiceModule
import kotlinx.coroutines.launch

/** 内存练习场没有 ScreenController、模型或工具权限，不放宽 KBot 的自操作限制。 */
private class PracticeTarget : LiveTarget {
    var enabled by mutableStateOf(false)
        private set
    override suspend fun locate() = SwitchAnchor(Bounds(0, 0, 1, 1), "practice", enabled)
    override suspend fun change(anchor: SwitchAnchor, beforeDispatch: () -> Unit): Boolean {
        if (anchor != locate()) return false
        beforeDispatch()
        enabled = !enabled
        return true
    }
}

@Composable
fun LiveScreen(container: AppContainer, nav: Navigator) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val practice = remember { PracticeTarget() }
    val voice = remember { VoiceModule(context) }
    val available = remember { voice.onDeviceAvailable() }
    var mode by remember { mutableStateOf(if (available) VoiceMode.LOCAL else VoiceMode.SYSTEM) }
    val turn = remember {
        LiveInteraction(scope, practice, voice, SystemClock::elapsedRealtime, mode) { Log.d(TAG, it) }
    }
    val state by turn.state.collectAsStateWithLifecycle()
    val message by turn.message.collectAsStateWithLifecycle(state.reply)
    val listening by turn.capturing.collectAsStateWithLifecycle(false)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, turn) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) turn.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); turn.close() }
    }
    val mic = rememberMicPermission { }
    var cloud by remember { mutableStateOf(false) }
    val activeCall by container.live.cloudPhase.collectAsStateWithLifecycle()
    if (cloud || activeCall != null) CloudCall(container, mic) { cloud = false }
    val colors = MaterialTheme.colorScheme
    Scaffold(topBar = {
        TopAppBar(title = { Text("KBot Live") }, navigationIcon = {
            IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }, actions = {
            TextButton(enabled = !state.busy && !listening, onClick = {
                turn.pause()
                cloud = true
            }) { Text("云端通话") }
        })
    }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("先在这里试试", style = MaterialTheme.typography.headlineSmall)
            Text("不用密钥或读屏权限。练习只改变下方示例，不改手机设置。", color = colors.onSurfaceVariant)
            PracticeCard(practice.enabled, state.mark != null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.GraphicEq, null, tint = colors.primary)
                Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { turn.send(LiveIntent.Guide) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text("指给我") }
                Button(onClick = { turn.send(LiveIntent.Set(!practice.enabled, true)) }, enabled = !state.busy && state.enabled != null,
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text(if (practice.enabled) "帮我关" else "帮我开") }
                OutlinedButton(onClick = { turn.send(LiveIntent.Stop) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text("停止") }
            }
            CommandInput(turn, listening, if (mic.granted) turn::toggleMic else mic.request)
            SpeechOptions(available, mode, !listening && !state.busy) { turn.selectMode(it); mode = it }
            HorizontalDivider()
            SettingsEntry(container, nav, mic.granted, mic.request, mic.openSettings, turn, mode)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PracticeCard(enabled: Boolean, marked: Boolean) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.primary
    Surface(shape = RoundedCornerShape(22.dp), color = if (enabled) Color(0xFF252926) else colors.surfaceContainerHigh) {
        val content = if (enabled) Color.White else colors.onSurface
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Default.DarkMode, null, tint = content)
            Column(Modifier.weight(1f)) {
                Text("深色主题", color = content, style = MaterialTheme.typography.titleMedium)
                Text(if (enabled) "示例 · 已开启" else "示例 · 已关闭", color = content.copy(alpha = .7f), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = null, modifier = Modifier.drawBehind {
                if (!marked) return@drawBehind
                val pad = 7.dp.toPx()
                val top = Offset(-pad, -pad)
                val extent = androidx.compose.ui.geometry.Size(size.width + 2 * pad, size.height + 2 * pad)
                drawOval(ink.copy(alpha = .12f), top, extent)
                drawOval(ink, top, extent, style = Stroke(2.5.dp.toPx()))
                val tip = Offset(-pad * 1.7f, center.y)
                val thickness = 2.dp.toPx()
                drawLine(ink, tip - Offset(pad * 3, 0f), tip, thickness)
                drawLine(ink, tip - Offset(pad, pad), tip, thickness)
                drawLine(ink, tip - Offset(pad, -pad), tip, thickness)
            })
        }
    }
}

@Composable
private fun CommandInput(turn: LiveInteraction, listening: Boolean, listen: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun submit() {
        if (input.isBlank()) return
        turn.send(TurnRouter.route(input))
        input = ""
        focus.clearFocus()
    }
    OutlinedTextField(
        value = input, onValueChange = { input = it.take(100) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        placeholder = { Text("深色主题在哪？") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }),
        leadingIcon = { IconButton(onClick = listen) {
            Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, if (listening) "取消录音" else "说一句", tint = MaterialTheme.colorScheme.primary)
        } },
        trailingIcon = { IconButton(enabled = input.isNotBlank(), onClick = ::submit) { Icon(Icons.AutoMirrored.Filled.Send, "发送指令") } },
    )
}

@Composable
private fun SettingsEntry(container: AppContainer, nav: Navigator, granted: Boolean, request: () -> Unit, permissions: () -> Unit, practice: LiveInteraction, mode: VoiceMode) {
    val activity = LocalContext.current as Activity
    val scope = rememberCoroutineScope()
    val connected by container.device.accessibilityEnabled.collectAsStateWithLifecycle()
    val notice by container.live.notice.collectAsStateWithLifecycle()
    var useMic by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Text("在系统设置里用", style = MaterialTheme.typography.titleLarge)
    Text("点「指给我」后，胶囊会在本机跟随深色主题开关 30 秒。可随时停止，不截屏。离开设置、锁屏或 5 分钟后退出。", color = colors.onSurfaceVariant)
    if (connected) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("胶囊提供语音按钮", Modifier.weight(1f))
            Switch(checked = useMic, onCheckedChange = { useMic = it; if (it && !granted) request() })
        }
        if (useMic && !granted) TextButton(onClick = permissions) { Text("允许录音，或关闭语音后仅用按钮") }
    }
    Button(modifier = Modifier.fillMaxWidth(), enabled = !starting && (!connected || !useMic || granted), onClick = {
        if (!connected) nav.push(Route.DeviceSetup) else scope.launch {
            starting = true
            practice.pause()
            try { container.live.open(activity, useMic, mode) } finally { starting = false }
        }
    }) { Text(if (!connected) "设置无障碍权限" else if (starting) "正在开启…" else "打开显示设置并启动 Live") }
    notice?.let { Text(it, color = colors.error) }
}

@Composable
private fun SpeechOptions(available: Boolean, mode: VoiceMode, enabled: Boolean, select: (VoiceMode) -> Unit) {
    val note = when {
        !available -> "本机未提供端侧识别。点麦克风听一句，系统识别和朗读可能联网。"
        mode == VoiceMode.SYSTEM -> "点麦克风听一句，系统识别和朗读服务可能联网。"
        mode == VoiceMode.HEADSET -> "有线耳机朗读时会额外听一句，开口可停播。改开关需再点麦克风。系统朗读可能联网。"
        else -> "语音在手机上识别，失败不转云端。系统朗读可能联网。"
    }
    if (available) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = mode != VoiceMode.SYSTEM, enabled = enabled,
                onClick = { select(if (mode == VoiceMode.SYSTEM) VoiceMode.LOCAL else VoiceMode.SYSTEM) },
                label = { Text("仅本机识别") })
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                FilterChip(selected = mode == VoiceMode.HEADSET, enabled = enabled && mode != VoiceMode.SYSTEM,
                    onClick = { select(if (mode == VoiceMode.HEADSET) VoiceMode.LOCAL else VoiceMode.HEADSET) },
                    label = { Text("耳机插话") })
            }
        }
    }
    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
