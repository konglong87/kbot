package com.konglong.kbot.ui.live

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.konglong.kbot.core.realtime.*
import com.konglong.kbot.live.TAG
import com.konglong.kbot.realtime.AndroidDuplexAudio
import com.konglong.kbot.ui.voice.MicPermission
import kotlinx.coroutines.*

@Composable
internal fun CloudCall(mic: MicPermission, dismiss: () -> Unit) {
    var workspace by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf<CallPhase?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var call by remember { mutableStateOf<Job?>(null) }
    fun hangUp() {
        call?.cancel()
        key = ""
        dismiss()
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && call != null) hangUp()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); call?.cancel() }
    }
    fun start() {
        if (call != null || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val id = workspace.trim()
        val token = key.trim()
        problem = null
        phase = CallPhase.CONNECTING
        key = ""
        call = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val trace: (String) -> Unit = { Log.d(TAG, it) }
                    val session = DuplexCall(QwenCall(id, token), { AndroidDuplexAudio.open(this, trace) }, trace)
                    session.run { phase = it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val issue = (e as? CallFailure)?.issue ?: CallIssue.AUDIO
                Log.w(TAG, "call=failed issue=$issue")
                problem = when (issue) {
                    CallIssue.AUTH, CallIssue.PROTOCOL -> "请检查北京业务空间、密钥和实时模型权限。"
                    CallIssue.TIMEOUT, CallIssue.NETWORK -> "连接中断，请检查网络和业务空间后重试。"
                    CallIssue.OVERLOAD -> "音频积压，通话已结束。请检查网络后重试。"
                    CallIssue.AUDIO -> "音频设备不可用，请检查麦克风权限和设备占用。"
                }
            } finally {
                phase = null
                call = null
            }
        }
    }
    val valid = QwenCall.validWorkspace(workspace.trim()) && key.isNotBlank() && key.trim().all { it.code in 33..126 }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = ::hangUp,
        title = { Text("千问实时通话") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("接通后持续向阿里云百炼发送麦克风声音，可能产生费用。仅语音，不读屏、不操作手机。离开页面自动挂断。")
                if (phase == null) {
                    OutlinedTextField(workspace, { workspace = it }, singleLine = true,
                        label = { Text("北京业务空间 ID") }, isError = workspace.isNotBlank() && !QwenCall.validWorkspace(workspace.trim()))
                    OutlinedTextField(key, { key = it }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(), label = { Text("百炼 API Key（仅本次）") })
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!mic.granted) TextButton(onClick = mic.openSettings) { Text("在系统设置中授权") }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when (phase) {
                        CallPhase.LISTENING -> "通话中 · 可以说话"
                        CallPhase.HEARING -> "正在听你说"
                        CallPhase.THINKING -> "等待回答"
                        CallPhase.REPLYING -> "正在接收回答 · 可插话"
                        else -> "连接中 · 尚未开麦"
                    })
                }
            }
        },
        confirmButton = {
            if (phase != null) Button(onClick = ::hangUp) { Text("挂断") }
            else if (!mic.granted) Button(onClick = mic.request) { Text("允许麦克风") }
            else Button(onClick = ::start, enabled = valid) { Text("开始云端通话") }
        },
        dismissButton = { if (phase == null) TextButton(onClick = ::hangUp) { Text("取消") } },
    )
}
