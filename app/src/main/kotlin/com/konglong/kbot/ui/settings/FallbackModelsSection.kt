package com.konglong.kbot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.konglong.kbot.R
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.settings.ModelRoute

/** 设置页的「备用模型」：主模型出错时按顺序自动换用。 */
@Composable
fun FallbackModelsSection(
    routes: List<ModelRoute>,
    onAdd: (ProviderKind, String) -> Unit,
    onRemove: (Int) -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(ProviderKind.OPENAI_COMPATIBLE) }
    var model by rememberSaveable { mutableStateOf("") }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.settings_fallback_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.settings_fallback_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (routes.isEmpty()) {
                Text(stringResource(R.string.settings_fallback_empty), style = MaterialTheme.typography.bodyMedium)
            }
            routes.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.settings_fallback_item, i + 1, stringResource(kindLabel(r.kind)), r.model ?: stringResource(R.string.settings_fallback_default_model)),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    IconButton(onClick = { onRemove(i) }) {
                        Icon(Icons.Filled.Close, stringResource(R.string.settings_fallback_remove))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ProviderKind.OPENAI_COMPATIBLE, ProviderKind.ANTHROPIC, ProviderKind.OPENAI).forEach { k ->
                    FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(kindLabel(k))) })
                }
            }
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text(stringResource(R.string.settings_fallback_model)) },
                placeholder = { Text("deepseek-flash") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = { onAdd(kind, model); model = "" },
                enabled = model.isNotBlank(),
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.settings_fallback_add)) }
        }
    }
}

private fun kindLabel(kind: ProviderKind): Int = when (kind) {
    ProviderKind.ANTHROPIC -> R.string.settings_fallback_kind_claude
    ProviderKind.OPENAI -> R.string.settings_fallback_kind_openai_own
    ProviderKind.OPENAI_COMPATIBLE -> R.string.settings_fallback_kind_openai
    ProviderKind.FAKE -> R.string.settings_fallback_kind_fake
}
