package com.konglong.kbot.ui.voice

import androidx.compose.material3.Surface
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.ui.chat.ChatAvatar
import com.konglong.kbot.ui.chat.ConfirmationCard
import com.konglong.kbot.ui.chat.viewModelFactoryOf
import com.konglong.kbot.voice.TapAction
import com.konglong.kbot.voice.VoicePhase
import kotlinx.coroutines.delay

/** W10 实现。签名不要改。 */
@Composable
fun VoiceScreen(container: AppContainer, nav: Navigator, sessionId: String) {
    val appContext = LocalContext.current.applicationContext
    val vm: VoiceViewModel = viewModel(
        key = "voice-$sessionId",
        factory = viewModelFactoryOf {
            val texts = VoiceTexts(
                confirmPrompt = { appContext.getString(R.string.voice_say_confirm, it) },
                failed = { reason ->
                    if (reason.isNullOrBlank()) appContext.getString(R.string.voice_say_failed_unknown)
                    else appContext.getString(R.string.voice_say_failed, reason)
                },
            )
            VoiceViewModel(
                sessionId, container.voice, container.data.sessions, container.data.bots,
                container.events, container.sessionRuntime, texts, trace = { android.util.Log.d("KBotVoice", it) },
            )
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val mic = rememberMicPermission(vm::setMicPermission)

    // 页面在屏幕上的这段时间才听、才念；进后台只暂停听，回来继续
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.setForeground(true)
                Lifecycle.Event.ON_STOP -> vm.setForeground(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        vm.attach()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            vm.detach()
        }
    }
    // 第一次进来没有权限就直接弹申请
    LaunchedEffect(Unit) { if (!mic.granted) mic.request() }
    KeepScreenOn()

    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(3_000)
            vm.dismissNotice()
        }
    }

    VoiceContent(
        state = state,
        onBack = { nav.pop() },
        onLocal = { vm.selectLocal(!state.localOnly) }, onQuick = vm::toggleQuick, onBarge = vm::toggleBarge,
        onAvatarTap = { if (vm.onAvatarTap() == TapAction.REQUEST_PERMISSION) mic.request() },
        onStop = vm::stop,
        onApprove = { vm.resolveConfirmation(true) },
        onDeny = { vm.resolveConfirmation(false) },
        onRequestPermission = mic.request,
        onOpenSettings = mic.openSettings,
    )
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** 无状态的语音页内容，方便预览和测试。 */
@Composable
fun VoiceContent(
    state: VoiceUiState,
    onBack: () -> Unit,
    onAvatarTap: () -> Unit,
    onStop: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onLocal: () -> Unit = {}, onQuick: () -> Unit = {}, onBarge: () -> Unit = {},
) {
    val name = state.bot?.name ?: state.session?.title ?: stringResource(R.string.chat_unknown_bot)
    // 用 Surface 画底，文字颜色才会跟着深浅色主题走
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.voice_back)) }
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            val idle = !state.active && state.phase != VoicePhase.SPEAKING
            androidx.compose.material3.FilterChip(state.localOnly, onLocal, enabled = idle,
                label = { Text(stringResource(if (state.localOnly) R.string.voice_local else R.string.voice_system)) })
            androidx.compose.material3.FilterChip(state.quick, onQuick, enabled = idle,
                label = { Text(stringResource(if (state.quick) R.string.voice_quick else R.string.voice_agent)) })
            if (state.localOnly) androidx.compose.material3.FilterChip(state.bargeEnabled, onBarge, enabled = idle,
                label = { Text(stringResource(R.string.voice_barge)) })
        }
        if (!state.loading && state.session == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.voice_session_missing), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.padding(top = 24.dp), contentAlignment = Alignment.Center) {
                AvatarHalo(state, name, onAvatarTap)
            }
            StatusText(state)
            Caption(state, Modifier.weight(1f))
        }

        BottomArea(state, onAvatarTap, onStop, onApprove, onDeny, onRequestPermission, onOpenSettings)
    }
    }
}

@Composable
private fun AvatarHalo(state: VoiceUiState, name: String, onTap: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "voice-pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val haloColor = when (state.phase) {
        VoicePhase.LISTENING -> MaterialTheme.colorScheme.primary
        VoicePhase.SPEAKING -> MaterialTheme.colorScheme.tertiary
        VoicePhase.CONFIRMING -> Color(0xFFE65100)
        else -> null
    }
    Box(Modifier.size(210.dp), contentAlignment = Alignment.Center) {
        if (haloColor != null) {
            Box(Modifier.size(170.dp).scale(pulse).clip(CircleShape).background(haloColor.copy(alpha = 0.22f)))
        }
        if (state.phase == VoicePhase.THINKING || state.phase == VoicePhase.WORKING) {
            CircularProgressIndicator(Modifier.size(184.dp), strokeWidth = 3.dp)
        }
        Box(Modifier.clip(CircleShape).clickable(onClick = onTap)) {
            ChatAvatar(state.bot?.avatar, name, size = 150.dp)
        }
    }
}

