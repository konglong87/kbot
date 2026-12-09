@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.konglong.kbot.ui.bots

import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.skills.SkillPickerSection
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.ui.components.BotAvatar
import com.konglong.kbot.ui.components.ConfirmDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 角色卡：新建或编辑一个 bot。[botId] 为 null 表示新建。 */
@Composable
fun BotEditScreen(container: AppContainer, nav: Navigator, botId: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editor = remember(botId) { BotEditorState(container.data.bots, botId) }
    val snackbar = remember { SnackbarHostState() }
    val ideaAppliedText = stringResource(R.string.bot_edit_inspire_applied)
    val undoText = stringResource(R.string.bot_edit_inspire_undo)

    var showDelete by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(editor) { editor.load() }
    DisposableEffect(editor) { onDispose { editor.cleanUp() } }
    BackHandler(enabled = editor.dirty && !busy) { showDiscard = true }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) { AvatarFiles.import(context, uri) }
                if (path != null) editor.setImageAvatar(path)
            }
        }
    }

    fun back() {
        if (editor.dirty) showDiscard = true else nav.pop()
    }

    fun save() {
        if (busy) return
        if (!editor.draft.canSave) {
            nameError = true
            return
        }
        busy = true
        scope.launch {
            editor.save()
            nav.pop()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (editor.isNew) R.string.bot_edit_title_new else R.string.bot_edit_title_edit)) },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
                actions = {
                    TextButton(onClick = ::save, enabled = editor.loaded && !editor.notFound && !busy) { Text(stringResource(R.string.common_save)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            !editor.loaded -> Unit
            editor.notFound -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.bot_edit_not_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> Column(
                Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val draft = editor.draft

                BotAvatar(draft.avatar, 112.dp, Modifier.align(Alignment.CenterHorizontally))
                AvatarEditor(
                    avatar = draft.avatar,
                    onEmoji = { emoji -> editor.update { it.copy(avatar = Avatar.Emoji(emoji, (it.avatar as? Avatar.Emoji)?.backgroundArgb ?: AvatarPresets.colors.first())) } },
                    onColor = { color -> editor.update { it.copy(avatar = Avatar.Emoji((it.avatar as? Avatar.Emoji)?.emoji ?: AvatarPresets.emojis.first(), color)) } },
                    onPickImage = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onUseEmoji = editor::useEmojiAvatar,
                )

                OutlinedButton(
                    onClick = {
                        editor.applyIdea(BotEditorState.randomIdea())
                        nameError = false
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val result = snackbar.showSnackbar(ideaAppliedText, actionLabel = undoText, duration = SnackbarDuration.Short)
                            if (result == SnackbarResult.ActionPerformed) editor.undoIdea()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Casino, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.bot_edit_inspire))
                }

                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { v -> if (v.length <= 24) { editor.update { it.copy(name = v) }; nameError = false } },
                    label = { Text(stringResource(R.string.bot_edit_name)) },
                    isError = nameError,
                    supportingText = if (nameError) ({ Text(stringResource(R.string.bot_edit_name_required)) }) else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.persona,
                    onValueChange = { v -> editor.update { it.copy(persona = v) } },
                    label = { Text(stringResource(R.string.bot_edit_persona)) },
                    placeholder = { Text(stringResource(R.string.bot_edit_persona_hint)) },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.tone,
                    onValueChange = { v -> editor.update { it.copy(tone = v) } },
                    label = { Text(stringResource(R.string.bot_edit_tone)) },
                    placeholder = { Text(stringResource(R.string.bot_edit_tone_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.greeting,
                    onValueChange = { v -> editor.update { it.copy(greeting = v) } },
                    label = { Text(stringResource(R.string.bot_edit_greeting)) },
                    placeholder = { Text(stringResource(R.string.bot_edit_greeting_hint)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )

                SectionTitle(stringResource(R.string.bot_edit_section_model))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderKind.entries.forEach { kind ->
                        FilterChip(
                            selected = draft.provider == kind,
                            onClick = { editor.update { it.copy(provider = kind) } },
                            label = { Text(stringResource(kind.labelRes())) },
                        )
                    }
                }
                OutlinedTextField(
                    value = draft.modelName,
                    onValueChange = { v -> editor.update { it.copy(modelName = v) } },
                    label = { Text(stringResource(R.string.bot_edit_model_name)) },
                    placeholder = { Text(stringResource(R.string.bot_edit_model_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                SectionTitle(stringResource(R.string.bot_edit_section_tools))
                KnownToolGroups.forEach { info ->
                    val enabled = info.id in draft.toolGroups
                    Row(Modifier.fillMaxWidth().clickable { editor.update { it.copy(toolGroups = it.toolGroups.toggle(info.id)) } }, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(info.title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(info.summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = enabled, onCheckedChange = { editor.update { it.copy(toolGroups = it.toolGroups.toggle(info.id)) } })
                    }
                }

                SectionTitle(stringResource(R.string.bot_edit_section_skills))
                SkillPickerSection(
                    container = container,
                    selected = draft.skillIds,
                    onChange = { ids -> editor.update { it.copy(skillIds = ids) } },
                )

                if (!editor.isNew && botId != null) {
                    TextButton(
                        onClick = { nav.push(Route.BotMemory(botId)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.bot_edit_memory_entry)) }
                }

                if (!editor.isNew) {
                    TextButton(
                        onClick = { showDelete = true },
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
                    ) { Text(stringResource(R.string.bot_edit_delete), color = MaterialTheme.colorScheme.error) }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showDelete) {
        ConfirmDialog(
            title = stringResource(R.string.bot_edit_delete_title, editor.draft.name),
            text = stringResource(R.string.bot_edit_delete_body),
            confirmLabel = stringResource(R.string.common_delete),
            destructive = true,
            onConfirm = {
                showDelete = false
                busy = true
                scope.launch {
                    editor.delete()
                    nav.pop()
                }
            },
            onDismiss = { showDelete = false },
        )
    }
    if (showDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.bot_edit_discard_title),
            text = stringResource(R.string.bot_edit_discard_body),
            confirmLabel = stringResource(R.string.bot_edit_discard_confirm),
            destructive = true,
            onConfirm = { showDiscard = false; nav.pop() },
            onDismiss = { showDiscard = false },
        )
    }
}

private fun Set<String>.toggle(id: String): Set<String> = if (id in this) this - id else this + id

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun AvatarEditor(
    avatar: Avatar,
    onEmoji: (String) -> Unit,
    onColor: (Long) -> Unit,
    onPickImage: () -> Unit,
    onUseEmoji: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (avatar is Avatar.Emoji) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AvatarPresets.emojis.forEach { emoji ->
                    val selected = emoji == avatar.emoji
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable { onEmoji(emoji) },
                        contentAlignment = Alignment.Center,
                    ) { Text(emoji, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center) }
                }
            }
            var custom by remember { mutableStateOf("") }
            OutlinedTextField(
                value = custom,
                onValueChange = { v ->
                    if (v.length <= 8) {
                        custom = v
                        if (v.isNotBlank()) onEmoji(v.trim())
                    }
                },
                label = { Text(stringResource(R.string.bot_edit_avatar_custom_emoji)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AvatarPresets.colors.forEach { color ->
                    val selected = color == avatar.backgroundArgb
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(color.toInt()))
                            .then(if (selected) Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface), CircleShape) else Modifier)
                            .clickable { onColor(color) },
                        contentAlignment = Alignment.Center,
                    ) { if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPickImage) {
                Icon(Icons.Filled.PhotoLibrary, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.bot_edit_avatar_pick_image))
            }
            if (avatar is Avatar.Image) TextButton(onClick = onUseEmoji) { Text(stringResource(R.string.bot_edit_avatar_use_emoji)) }
        }
    }
}
