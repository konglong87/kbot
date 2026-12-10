package com.konglong.kbot.shell.ui

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.konglong.kbot.core.shell.ShellState
import com.konglong.kbot.shell.R
import com.konglong.kbot.shell.ShellModule
import com.konglong.kbot.shell.adb.AdbEndpoint
import com.konglong.kbot.shell.pairing.PairingCoordinator
import com.konglong.kbot.shell.restore.AutoRestoreStatus
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** 无线调试配对流程页面。签名不要改。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(module: ShellModule, onBack: () -> Unit) {
    val state by module.shell.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.shell_pairing_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.shell_back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(module, state)
            if (state !is ShellState.NotPaired) AutoRestoreCard(module)
            if (state !is ShellState.Ready) PairingSteps(module)
        }
    }
}

@Composable
private fun StatusCard(module: ShellModule, state: ShellState) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                when (state) {
                    ShellState.NotPaired -> stringResource(R.string.shell_state_not_paired)
                    ShellState.Ready -> stringResource(R.string.shell_state_ready)
                    is ShellState.Connecting -> stringResource(R.string.shell_state_connecting, state.note)
                    is ShellState.Error -> stringResource(R.string.shell_state_error, state.message)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.shell_why), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state is ShellState.Connecting || state is ShellState.Error) {
                    OutlinedButton(onClick = { module.controller.reconnectNow() }) { Text(stringResource(R.string.shell_action_retry)) }
                }
                if (state !is ShellState.NotPaired) {
                    OutlinedButton(onClick = { module.controller.unpair() }) {
                        Text(stringResource(if (state is ShellState.Ready) R.string.shell_action_forget else R.string.shell_action_repair))
                    }
                }
            }
        }
    }
}

/** 「无线调试被系统关掉后自动打开」：当前状态 + 开关。 */
@Composable
private fun AutoRestoreCard(module: ShellModule) {
    val restorer = module.autoRestore
    val enabled by restorer.settings.enabled.collectAsState()
    val status by restorer.status.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.shell_restore_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { restorer.setEnabled(it) })
            }
            Text(
                when (val st = status) {
                    AutoRestoreStatus.Off -> stringResource(R.string.shell_restore_status_off)
                    AutoRestoreStatus.NeedsShell -> stringResource(R.string.shell_restore_status_needs_shell)
                    AutoRestoreStatus.Watching -> stringResource(R.string.shell_restore_status_watching)
                    AutoRestoreStatus.WaitingWifi -> stringResource(R.string.shell_restore_status_waiting_wifi)
                    AutoRestoreStatus.Restoring -> stringResource(R.string.shell_restore_status_restoring)
                    is AutoRestoreStatus.Restored -> stringResource(
                        R.string.shell_restore_status_restored,
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(st.atMillis)),
                    )
                    AutoRestoreStatus.Limited -> stringResource(R.string.shell_restore_status_limited)
                    is AutoRestoreStatus.Failed -> stringResource(R.string.shell_restore_status_failed, st.reason)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (status is AutoRestoreStatus.Failed || status == AutoRestoreStatus.Limited) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.shell_restore_desc), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PairingSteps(module: ShellModule) {
    val ctx = LocalContext.current
    val coordinator = module.pairing
    val scope = rememberCoroutineScope()
    val phase by coordinator.phase.collectAsState()
    val endpoint by coordinator.endpoint.collectAsState()
    val discovering by coordinator.discovering.collectAsState()
    var code by remember { mutableStateOf("") }
    var manualOpen by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf(false) }
    var notifyDenied by remember { mutableStateOf(false) }

    // 进入页面就开始找配对窗口，离开页面才停（切到系统设置时页面还在，通知继续有效）
    DisposableEffect(Unit) {
        coordinator.startDiscovery(notify = coordinator.canNotify())
        onDispose { coordinator.stopDiscovery() }
    }

    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifyDenied = !granted
        coordinator.startDiscovery(notify = granted)
    }

    Step(R.string.shell_step1_title, R.string.shell_step1_body) {
        OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
            Text(stringResource(R.string.shell_step1_button))
        }
    }
    Step(R.string.shell_step2_title, R.string.shell_step2_body) {
        OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
            Text(stringResource(R.string.shell_step2_button))
        }
    }
    Step(R.string.shell_step3_title, R.string.shell_step3_body) {
        Text(
            when {
                endpoint != null -> stringResource(R.string.shell_discovery_found, endpoint!!.port)
                discovering -> stringResource(R.string.shell_discovery_searching)
                else -> stringResource(R.string.shell_discovery_off)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (!coordinator.canNotify()) {
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 33) notifyLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }) { Text(stringResource(R.string.shell_step3_notify_button)) }
        }
        if (notifyDenied) Text(stringResource(R.string.shell_step3_notify_denied), style = MaterialTheme.typography.bodySmall)

        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(6); coordinator.resetPhase() },
            label = { Text(stringResource(R.string.shell_code_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { manualOpen = !manualOpen }) { Text(stringResource(R.string.shell_manual_toggle)) }
        if (manualOpen) {
            OutlinedTextField(
                value = manual,
                onValueChange = { manual = it.trim(); manualError = false },
                label = { Text(stringResource(R.string.shell_manual_hint)) },
                isError = manualError,
                supportingText = if (manualError) ({ Text(stringResource(R.string.shell_err_bad_address)) }) else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = phase !is PairingCoordinator.Phase.Working,
                onClick = {
                    var target: AdbEndpoint? = null
                    if (manualOpen && manual.isNotEmpty()) {
                        target = parseAddress(manual)
                        if (target == null) { manualError = true; return@Button }
                    }
                    scope.launch { coordinator.submit(code, target) }
                },
            ) { Text(stringResource(R.string.shell_pair_button)) }
            when (val p = phase) {
                PairingCoordinator.Phase.Working -> {
                    CircularProgressIndicator(Modifier.padding(4.dp))
                    Text(stringResource(R.string.shell_pairing_busy))
                }
                PairingCoordinator.Phase.Success -> Text(stringResource(R.string.shell_pair_ok), color = MaterialTheme.colorScheme.primary)
                is PairingCoordinator.Phase.Failed -> Text(p.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f, fill = false))
                PairingCoordinator.Phase.Idle -> Unit
            }
        }
    }
}

@Composable
private fun Step(title: Int, body: Int, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

private fun parseAddress(s: String): AdbEndpoint? {
    val i = s.lastIndexOf(':')
    if (i <= 0) return null
    val port = s.substring(i + 1).toIntOrNull() ?: return null
    if (port !in 1..65535) return null
    return AdbEndpoint("manual", s.substring(0, i), port)
}
