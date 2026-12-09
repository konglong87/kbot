@file:OptIn(ExperimentalMaterial3Api::class)

package com.konglong.kbot.ui.dashboard

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.konglong.kbot.AppContainer
import com.konglong.kbot.R
import com.konglong.kbot.bubble.AppBubbleBridge
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.session.SessionState
import com.konglong.kbot.device.bubble.BubbleToggleCard
import com.konglong.kbot.nav.Navigator
import com.konglong.kbot.nav.Route
import com.konglong.kbot.ui.components.BotAvatar
import com.konglong.kbot.ui.components.SessionStateTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val UnknownAvatar = Avatar.Emoji("🤖", 0xFF9E9E9E)

/** 任务看板：一屏看清所有在跑、等确认、刚结束的 session。 */
@Composable
fun DashboardScreen(container: AppContainer, nav: Navigator) {
    val vm: DashboardViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                // 和悬浮球共用同一份实时进度，这样页面没打开时发生的确认请求也在
                val tracker = (container.device.bubbleBridge as? AppBubbleBridge)?.tracker
                    ?: LiveSessionTracker().also { it.attach(container.appScope, container.events) }
                DashboardViewModel(
                    sessions = container.data.sessions,
                    bots = container.data.bots,
                    tracker = tracker,
                    occupancy = container.arbiter.occupancy,
                    runtime = container.sessionRuntime,
                    capture = { id -> container.screens.create(DisplayTarget.Virtual(id)).screenshot() },
                )
            }
        },
    )
    val board by vm.state.collectAsStateWithLifecycle()
    val shots by vm.shots.collectAsStateWithLifecycle()

    // 页面不可见（切到后台、被别的页面盖住）时停掉缩略图刷新
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(vm, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.runThumbnails() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dashboard_title)) },
                navigationIcon = {
                    IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                },
            )
        },
    ) { padding ->
        val state = board
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { MainScreenSummary(state) }
            item { BubbleToggleCard(container.device) }
            if (state != null && state.isEmpty) item { EmptyHint() }
            if (state != null) {
                section(R.string.dashboard_section_awaiting, state.awaiting, shots, vm, nav)
                section(R.string.dashboard_section_running, state.running, shots, vm, nav)
                section(R.string.dashboard_section_recent, state.recent, shots, vm, nav)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    titleRes: Int,
    cards: List<BoardCard>,
    shots: Map<String, Screenshot>,
    vm: DashboardViewModel,
    nav: Navigator,
) {
    if (cards.isEmpty()) return
    item(key = "h$titleRes") {
        Text(stringResource(titleRes), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
    items(cards, key = { it.session.id }) { card ->
        SessionCard(
            card = card,
            shot = shots[card.session.id],
            onOpen = { nav.push(Route.Chat(card.session.id)) },
            onStop = { vm.stop(card.session.id) },
            onResolve = { approved -> vm.resolve(card.session.id, approved) },
        )
    }
}

@Composable
private fun MainScreenSummary(state: BoardState?) {
    val holder = state?.mainHolder
    val queued = state?.mainQueue?.size ?: 0
    val text = if (holder == null) {
        stringResource(R.string.dashboard_main_idle)
    } else {
        val name = holder.bot?.name ?: stringResource(R.string.dashboard_bot_unknown)
        stringResource(R.string.dashboard_main_busy, name) + if (queued > 0) stringResource(R.string.dashboard_main_queue, queued) else ""
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun EmptyHint() {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.dashboard_empty_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.dashboard_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SessionCard(
    card: BoardCard,
    shot: Screenshot?,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    onResolve: (approved: Boolean) -> Unit,
) {
    val session = card.session
    val active = session.state == SessionState.RUNNING || session.state == SessionState.AWAITING_CONFIRMATION
    val awaiting = session.state == SessionState.AWAITING_CONFIRMATION
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(
            containerColor = if (awaiting) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BotAvatar(card.bot?.avatar ?: UnknownAvatar, 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(
                        card.bot?.name ?: stringResource(R.string.dashboard_bot_unknown),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        session.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                SessionStateTag(session.state)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(screenLabel(card.screen), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                    Text(progressText(card, active), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (active && shot != null && card.screen is CardScreen.Virtual) Thumbnail(shot)
            }

            if (awaiting) {
                val request = card.live?.confirmation
                Text(
                    request?.summary ?: stringResource(R.string.dashboard_confirm_lost),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (request != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onResolve(true) }) { Text(stringResource(R.string.dashboard_approve)) }
                        OutlinedButton(onClick = { onResolve(false) }) { Text(stringResource(R.string.dashboard_deny)) }
                    }
                }
            }
            if (active) {
                OutlinedButton(
                    onClick = onStop,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.dashboard_stop)) }
            }
        }
    }
}

@Composable
private fun screenLabel(screen: CardScreen): String = when (screen) {
    CardScreen.Main -> stringResource(R.string.dashboard_screen_main)
    is CardScreen.Virtual ->
        if (screen.displayId != null) stringResource(R.string.dashboard_screen_virtual_id, screen.displayId)
        else stringResource(R.string.dashboard_screen_virtual)
}

@Composable
private fun progressText(card: BoardCard, active: Boolean): String {
    if (!active) {
        val s = card.session
        return if (s.state == SessionState.FAILED && s.lastError != null) stringResource(R.string.dashboard_failed, s.lastError!!) else s.lastPreview
    }
    card.queuePosition?.let { return stringResource(R.string.dashboard_queued, it + 1) }
    val live = card.live ?: return stringResource(R.string.dashboard_preparing)
    return when {
        live.step <= 0 -> stringResource(R.string.dashboard_preparing)
        live.note.isBlank() -> stringResource(R.string.dashboard_step, live.step, live.maxSteps)
        else -> stringResource(R.string.dashboard_step_note, live.step, live.maxSteps, live.note)
    }
}

/** 虚拟屏画面小缩略图：按截图宽度算采样率，避免把整张大图解进内存。 */
@Composable
private fun Thumbnail(shot: Screenshot) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, shot) {
        value = withContext(Dispatchers.Default) {
            val opts = BitmapFactory.Options().apply { inSampleSize = (shot.width / 240).coerceAtLeast(1) }
            BitmapFactory.decodeByteArray(shot.bytes, 0, shot.bytes.size, opts)?.asImageBitmap()
        }
    }
    val image = bitmap ?: return
    Box(Modifier.width(72.dp).clip(RoundedCornerShape(8.dp))) {
        Image(
            image,
            contentDescription = stringResource(R.string.dashboard_thumbnail_desc),
            modifier = Modifier.fillMaxWidth(),
            contentScale = ContentScale.FillWidth,
        )
    }
}
