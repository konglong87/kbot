@file:OptIn(ExperimentalMaterial3Api::class)

package com.konglong.kbot.ui.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route

/** 技能列表：内置的排前面，点进去查看或编辑，右下角新建。 */
@Composable
fun SkillListScreen(container: AppContainer, nav: Navigator) {
    val flow = remember(container) { container.data.skills.observeAll() }
    val skills by flow.collectAsStateWithLifecycle(initialValue = emptyList())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.skills_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.push(Route.SkillEdit(null)) }) {
                Icon(Icons.Filled.Add, stringResource(R.string.skills_new))
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.skills_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            items(skills, key = { it.id }) { skill ->
                SkillRow(skill, onClick = { nav.push(Route.SkillEdit(skill.id)) })
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun SkillRow(skill: Skill, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(skill.name) },
        supportingContent = {
            Text(
                skill.description.ifBlank { stringResource(R.string.skills_no_description) },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = if (skill.builtin) {
            { BuiltinTag() }
        } else null,
    )
}

@Composable
internal fun BuiltinTag() {
    Text(
        stringResource(R.string.skills_builtin_tag),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}
