@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.konglong.kbot.ui.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.memory.MemoryItem
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.ui.components.ConfirmDialog
import com.konglong.kbot.ui.sessions.formatSessionTime

private const val MAX_CONTENT = 300

/** 一个 bot 记住的事：能搜索、新增、编辑、置顶、删除。 */
@Composable
fun BotMemoryScreen(container: AppContainer, nav: Navigator, botId: String) {
    val vm: BotMemoryViewModel = viewModel(key = "memory-$botId", factory = viewModelFactory { initializer { BotMemoryViewModel(container, botId) } })
    val bot by vm.bot.collectAsStateWithLifecycle()
    val all by vm.all.collectAsStateWithLifecycle()
    val visible by vm.visible.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()

    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<MemoryItem?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(bot?.name?.let { stringResource(R.string.memory_title_with_bot, it) } ?: stringResource(R.string.memory_title))
                },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.memory_add)) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (bot != null && ToolGroups.MEMORY !in bot!!.enabledToolGroups) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.memory_tool_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            when {
                all == null -> Unit
                all!!.isEmpty() -> EmptyState(stringResource(R.string.memory_empty_title), stringResource(R.string.memory_empty_body))
                else -> {
                    OutlinedTextField(
                        value = query,
                        onValueChange = vm::setQuery,
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.memory_search_hint)) },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Filled.Close, stringResource(R.string.memory_search_clear)) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    val shown = visible.orEmpty()
                    if (shown.isEmpty()) {
                        EmptyState(null, stringResource(R.string.memory_no_match))
                    } else {
                        val now = System.currentTimeMillis()
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(shown, key = { it.id }) { item ->
                                MemoryCard(
                                    item = item,
                                    now = now,
                                    onClick = { editing = item },
                                    onTogglePin = { vm.togglePin(item) },
                                    onEdit = { editing = item },
                                    onDelete = { deleting = item },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        MemoryEditDialog(
            existing = null,
            onSave = { content, tags -> vm.save(null, content, tags); creating = false },
            onDismiss = { creating = false },
        )
    }
    editing?.let { item ->
        MemoryEditDialog(
            existing = item,
            onSave = { content, tags -> vm.save(item, content, tags); editing = null },
            onDismiss = { editing = null },
        )
    }
    deleting?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.memory_delete_title),
            text = stringResource(R.string.memory_delete_body, item.content.take(40)),
            confirmLabel = stringResource(R.string.memory_delete),
            destructive = true,
            onConfirm = { vm.delete(item); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun EmptyState(title: String?, body: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) {
                Text("🧠", fontSize = 44.sp)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MemoryCard(
    item: MemoryItem,
    now: Long,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (item.pinned) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(item.content, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis)
                if (item.tags.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item.tags.forEach { tag ->
                            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface) {
                                Text(tag, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.memory_updated_at, formatSessionTime(now, item.updatedAtMillis)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onTogglePin) {
                Icon(
                    if (item.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                    contentDescription = stringResource(if (item.pinned) R.string.memory_unpin else R.string.memory_pin),
                    tint = if (item.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.memory_more)) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.memory_edit)) }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.memory_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
    }
}

/** 新增和编辑共用。[existing] 为 null 是新增。 */
@Composable
private fun MemoryEditDialog(existing: MemoryItem?, onSave: (content: String, tags: String) -> Unit, onDismiss: () -> Unit) {
    var content by remember { mutableStateOf(existing?.content.orEmpty()) }
    var tags by remember { mutableStateOf(existing?.tags?.joinToString("，").orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (existing == null) R.string.memory_add_title else R.string.memory_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { if (it.length <= MAX_CONTENT) content = it },
                    label = { Text(stringResource(R.string.memory_content_label)) },
                    placeholder = { Text(stringResource(R.string.memory_content_hint)) },
                    minLines = 3,
                    maxLines = 6,
                    supportingText = { Text("${content.length}/$MAX_CONTENT") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text(stringResource(R.string.memory_tags_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(content, tags) }, enabled = content.isNotBlank()) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
