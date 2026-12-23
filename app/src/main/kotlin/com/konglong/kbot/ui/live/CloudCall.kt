package com.konglong.kbot.ui.live

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.core.realtime.CallPhase
import com.konglong.kbot.core.realtime.QwenCall
import com.konglong.kbot.live.CloudRoute
import com.konglong.kbot.ui.voice.MicPermission

private val secure = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun CloudCall(container: AppContainer, mic: MicPermission, dismiss: () -> Unit) {
    val host = container.live
    val phase by host.cloudPhase.collectAsStateWithLifecycle()
    val problem by host.cloudProblem.collectAsStateWithLifecycle()
    var route by remember { mutableStateOf(CloudRoute.DIRECT) }
    var share by remember { mutableStateOf(false) }
    var entering by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var notifications by remember { mutableStateOf(canNotify(context)) }
    // 挂断入口在通知里，拨号前先要通知权限；拒绝了也能打，只是要回到这里挂断
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = canNotify(context)
        entering = true
    }
    when {
        phase != null -> AlertDialog(
            properties = secure, onDismissRequest = {}, title = { Text(host.activeRoute.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when (phase) {
                        CallPhase.LISTENING -> "通话中 · 可以说话"
                        CallPhase.HEARING -> "正在听你说"
                        CallPhase.THINKING -> "等待回答或工具执行"
                        CallPhase.REPLYING -> "正在回答 · 可插话"
                        else -> "正在连接…"
                    })
                    Text(if (host.sharing) "屏幕共享和手机工具已开启" else "仅语音 · 未共享屏幕")
                    Text(if (notifications) "切到后台仍会继续。可从通知中退出 Live。" else NO_NOTIFICATION)
                }
            },
            confirmButton = { Button(onClick = { host.endCloudCall(); dismiss() }) { Text("挂断") } },
        )
        entering -> CredentialDialog(route, host.routes.origin, problem, { entering = false }) { workspace, key ->
            host.startCloudCall(route, workspace, key, share)
        }
        else -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("千问实时通话") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("接通后，语音会持续发送给阿里云百炼，可能产生费用。切到后台不会自动挂断。")
                    HorizontalDivider()
                    Text("连接方式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    CloudRoute.entries.forEach { option ->
                        val enabled = host.routes.provider(option) != null
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = route == option, enabled = enabled, role = Role.RadioButton, onClick = { route = option },
                        ), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(route == option, onClick = null, enabled = enabled)
                            Spacer(Modifier.width(12.dp))
                            Text(option.label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                        }
                    }
                    if (host.routes.origin.isEmpty()) Text("自动取密钥和 WebRTC 需要配置自托管网关。", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("共享屏幕并允许手机操作", Modifier.weight(1f))
                        Switch(share, { share = it })
                    }
                    Text(if (share) "将 UI 摘要和限频画面发给模型。敏感信息过滤可能遗漏；发送、支付、删除等会在当前页面弹出卡片请你确认。挂断即停止。"
                        else "仅发送语音，不读屏、不操作手机。", style = MaterialTheme.typography.bodySmall)
                    if (!notifications) Text(NO_NOTIFICATION, style = MaterialTheme.typography.bodySmall)
                    if (!mic.granted) TextButton(onClick = mic.openSettings) { Text("去系统设置授权麦克风") }
                }
            },
            confirmButton = { Button(onClick = {
                when {
                    !mic.granted -> mic.request()
                    !notifications && Build.VERSION.SDK_INT >= 33 -> askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else -> entering = true
                }
            }) {
                Text(if (mic.granted) "填写凭证" else "授权麦克风")
            } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
        )
    }
}

private const val NO_NOTIFICATION = "没有打开通知权限：切到后台后通话仍会继续，要回到这里才能挂断。"

private fun canNotify(context: Context) = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

@Composable
private fun CredentialDialog(route: CloudRoute, origin: String, problem: String?, back: () -> Unit, dial: (String, String) -> Unit) {
    var workspace by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val manual = route == CloudRoute.DIRECT
    AlertDialog(properties = secure, onDismissRequest = back, title = { Text(route.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (manual) "仅接受后端签发的 st- 临时密钥。" else "访问码将发送到 $origin。请先确认这是你的网关。")
                Text("请勿输入长期 API Key。本次凭证不会保存。")
                OutlinedTextField(workspace, { workspace = it }, singleLine = true, label = { Text("北京业务空间 ID") })
                OutlinedTextField(key, { key = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(), label = { Text(if (manual) "临时 API Key" else "网关访问码 kb-") })
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(enabled = QwenCall.validWorkspace(workspace.trim()) && route.valid(key.trim()), onClick = {
            val secret = key.trim()
            key = ""
            dial(workspace.trim(), secret)
        }) { Text("开始云端通话") } },
        dismissButton = { TextButton(onClick = back) { Text("返回") } },
    )
}
