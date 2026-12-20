package com.konglong.kbot.ui.live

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.realtime.CallPhase
import com.konglong.kbot.core.realtime.QwenCall
import com.konglong.kbot.ui.voice.MicPermission
import kotlinx.coroutines.launch

@Composable
internal fun CloudCall(container: AppContainer, mic: MicPermission, dismiss: () -> Unit) {
    var workspace by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var shareScreen by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val phase by container.live.cloudPhase.collectAsStateWithLifecycle()
    val problem by container.live.cloudProblem.collectAsStateWithLifecycle()
    val confirmation by container.live.cloudConfirmation.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val valid = QwenCall.validWorkspace(workspace.trim()) && QwenCall.validTemporaryToken(key.trim())
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (phase == null) dismiss() },
        title = { Text("千问实时通话") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("语音会持续发送给阿里云百炼，可能产生费用。默认仅语音，不开放手机操作。")
                Text("开启屏幕共享后，UI 摘要和受限 JPEG 关键帧会发送给模型，同时开放手机读屏/操作工具；已知敏感线索、个人号码或可编辑页面会跳过画面，但过滤并非完备。发送、支付、删除等操作逐次确认。挂断会停止共享和工具。")
                Text("仅接受后端签发的 st- 临时 API Key；本 App 不保存长期密钥，也不内置签发服务。")
                if (phase == null) {
                    OutlinedTextField(workspace, { workspace = it }, singleLine = true,
                        label = { Text("北京业务空间 ID") }, isError = workspace.isNotBlank() && !QwenCall.validWorkspace(workspace.trim()))
                    OutlinedTextField(key, { key = it }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation(), label = { Text("百炼临时 API Key（仅本次）") })
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("共享当前屏幕（UI + 关键帧）", Modifier.weight(1f))
                        Switch(shareScreen, { shareScreen = it })
                    }
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!mic.granted) TextButton(onClick = mic.openSettings) { Text("在系统设置中授权麦克风") }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when (phase) {
                        CallPhase.LISTENING -> if (shareScreen) "通话中 · 语音与已授权屏幕上下文已连接" else "通话中 · 可以说话"
                        CallPhase.HEARING -> "正在听你说"
                        CallPhase.THINKING -> "等待回答或工具执行"
                        CallPhase.REPLYING -> "正在回答 · 可插话"
                        else -> "连接中 · 尚未开麦"
                    })
                    Text("返回其他应用不会自动挂断。可从常驻通知结束通话。")
                }
                if (starting) Text("正在启动安全的前台麦克风服务…")
            }
        },
        confirmButton = {
            if (phase != null) Button(onClick = { container.live.endCloudCall(); dismiss() }) { Text("挂断") }
            else Button(enabled = valid && mic.granted && !starting, onClick = {
                val id = workspace.trim()
                val secret = key.trim()
                key = ""
                starting = true
                scope.launch {
                    try {
                        container.live.startCloudCall(id, secret, shareScreen)
                    } finally { starting = false }
                }
            }) { Text(if (mic.granted) "开始云端通话" else "需要麦克风权限") }
        },
        dismissButton = { if (phase == null) TextButton(onClick = dismiss) { Text("取消") } },
    )
    confirmation?.let { request ->
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = { container.live.resolveCloudConfirmation(request.id, false) },
            title = { Text("确认手机操作") },
            text = { Text(request.summary) },
            confirmButton = { Button(onClick = { container.live.resolveCloudConfirmation(request.id, true) }) { Text("确认一次") } },
            dismissButton = { TextButton(onClick = { container.live.resolveCloudConfirmation(request.id, false) }) { Text("拒绝") } },
        )
    }
}
