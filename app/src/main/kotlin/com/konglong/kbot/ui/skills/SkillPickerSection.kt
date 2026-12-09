package com.konglong.kbot.ui.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R

/** 角色卡里「技能」一栏：勾选挂在这个 bot 上的技能。 */
@Composable
fun SkillPickerSection(container: AppContainer, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val flow = remember(container) { container.data.skills.observeAll() }
    val skills by flow.collectAsStateWithLifecycle(initialValue = emptyList())

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.skill_picker_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (skills.isEmpty()) {
            Text(stringResource(R.string.skill_picker_empty), style = MaterialTheme.typography.bodyMedium)
        }
        skills.forEach { skill ->
            val checked = skill.id in selected
            val toggle = { onChange(if (checked) selected - skill.id else selected + skill.id) }
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = { toggle() })
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(skill.name, style = MaterialTheme.typography.titleSmall)
                        if (skill.builtin) BuiltinTag()
                    }
                    if (skill.description.isNotBlank()) {
                        Text(skill.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
