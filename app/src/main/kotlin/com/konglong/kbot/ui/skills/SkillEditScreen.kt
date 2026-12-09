@file:OptIn(ExperimentalMaterial3Api::class)

package com.konglong.kbot.ui.skills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.chat.markdown.MarkdownText
import com.konglong.kbot.ui.components.ConfirmDialog
import kotlinx.coroutines.launch

/** 新建或编辑技能；内置技能只读，可以复制一份再改。[skillId] 为 null 表示新建。 */
@Composable
fun SkillEditScreen(container: AppContainer, nav: Navigator, skillId: String?) {
    val scope = rememberCoroutineScope()
    val editor = remember(skillId) { SkillEditorState(container.data.skills, skillId) }
    var tab by remember { mutableIntStateOf(0) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var bodyError by remember { mutableStateOf<String?>(null) }
    var showDelete by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val nameBlankText = stringResource(R.string.skill_edit_name_blank)
    val bodyBlankText = stringResource(R.string.skill_edit_body_blank)

    LaunchedEffect(editor) { editor.load() }
    BackHandler(enabled = editor.dirty && !busy) { showDiscard = true }

    fun back() {
        if (editor.dirty) showDiscard = true else nav.pop()
    }

    fun save() {
        if (busy) return
        busy = true
        scope.launch {
            when (val r = editor.save()) {
                is SaveOutcome.Saved -> nav.pop()
                is SaveOutcome.NameTaken -> { nameError = r.message; busy = false }
                SaveOutcome.NameBlank -> { nameError = nameBlankText; busy = false }
                SaveOutcome.BodyBlank -> { bodyError = bodyBlankText; busy = false }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                editor.readOnly -> R.string.skill_edit_title_view
                                editor.isNew -> R.string.skill_edit_title_new
                                else -> R.string.skill_edit_title_edit
                            },
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
                actions = {
                    if (!editor.readOnly) {
                        TextButton(onClick = ::save, enabled = editor.loaded && !editor.notFound && !busy) { Text(stringResource(R.string.common_save)) }
                    }
                },
            )
        },
    ) { padding ->
        when {
            !editor.loaded -> Unit
            editor.notFound -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.skill_edit_not_found))
            }
            else -> Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (editor.readOnly) {
                    Text(stringResource(R.string.skill_edit_builtin_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(
                    value = editor.name,
                    onValueChange = { editor.changeName(it); nameError = null },
                    label = { Text(stringResource(R.string.skill_edit_name)) },
                    isError = nameError != null,
                    supportingText = nameError?.let { { Text(it) } },
                    readOnly = editor.readOnly,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editor.description,
                    onValueChange = editor::changeDescription,
                    label = { Text(stringResource(R.string.skill_edit_description)) },
                    placeholder = { Text(stringResource(R.string.skill_edit_description_hint)) },
                    readOnly = editor.readOnly,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )

                // 内置技能只读，直接看渲染好的正文；自己的技能在「编辑」和「预览」之间切。
                val showPreview = editor.readOnly || tab == 1
                if (!editor.readOnly) {
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.skill_edit_tab_write)) })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.skill_edit_tab_preview)) })
                    }
                }
                if (showPreview) {
                    if (editor.instructions.isBlank()) {
                        Text(stringResource(R.string.skill_edit_preview_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        MarkdownText(editor.instructions, Modifier.fillMaxWidth())
                    }
                } else {
                    OutlinedTextField(
                        value = editor.instructions,
                        onValueChange = { editor.changeInstructions(it); bodyError = null },
                        label = { Text(stringResource(R.string.skill_edit_instructions)) },
                        placeholder = { Text(stringResource(R.string.skill_edit_instructions_hint)) },
                        isError = bodyError != null,
                        supportingText = bodyError?.let { { Text(it) } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                    )
                }

                if (editor.readOnly) {
                    OutlinedButton(
                        onClick = {
                            scope.launch { editor.duplicate()?.let { nav.replaceTop(Route.SkillEdit(it)) } }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.skill_edit_duplicate)) }
                } else if (!editor.isNew) {
                    TextButton(onClick = { showDelete = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text(stringResource(R.string.skill_edit_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (showDelete) {
        ConfirmDialog(
            title = stringResource(R.string.skill_edit_delete_title),
            text = stringResource(R.string.skill_edit_delete_text, editor.name),
            confirmLabel = stringResource(R.string.common_delete),
            destructive = true,
            onConfirm = {
                showDelete = false
                scope.launch { editor.delete(); nav.pop() }
            },
            onDismiss = { showDelete = false },
        )
    }
    if (showDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.skill_edit_discard_title),
            text = stringResource(R.string.skill_edit_discard_text),
            confirmLabel = stringResource(R.string.skill_edit_discard),
            destructive = true,
            onConfirm = { showDiscard = false; nav.pop() },
            onDismiss = { showDiscard = false },
        )
    }
}
