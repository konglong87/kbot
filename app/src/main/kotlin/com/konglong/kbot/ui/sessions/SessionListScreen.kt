@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.konglong.kbot.ui.sessions

import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Dashboard
import com.konglong.kbot.core.session.DisplayMode
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Layers
import com.konglong.kbot.ui.components.tagline
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.session.Session
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.components.BotAvatar
import com.konglong.kbot.ui.components.ConfirmDialog
import com.konglong.kbot.ui.components.SessionStateTag
import com.konglong.kbot.ui.components.TextInputDialog

/** 首页：全部 session，按 bot 头像、标题、最近消息和状态展示。 */
@Composable
fun SessionListScreen(container: AppContainer, nav: Navigator) {
    val vm: SessionListViewModel = viewModel(factory = viewModelFactory { initializer { SessionListViewModel(container) } })
    val rows by vm.rows.collectAsStateWithLifecycle()
    val bots by vm.bots.collectAsStateWithLifecycle()
    val query by vm.search.collectAsStateWithLifecycle()
    val showArchived by vm.showArchived.collectAsStateWithLifecycle()

    var searching by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Session?>(null) }
    var deleting by remember { mutableStateOf<Session?>(null) }
    var picking by remember { mutableStateOf(false) }
    val now = remember(rows) { System.currentTimeMillis() }

    BackHandler(enabled = searching) {
        searching = false
        vm.setSearch("")
    }

    Scaffold(
        topBar = {
            if (searching) {
                SearchTopBar(query = query, onQueryChange = vm::setSearch, onClose = { searching = false; vm.setSearch("") })
            } else {
                TopAppBar(
                    title = { Text(stringResource(R.string.sessions_title), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary) },
                    actions = {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, stringResource(R.string.sessions_search)) }
                        IconButton(onClick = { nav.push(Route.Dashboard) }) { Icon(Icons.Filled.Dashboard, stringResource(R.string.sessions_open_dashboard)) }
                        IconButton(onClick = { nav.push(Route.Bots) }) { Icon(Icons.Filled.SmartToy, stringResource(R.string.sessions_open_bots)) }
                        IconButton(onClick = { nav.push(Route.Settings) }) { Icon(Icons.Filled.Settings, stringResource(R.string.sessions_open_settings)) }
                    },
                )
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picking = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.sessions_new)) },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                FilterChip(
                    selected = showArchived,
                    onClick = { vm.setShowArchived(!showArchived) },
                    label = { Text(stringResource(R.string.sessions_show_archived)) },
                    leadingIcon = if (showArchived) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null,
                )
                androidx.compose.material3.FilledTonalButton(onClick = { nav.push(Route.Live) }) {
                    Icon(Icons.Filled.GraphicEq, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("KBot Live")
                }
            }
            val list = rows
            when {
                list == null -> Unit
                list.isEmpty() -> EmptyState(searching = query.isNotBlank())
                else -> LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp)) {
                    items(list, key = { it.session.id }) { row ->
                        SessionListItem(
                            row = row,
                            now = now,
                            onOpen = { nav.push(Route.Chat(row.session.id)) },
                            onRename = { renaming = row.session },
                            onTogglePin = { vm.setPinned(row.session.id, !row.session.pinned) },
                            onToggleArchive = { vm.setArchived(row.session.id, !row.session.archived) },
                            onDelete = { deleting = row.session },
                        )
                    }
                }
            }
        }
    }

    if (picking) {
        BotPickerSheet(
            bots = bots,
            onDismiss = { picking = false },
            onPick = { bot ->
                picking = false
                vm.createSession(bot.id) { id -> nav.push(Route.Chat(id)) }
            },
            onManageBots = {
                picking = false
                nav.push(Route.Bots)
            },
        )
    }
    renaming?.let { target ->
        TextInputDialog(
            title = stringResource(R.string.sessions_rename_title),
            initial = target.title,
            label = stringResource(R.string.sessions_rename_label),
            onConfirm = { vm.rename(target.id, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.sessions_delete_title),
            text = stringResource(R.string.sessions_delete_body, target.title),
            confirmLabel = stringResource(R.string.common_delete),
            destructive = true,
            onConfirm = { vm.delete(target.id); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun SearchTopBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.sessions_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        actions = {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.sessions_close_search)) }
        },
    )
}

@Composable
private fun EmptyState(searching: Boolean) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (searching) {
            Text(stringResource(R.string.sessions_no_match), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("🫧", style = MaterialTheme.typography.displayMedium)
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.sessions_empty_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(4.dp))
            Text(stringResource(R.string.sessions_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun androidx.compose.foundation.lazy.LazyItemScope.SessionListItem(
    row: SessionRow,
    now: Long,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val session = row.session
    var menuOpen by remember { mutableStateOf(false) }
    val preview = when {
        session.state == SessionState.FAILED && !session.lastError.isNullOrBlank() -> stringResource(R.string.sessions_failed_preview, session.lastError!!)
        session.lastPreview.isNotBlank() -> session.lastPreview
        else -> stringResource(R.string.sessions_no_messages)
    }
    Box(Modifier.animateItem().alpha(if (session.archived) 0.6f else 1f)) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onOpen, onLongClick = { menuOpen = true })
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BotAvatar(row.bot?.avatar ?: Avatar.Emoji("🤖", 0xFF9E8F83), 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (session.pinned) {
                        Icon(
                            Icons.Filled.PushPin,
                            contentDescription = stringResource(R.string.sessions_pinned),
                            modifier = Modifier.size(14.dp).padding(end = 2.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(session.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    row.bot?.name ?: stringResource(R.string.sessions_unknown_bot),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                )
                Text(
                    preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (session.state == SessionState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatSessionTime(now, session.updatedAtMillis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.MoreVert, stringResource(R.string.sessions_more), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                    }
                }
                Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (session.displayMode == DisplayMode.VIRTUAL) {
                        // 在后台虚拟屏上干活的对话，给个小标签，免得用户以为它在抢眼前的屏幕
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Layers, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(3.dp))
                                Text(stringResource(R.string.sessions_tag_virtual), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    SessionStateTag(session.state)
                }
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.sessions_menu_rename)) }, onClick = { menuOpen = false; onRename() })
            DropdownMenuItem(
                text = { Text(stringResource(if (session.pinned) R.string.sessions_menu_unpin else R.string.sessions_menu_pin)) },
                onClick = { menuOpen = false; onTogglePin() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (session.archived) R.string.sessions_menu_unarchive else R.string.sessions_menu_archive)) },
                onClick = { menuOpen = false; onToggleArchive() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sessions_menu_delete), color = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; onDelete() },
            )
        }
    }
}

@Composable
private fun BotPickerSheet(
    bots: List<com.konglong.kbot.core.bot.BotConfig>,
    onDismiss: () -> Unit,
    onPick: (com.konglong.kbot.core.bot.BotConfig) -> Unit,
    onManageBots: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.sessions_pick_bot), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            if (bots.isEmpty()) {
                Text(stringResource(R.string.sessions_no_bots), modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onManageBots, modifier = Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.sessions_go_bots)) }
            } else {
                LazyColumn {
                    items(bots, key = { it.id }) { bot ->
                        Row(
                            Modifier.fillMaxWidth().combinedClickable(onClick = { onPick(bot) }).padding(horizontal = 24.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BotAvatar(bot.avatar, 44.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(bot.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    bot.tagline,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