@Composable
private fun StatusText(state: VoiceUiState) {
    val title = when (state.phase) {
        VoicePhase.LISTENING -> stringResource(R.string.voice_phase_listening)
        VoicePhase.THINKING -> stringResource(R.string.voice_phase_thinking)
        VoicePhase.SPEAKING -> stringResource(R.string.voice_phase_speaking)
        VoicePhase.WORKING -> when {
            state.step != null && state.maxSteps != null -> stringResource(R.string.voice_phase_working_step_max, state.step, state.maxSteps)
            state.step != null -> stringResource(R.string.voice_phase_working_step, state.step)
            else -> stringResource(R.string.voice_phase_working)
        }
        VoicePhase.CONFIRMING -> stringResource(R.string.voice_phase_confirming)
        VoicePhase.PAUSED -> stringResource(R.string.voice_phase_paused)
        VoicePhase.READY -> stringResource(R.string.voice_phase_ready)
        VoicePhase.UNAVAILABLE -> stringResource(R.string.voice_unavailable_title)
        VoicePhase.NEED_PERMISSION -> stringResource(R.string.voice_permission_title)
    }
    val hint = when (state.phase) {
        VoicePhase.LISTENING -> stringResource(R.string.voice_hint_listening)
        VoicePhase.SPEAKING -> stringResource(R.string.voice_hint_speaking)
        VoicePhase.THINKING, VoicePhase.WORKING -> stringResource(R.string.voice_hint_busy)
        VoicePhase.PAUSED -> state.listenError ?: stringResource(R.string.voice_hint_paused)
        VoicePhase.CONFIRMING -> stringResource(R.string.voice_hint_confirming)
        else -> null
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        hint?.let {
            Text(
                it,
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.listenError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        state.stepNote?.takeIf { state.phase == VoicePhase.WORKING || state.phase == VoicePhase.SPEAKING }?.let {
            Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center, maxLines = 2)
        }
        state.notice?.let {
            Text(
                stringResource(when (it) {
                    VoiceNotice.BUSY -> R.string.voice_notice_busy
                    VoiceNotice.SEND_FAILED -> R.string.voice_notice_send_failed
                    VoiceNotice.TTS_FAILED -> R.string.voice_tts_failed
                    VoiceNotice.TRUNCATED -> R.string.voice_truncated
                }),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** 字幕：识别中的半句话、你说的上一句、bot 的回复。 */
@Composable
private fun Caption(state: VoiceUiState, modifier: Modifier) {
    val spoken = state.partial.ifEmpty { state.heard }
    Column(
        modifier.fillMaxWidth().padding(top = 16.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (spoken.isNotEmpty()) {
            Text(
                stringResource(R.string.voice_you_said, spoken),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (state.reply.isNotEmpty()) {
            Text(state.reply, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun BottomArea(
    state: VoiceUiState,
    onAvatarTap: () -> Unit,
    onStop: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            state.phase == VoicePhase.UNAVAILABLE ->
                Text(stringResource(R.string.voice_unavailable_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            state.phase == VoicePhase.NEED_PERMISSION -> {
                Text(stringResource(R.string.voice_permission_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onRequestPermission, Modifier.fillMaxWidth()) { Text(stringResource(R.string.voice_permission_grant)) }
                TextButton(onClick = onOpenSettings, Modifier.fillMaxWidth()) { Text(stringResource(R.string.voice_permission_settings)) }
            }

            state.confirmation != null -> {
                ConfirmationCard(state.confirmation, onApprove, onDeny)
                OutlinedButton(onClick = onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.voice_stop)) }
            }

            state.phase == VoicePhase.CONFIRMING -> {
                // 状态是「等你确认」，但这个页面没见过请求详情
                Text(stringResource(R.string.voice_confirm_lost), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.voice_stop)) }
            }

            else -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                MainButton(state.phase, onAvatarTap)
                if (state.active) {
                    OutlinedButton(onClick = onStop, Modifier.padding(start = 24.dp)) {
                        Icon(Icons.Filled.Stop, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        Text(stringResource(R.string.voice_stop), Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MainButton(phase: VoicePhase, onTap: () -> Unit) {
    val icon = when (phase) {
        VoicePhase.LISTENING -> Icons.Filled.Mic
        VoicePhase.SPEAKING -> Icons.Filled.VolumeOff
        VoicePhase.THINKING, VoicePhase.WORKING -> Icons.Filled.Stop
        else -> Icons.Filled.MicOff
    }
    val listening = phase == VoicePhase.LISTENING
    Box(
        Modifier.size(72.dp).clip(CircleShape)
            .background(if (listening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer)
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null, Modifier.size(32.dp),
            tint = if (listening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}
