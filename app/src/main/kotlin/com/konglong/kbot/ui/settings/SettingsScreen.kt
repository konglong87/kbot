package com.konglong.kbot.ui.settings

import com.konglong.kbot.settings.PrefsModelSettings
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AutoAwesome
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Phonelink
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.model.ModelPresets
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.chat.viewModelFactoryOf

/** W5 实现。签名不要改。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, nav: Navigator) {
    val vm: SettingsViewModel = viewModel(
        factory = viewModelFactoryOf { SettingsViewModel(container.modelSettings, container.secrets, container.connectivityChecker) },
    )
    val providers by vm.providers.collectAsStateWithLifecycle()
    val fallbacks by vm.fallbacks.collectAsStateWithLifecycle()
    val connectivity by vm.connectivity.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val savedToast = stringResource(R.string.settings_saved_toast)
    val keyDroppedToast = stringResource(R.string.settings_key_dropped_toast)
    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle(R.string.settings_section_models)
            providers.forEach { ui ->
                ProviderCard(ui, onSave = { baseUrl, model, key ->
                    val keyDropped = key.isBlank() && ui.settings.hasApiKey &&
                        PrefsModelSettings.hostOf(ui.settings.baseUrl) != PrefsModelSettings.hostOf(baseUrl) &&
                        !(ui.settings.kind == com.konglong.kbot.core.model.ProviderKind.OPENAI_COMPATIBLE && ui.settings.baseUrl.isNullOrBlank())
                    vm.save(ui.settings.kind, baseUrl, model, key)
                    Toast.makeText(context, if (keyDropped) keyDroppedToast else savedToast, Toast.LENGTH_LONG).show()
                }, onClearKey = { vm.clearKey(ui.settings.kind) },
                    connectivity = connectivity[ui.settings.kind] ?: ConnectivityUi(),
                    onCheck = { vm.checkConnectivity(ui.settings.kind) })
            }
            FallbackModelsSection(fallbacks, onAdd = vm::addFallback, onRemove = vm::removeFallback)
            Text(
                stringResource(R.string.settings_fake_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionTitle(R.string.settings_section_phone)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                EntryRow(Icons.Filled.Phonelink, R.string.settings_pairing_title, R.string.settings_pairing_desc) { nav.push(Route.Pairing) }
                EntryRow(Icons.Filled.Security, R.string.settings_device_title, R.string.settings_device_desc) { nav.push(Route.DeviceSetup) }
                EntryRow(Icons.Filled.AutoAwesome, R.string.settings_skills_title, R.string.settings_skills_desc) { nav.push(Route.Skills) }
                EntryRow(Icons.Filled.Alarm, R.string.settings_automations_title, R.string.settings_automations_desc) { nav.push(Route.Automations) }
                EntryRow(Icons.Filled.Computer, R.string.settings_remote_title, R.string.settings_remote_desc) { nav.push(Route.Remote) }
            }

            SectionTitle(R.string.settings_section_about)
            Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.settings_about_name), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.settings_about_version, versionName), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.settings_about_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(res: Int) {
    Text(stringResource(res), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun EntryRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, desc: Int, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(desc)) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
    )
}

@Composable
private fun ProviderCard(ui: ProviderUi, onSave: (baseUrl: String, model: String, key: String) -> Unit, onClearKey: () -> Unit,
    connectivity: ConnectivityUi, onCheck: () -> Unit) {
    val s = ui.settings
    val isOpenAi = s.kind == ProviderKind.OPENAI_COMPATIBLE
    // 以仓库里保存的值为起点；保存后值变了就重置输入。
    var baseUrl by remember(s.baseUrl) { mutableStateOf(s.baseUrl.orEmpty()) }
    var model by remember(s.defaultModel) { mutableStateOf(s.defaultModel) }
    var newKey by remember(s.hasApiKey) { mutableStateOf("") }
    var replacing by remember(s.hasApiKey) { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<FormError?>(null) }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (isOpenAi) R.string.settings_openai_title else R.string.settings_anthropic_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (isOpenAi) {
                Text(
                    stringResource(R.string.settings_openai_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = {
                    val preset = ModelPresets.GPT_56_SOL
                    baseUrl = preset.baseUrl
                    model = preset.model
                    error = null
                }) {
                    Text(stringResource(R.string.settings_gpt56_sol_preset))
                }
                Text(
                    stringResource(R.string.settings_gpt56_sol_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = {
                    val preset = ModelPresets.OPENROUTER_FREE
                    baseUrl = preset.baseUrl
                    model = preset.model
                    error = null
                }) {
                    Text(stringResource(R.string.settings_openrouter_free_preset))
                }
                Text(
                    stringResource(R.string.settings_openrouter_free_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (s.hasApiKey && !replacing) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ui.keyTail?.let { stringResource(R.string.settings_key_saved_tail, it) } ?: stringResource(R.string.settings_key_saved),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    TextButton(onClick = { replacing = true }) { Text(stringResource(R.string.settings_key_replace)) }
                    TextButton(onClick = onClearKey) { Text(stringResource(R.string.settings_key_clear)) }
                }
            } else {
                OutlinedTextField(
                    value = newKey,
                    onValueChange = { newKey = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_api_key)) },
                    singleLine = true,
                    visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error == FormError.KEY_REQUIRED,
                    trailingIcon = {
                        IconButton(onClick = { revealed = !revealed }) {
                            Icon(
                                if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                stringResource(if (revealed) R.string.settings_api_key_hide else R.string.settings_api_key_show),
                            )
                        }
                    },
                )
                if (s.hasApiKey) {
                    TextButton(onClick = { replacing = false; newKey = "" }) { Text(stringResource(R.string.settings_key_replace_cancel)) }
                }
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(if (isOpenAi) R.string.settings_base_url else R.string.settings_base_url_optional)) },
                placeholder = { Text(stringResource(R.string.settings_base_url_placeholder)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = error == FormError.BASE_URL_REQUIRED || error == FormError.BASE_URL_INVALID,
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.settings_model)) },
                singleLine = true,
                isError = error == FormError.MODEL_REQUIRED,
            )

            error?.let {
                Text(
                    stringResource(
                        when (it) {
                            FormError.KEY_REQUIRED -> R.string.settings_error_key_required
                            FormError.BASE_URL_REQUIRED -> R.string.settings_error_base_url_required
                            FormError.BASE_URL_INVALID -> R.string.settings_error_base_url_invalid
                            FormError.MODEL_REQUIRED -> R.string.settings_error_model_required
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            OutlinedButton(onClick = onCheck, enabled = !connectivity.checking && s.hasApiKey) {
                Text(stringResource(if (connectivity.checking) R.string.settings_testing else R.string.settings_test_connection))
            }
            connectivity.result?.let { result ->
                Text(
                    when (result) {
                        is com.konglong.kbot.core.model.ConnectivityResult.Success -> stringResource(R.string.settings_connection_ok, result.elapsedMs)
                        is com.konglong.kbot.core.model.ConnectivityResult.Failure -> stringResource(R.string.settings_connection_failed, result.message, result.elapsedMs)
                    },
                    color = if (result is com.konglong.kbot.core.model.ConnectivityResult.Success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(
                onClick = {
                    val problem = validateProviderForm(s.kind, baseUrl, model, s.hasApiKey && !replacing, newKey)
                    error = problem
                    if (problem == null) onSave(baseUrl, model, newKey)
                },
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.settings_save)) }
        }
    }
}
