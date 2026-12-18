package com.konglong.kbot

import com.konglong.kbot.ui.remote.RemoteScreen
import com.konglong.kbot.ui.voice.VoiceScreen
import com.konglong.kbot.ui.automations.AutomationEditScreen
import com.konglong.kbot.ui.automations.AutomationListScreen
import com.konglong.kbot.ui.skills.SkillEditScreen
import com.konglong.kbot.ui.skills.SkillListScreen
import com.konglong.kbot.ui.memory.BotMemoryScreen
import com.konglong.kbot.ui.dashboard.DashboardScreen
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.konglong.kbot.device.ui.DeviceSetupScreen
import com.konglong.kbot.nav.NavViewModel
import com.konglong.kbot.nav.Route
import com.konglong.kbot.shell.ui.PairingScreen
import com.konglong.kbot.ui.bots.BotEditScreen
import com.konglong.kbot.ui.bots.BotListScreen
import com.konglong.kbot.ui.chat.ChatScreen
import com.konglong.kbot.ui.sessions.SessionListScreen
import com.konglong.kbot.ui.settings.SettingsScreen
import com.konglong.kbot.ui.theme.KbotTheme

class MainActivity : ComponentActivity() {
    private val navModel: NavViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as KbotApp).container
        // 配置变化重建时 intent 还是原来那个，别重复跳转
        if (savedInstanceState == null) openSessionFrom(intent)
        setContent {
            KbotTheme {
                val nav = navModel.navigator
                BackHandler(enabled = nav.backStack.size > 1) { nav.pop() }
                val back = { nav.pop(); Unit }
                when (val route = nav.current) {
                    Route.Live -> com.konglong.kbot.ui.live.LiveScreen(container, nav)
                    Route.Sessions -> SessionListScreen(container, nav)
                    Route.Bots -> BotListScreen(container, nav)
                    is Route.BotEdit -> BotEditScreen(container, nav, route.botId)
                    is Route.Chat -> ChatScreen(container, nav, route.sessionId)
                    Route.Settings -> SettingsScreen(container, nav)
                    Route.Pairing -> PairingScreen(container.shell, onBack = back)
                    Route.DeviceSetup -> DeviceSetupScreen(container.device, onBack = back)
                    Route.Dashboard -> DashboardScreen(container, nav)
                    is Route.BotMemory -> BotMemoryScreen(container, nav, route.botId)
                    Route.Skills -> SkillListScreen(container, nav)
                    is Route.SkillEdit -> SkillEditScreen(container, nav, route.skillId)
                    Route.Automations -> AutomationListScreen(container, nav)
                    is Route.AutomationEdit -> AutomationEditScreen(container, nav, route.automationId, route.botId)
                    is Route.Voice -> VoiceScreen(container, nav, route.sessionId)
                    Route.Remote -> RemoteScreen(container, nav)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openSessionFrom(intent)
    }

    /** 通知、悬浮球等从外面点进来时直达某个 session 的聊天页。 */
    private fun openSessionFrom(intent: Intent?) {
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() } ?: return
        intent.removeExtra(EXTRA_SESSION_ID)
        val nav = navModel.navigator
        if ((nav.current as? Route.Chat)?.sessionId == sessionId) return
        while (nav.pop()) Unit
        nav.push(Route.Chat(sessionId))
    }

    companion object {
        /** 启动 MainActivity 时带上它（值 = session id），打开后直接进入那个 session 的聊天页。 */
        const val EXTRA_SESSION_ID = "com.konglong.kbot.extra.SESSION_ID"
    }
}
