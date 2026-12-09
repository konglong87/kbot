package com.konglong.kbot.device.bubble

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.konglong.kbot.device.DeviceModule
import com.konglong.kbot.device.R

/** 常驻悬浮球的开关卡片，权限页和任务看板都放它。 */
@Composable
fun BubbleToggleCard(module: DeviceModule, modifier: Modifier = Modifier) {
    val enabled by module.bubbleEnabled.collectAsState()
    val a11yOn by module.accessibilityEnabled.collectAsState()
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.bubble_toggle_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = module::setBubbleEnabled)
            }
            Text(stringResource(R.string.bubble_toggle_body), style = MaterialTheme.typography.bodyMedium)
            if (enabled && !a11yOn) {
                Text(
                    stringResource(R.string.bubble_toggle_need_a11y),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
