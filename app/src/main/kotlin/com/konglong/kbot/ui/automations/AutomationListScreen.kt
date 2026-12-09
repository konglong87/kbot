@file:OptIn(ExperimentalMaterial3Api::class)

package com.konglong.kbot.ui.automations

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.automation.AutomationPermissions
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.automation.TriggerClock
import com.konglong.kbot.core.automation.TriggerText
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.components.BotAvatar
import com.konglong.kbot.ui.components.ConfirmDialog
import java.time.ZoneId

/** 定时任务列表：每条一张卡，写明谁来做、什么时候做、下次几点，右边一个开关。 */
@Composable
fun AutomationListScreen(container: AppContainer, nav: Navigator) {
    val vm: AutomationListViewModel = viewModel(factory = viewModelFactory { initializer { AutomationListViewModel(container) } })
    val rows by vm.rows.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var toDelete by remember { mutableStateOf<AutomationRow?>(null) }
    val permissions = rememberPermissions(container)

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(context.getString(it)) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.automations_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.push(Route.AutomationEdit(null)) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.automations_new)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val list = rows
        val zone = remember { ZoneId.systemDefault() }
        val now = System.currentTimeMillis()
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val perms = permissions.value
            val enabled = list.orEmpty().filter { it.automation.enabled }.map { it.automation.trigger }
            if (!perms.postNotifications) item("perm-notify") {
                PermissionBanner(R.string.automations_perm_notify_title, R.string.automations_perm_notify_desc) {
                    permissions.requestPostNotifications()
                }
            }
            if (!perms.exactAlarm && enabled.any { TriggerClock.isTimeBased(it) }) item("perm-exact") {
                PermissionBanner(R.string.automations_perm_exact_title, R.string.automations_perm_exact_desc) {
                    container.automation.exactAlarmSettingsIntent()?.let(context::startActivity)
                }
            }
            if (!perms.notificationListener && enabled.any { it is Trigger.OnNotification }) item("perm-listener") {
                PermissionBanner(R.string.automations_perm_listener_title, R.string.automations_perm_listener_desc) {
                    context.startActivity(container.automation.notificationListenerSettingsIntent())
                }
            }
            when {
                list == null -> Unit
                list.isEmpty() -> item("empty") {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.automations_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                else -> items(list, key = { it.automation.id }) { row ->
                    AutomationCard(
                        row = row,
                        triggerText = TriggerText.describe(row.automation.trigger, now, zone, container.automation::appLabel),
                        nowMillis = now,
                        zone = zone,
                        onClick = { nav.push(Route.AutomationEdit(row.automation.id)) },
                        onToggle = { vm.setEnabled(row.automation, it) },
                        onRunNow = { vm.runNow(row.automation) },
                        onDelete = { toDelete = row },
                    )
                }
            }
        }
    }

    toDelete?.let { row ->
        ConfirmDialog(
            title = stringResource(R.string.automations_delete_title),
            text = stringResource(R.string.automations_delete_text, row.automation.title),
            confirmLabel = stringResource(R.string.common_delete),
            destructive = true,
            onConfirm = { vm.delete(row.automation); toDelete = null },
            onDismiss = { toDelete = null },
        )
    }
}

@Composable
private fun AutomationCard(
    row: AutomationRow,
    triggerText: String,
    nowMillis: Long,
    zone: ZoneId,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onDelete: () -> Unit,
) {
    val a = row.automation
    var menu by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            row.bot?.let { BotAvatar(it.avatar, 40.dp) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(a.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (row.bot?.name ?: stringResource(R.string.automations_bot_gone)) + " · " + triggerText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val status = when {
                    !a.enabled -> stringResource(R.string.automations_disabled)
                    a.nextRunAtMillis != null -> stringResource(R.string.automations_next_run, TriggerText.dateTime(a.nextRunAtMillis!!, nowMillis, zone))
                    else -> stringResource(R.string.automations_waiting)
                }
                Text(status, style = MaterialTheme.typography.labelMedium, color = if (a.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                a.lastRunAtMillis?.let {
                    Text(
                        stringResource(R.string.automations_last_run, TriggerText.dateTime(it, nowMillis, zone)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            Switch(checked = a.enabled, onCheckedChange = onToggle)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.automations_menu_run_now)) }, onClick = { menu = false; onRunNow() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.automations_menu_edit)) }, onClick = { menu = false; onClick() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.automations_menu_delete)) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun PermissionBanner(title: Int, desc: Int, onGo: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Text(stringResource(desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Button(onClick = onGo) { Text(stringResource(R.string.automations_perm_go)) }
        }
    }
}

/** 权限状态，每次回到页面都重新读（用户去系统设置里改完回来就能看到变化）。 */
internal class PermissionState(
    private val state: androidx.compose.runtime.MutableState<AutomationPermissions>,
    val requestPostNotifications: () -> Unit,
) {
    val value: AutomationPermissions get() = state.value
}

@Composable
internal fun rememberPermissions(container: AppContainer): PermissionState {
    val context = LocalContext.current
    val state = remember { mutableStateOf(container.automation.permissions()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) state.value = container.automation.permissions() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { state.value = container.automation.permissions() }
    return remember {
        PermissionState(state) {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(container.automation.notificationSettingsIntent())
        }
    }
}
