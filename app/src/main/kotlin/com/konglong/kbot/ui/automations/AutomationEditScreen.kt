@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.konglong.kbot.ui.automations

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.automation.InstalledApp
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.ui.components.BotAvatar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 新建 / 编辑一个定时任务。[automationId] 为空是新建，[botId] 可以预选 bot。 */
@Composable
fun AutomationEditScreen(container: AppContainer, nav: Navigator, automationId: String?, botId: String?) {
    val vm: AutomationEditViewModel = viewModel(
        key = "automation-edit-${automationId ?: "new"}-${botId ?: ""}",
        factory = viewModelFactory { initializer { AutomationEditViewModel(container, automationId, botId) } },
    )
    val form by vm.form.collectAsStateWithLifecycle()
    val bots by vm.bots.collectAsStateWithLifecycle()
    val sessions by vm.sessionsOfBot.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val notFound by vm.notFound.collectAsStateWithLifecycle()
    val permissions = rememberPermissions(container)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (automationId == null) R.string.automation_edit_title_new else R.string.automation_edit_title_edit)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
            )
        },
    ) { padding ->
        val f = form
        when {
            notFound -> Text(stringResource(R.string.automation_edit_not_found), Modifier.padding(padding).padding(24.dp))
            f == null -> Unit
            else -> Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Section(R.string.automation_edit_bot) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        bots.forEach { bot ->
                            FilterChip(
                                selected = f.botId == bot.id,
                                onClick = { vm.edit { it.copy(botId = bot.id, watchSessionId = if (it.botId == bot.id) it.watchSessionId else null) } },
                                label = { Text(bot.name) },
                                leadingIcon = { BotAvatar(bot.avatar, 20.dp) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = f.title,
                    onValueChange = { v -> vm.edit { it.copy(title = v) } },
                    label = { Text(stringResource(R.string.automation_edit_title_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = f.prompt,
                    onValueChange = { v -> vm.edit { it.copy(prompt = v) } },
                    label = { Text(stringResource(R.string.automation_edit_prompt_label)) },
                    placeholder = { Text(stringResource(R.string.automation_edit_prompt_hint)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )

                Section(R.string.automation_edit_when) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TriggerKind.entries.forEach { k ->
                            FilterChip(selected = f.kind == k, onClick = { vm.edit { it.copy(kind = k) } }, label = { Text(stringResource(k.labelRes())) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TriggerFields(f, vm, container, sessions, permissions)
                }

                Section(R.string.automation_edit_screen) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        val modes = listOf(DisplayMode.VIRTUAL to R.string.automation_edit_screen_virtual, DisplayMode.MAIN to R.string.automation_edit_screen_main)
                        modes.forEachIndexed { i, (mode, label) ->
                            SegmentedButton(
                                selected = f.displayMode == mode,
                                onClick = { vm.edit { it.copy(displayMode = mode) } },
                                shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                            ) { Text(stringResource(label)) }
                        }
                    }
                    Text(
                        stringResource(if (f.displayMode == DisplayMode.VIRTUAL) R.string.automation_edit_screen_virtual_desc else R.string.automation_edit_screen_main_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.automation_edit_enabled), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = f.enabled, onCheckedChange = { v -> vm.edit { it.copy(enabled = v) } })
                }

                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Button(onClick = { vm.save { nav.pop() } }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.automation_edit_save)) }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun TriggerFields(
    f: AutomationForm,
    vm: AutomationEditViewModel,
    container: AppContainer,
    sessions: List<com.konglong.kbot.core.session.Session>,
    permissions: PermissionState,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var pickApp by remember { mutableStateOf(false) }
    val clock = "%02d:%02d".format(f.hour, f.minute)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (f.kind) {
            TriggerKind.ONCE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }) { Text(f.date.toString()) }
                OutlinedButton(onClick = { pickTime = true }) { Text(clock) }
            }
            TriggerKind.DAILY -> OutlinedButton(onClick = { pickTime = true }) { Text(clock) }
            TriggerKind.WEEKLY -> {
                Text(stringResource(R.string.automation_edit_weekdays), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (1..7).forEach { d ->
                        FilterChip(
                            selected = d in f.weekdays,
                            onClick = { vm.edit { it.copy(weekdays = if (d in it.weekdays) it.weekdays - d else it.weekdays + d) } },
                            label = { Text(stringResource(weekdayRes(d))) },
                        )
                    }
                }
                OutlinedButton(onClick = { pickTime = true }) { Text(clock) }
            }
            TriggerKind.INTERVAL -> {
                OutlinedTextField(
                    value = f.intervalText,
                    onValueChange = { v -> vm.edit { it.copy(intervalText = v.filter(Char::isDigit).take(5)) } },
                    label = { Text(stringResource(R.string.automation_edit_interval_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    INTERVAL_PRESETS.forEach { m ->
                        FilterChip(
                            selected = f.intervalText == m.toString(),
                            onClick = { vm.edit { it.copy(intervalText = m.toString()) } },
                            label = { Text(if (m % 60 == 0) "${m / 60} 小时" else "$m 分钟") },
                        )
                    }
                }
                Text(stringResource(R.string.automation_edit_interval_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TriggerKind.NOTIFICATION -> {
                Text(stringResource(R.string.automation_edit_notify_app), style = MaterialTheme.typography.labelLarge)
                OutlinedButton(onClick = { pickApp = true }) {
                    Text(
                        f.notifyPackage.takeIf { it.isNotBlank() }?.let(container.automation::appLabel)
                            ?: stringResource(R.string.automation_edit_notify_any),
                    )
                }
                OutlinedTextField(
                    value = f.keyword,
                    onValueChange = { v -> vm.edit { it.copy(keyword = v) } },
                    label = { Text(stringResource(R.string.automation_edit_keyword_label)) },
                    supportingText = { Text(stringResource(R.string.automation_edit_keyword_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!permissions.value.notificationListener) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.automations_perm_listener_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                            Button(onClick = { context.startActivity(container.automation.notificationListenerSettingsIntent()) }) {
                                Text(stringResource(R.string.automations_perm_go))
                            }
                        }
                    }
                }
            }
            TriggerKind.SESSION_FINISHED -> {
                Text(stringResource(R.string.automation_edit_watch), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = f.watchSessionId == null,
                        onClick = { vm.edit { it.copy(watchSessionId = null) } },
                        label = { Text(stringResource(R.string.automation_edit_watch_any)) },
                    )
                    sessions.forEach { s ->
                        FilterChip(
                            selected = f.watchSessionId == s.id,
                            onClick = { vm.edit { it.copy(watchSessionId = s.id) } },
                            label = { Text(s.title.take(16)) },
                        )
                    }
                }
                Text(stringResource(R.string.automation_edit_watch_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (pickDate) {
        val today = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = f.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms -> vm.edit { it.copy(date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) } }
                    pickDate = false
                }) { Text(stringResource(R.string.common_confirm)) }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text(stringResource(R.string.common_cancel)) } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(f.hour, f.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = { vm.edit { it.copy(hour = state.hour, minute = state.minute) }; pickTime = false }) {
                    Text(stringResource(R.string.common_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.common_cancel)) } },
            text = { TimePicker(state) },
        )
    }
    if (pickApp) {
        AppPickerDialog(
            apps = remember { container.automation.launcherApps() },
            onPick = { pkg -> vm.edit { it.copy(notifyPackage = pkg) }; pickApp = false },
            onDismiss = { pickApp = false },
        )
    }
}

@Composable
private fun AppPickerDialog(apps: List<InstalledApp>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = apps.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
        title = { Text(stringResource(R.string.automation_edit_pick_app)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.automation_edit_pick_app_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.height(320.dp)) {
                    item("any") {
                        Text(
                            stringResource(R.string.automation_edit_notify_any),
                            Modifier.fillMaxWidth().clickable { onPick("") }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    items(shown, key = { it.packageName }) { app ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(app.packageName) }.padding(vertical = 8.dp)) {
                            Text(app.label, style = MaterialTheme.typography.bodyLarge)
                            Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

private fun TriggerKind.labelRes() = when (this) {
    TriggerKind.ONCE -> R.string.trigger_kind_once
    TriggerKind.DAILY -> R.string.trigger_kind_daily
    TriggerKind.WEEKLY -> R.string.trigger_kind_weekly
    TriggerKind.INTERVAL -> R.string.trigger_kind_interval
    TriggerKind.NOTIFICATION -> R.string.trigger_kind_notification
    TriggerKind.SESSION_FINISHED -> R.string.trigger_kind_session_finished
}

private fun weekdayRes(d: Int) = when (d) {
    1 -> R.string.weekday_1
    2 -> R.string.weekday_2
    3 -> R.string.weekday_3
    4 -> R.string.weekday_4
    5 -> R.string.weekday_5
    6 -> R.string.weekday_6
    else -> R.string.weekday_7
}
