package com.konglong.kbot.ui.remote

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.remote.RemoteClient
import com.konglong.kbot.remote.RemoteState
import com.konglong.kbot.ui.components.ConfirmDialog

/** 电脑端遥控设置页：开关、地址、配对码、已配对的电脑。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteScreen(container: AppContainer, nav: Navigator) {
    val remote = container.remote
    val state by remote.state.collectAsStateWithLifecycle()
    val clients by remote.clients.collectAsStateWithLifecycle()
    var revoking by remember { mutableStateOf<RemoteClient?>(null) }

    // 有新电脑配对成功就在手机上提示一下
    val context = LocalContext.current
    val knownIds = remember { mutableSetOf<String>().apply { clients.forEach { add(it.id) } } }
    LaunchedEffect(clients) {
        clients.filter { knownIds.add(it.id) }.forEach {
            Toast.makeText(context, context.getString(R.string.remote_just_paired, it.name), Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.remote_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.remote_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TrustWarning()
            SwitchCard(state, onToggle = { on -> if (on) remote.startServing() else remote.stopServing() })
            (state as? RemoteState.Serving)?.let { serving ->
                AddressCard(serving.url)
                CodeCard(serving.pairingCode, serving.connectedClients, serving.pairingPaused, onRefresh = remote::refreshPairingCode)
            }
            PairedSection(clients, onRevoke = { revoking = it })
        }
    }

    revoking?.let { c ->
        ConfirmDialog(
            title = stringResource(R.string.remote_revoke_title),
            text = stringResource(R.string.remote_revoke_body, c.name),
            confirmLabel = stringResource(R.string.remote_revoke_confirm),
            destructive = true,
            onConfirm = { remote.revoke(c.id); revoking = null },
            onDismiss = { revoking = null },
        )
    }
}

@Composable
private fun TrustWarning() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.remote_warning_title), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(stringResource(R.string.remote_warning_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun SwitchCard(state: RemoteState, onToggle: (Boolean) -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.remote_switch), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (state is RemoteState.Serving) R.string.remote_switch_on_desc else R.string.remote_switch_off_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = state is RemoteState.Serving, onCheckedChange = onToggle)
            }
            (state as? RemoteState.Error)?.let {
                Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun AddressCard(url: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copied = stringResource(R.string.remote_copied)
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.remote_address), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(url, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(url))
                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.remote_copy)) }
        }
    }
}

@Composable
private fun CodeCard(code: String, online: Int, paused: Boolean, onRefresh: () -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.remote_code), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    code.chunked(3).joinToString(" "),
                    modifier = Modifier.weight(1f),
                    fontSize = 36.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp,
                )
                TextButton(onClick = onRefresh) { Text(stringResource(R.string.remote_refresh_code)) }
            }
            Text(stringResource(R.string.remote_code_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (paused) Text(stringResource(R.string.remote_paused), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.remote_online, online), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PairedSection(clients: List<RemoteClient>, onRevoke: (RemoteClient) -> Unit) {
    val context = LocalContext.current
    Text(stringResource(R.string.remote_paired_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (clients.isEmpty()) {
        Text(stringResource(R.string.remote_paired_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Card(Modifier.fillMaxWidth()) {
        Column {
            clients.forEach { c ->
                Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.remote_paired_at, DateUtils.getRelativeTimeSpanString(c.pairedAtMillis).toString()) + " · " +
                                (c.lastSeenAtMillis?.let { stringResource(R.string.remote_last_seen, DateUtils.getRelativeTimeSpanString(it).toString()) }
                                    ?: stringResource(R.string.remote_never_seen)) +
                                (c.expiresAtMillis?.let { " · " + stringResource(R.string.remote_expires, DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)) } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onRevoke(c) }) { Text(stringResource(R.string.remote_revoke), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}
