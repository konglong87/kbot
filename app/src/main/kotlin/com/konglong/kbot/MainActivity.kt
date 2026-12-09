package com.konglong.kbot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as KbotApp).container
        setContent {
            KbotTheme {
                val nav = viewModel<NavViewModel>().navigator
                BackHandler(enabled = nav.backStack.size > 1) { nav.pop() }
                val back = { nav.pop(); Unit }
                when (val route = nav.current) {
                    Route.Sessions -> SessionListScreen(container, nav)
                    Route.Bots -> BotListScreen(container, nav)
                    is Route.BotEdit -> BotEditScreen(container, nav, route.botId)
                    is Route.Chat -> ChatScreen(container, nav, route.sessionId)
                    Route.Settings -> SettingsScreen(container, nav)
                    Route.Pairing -> PairingScreen(container.shell, onBack = back)
                    Route.DeviceSetup -> DeviceSetupScreen(container.device, onBack = back)
                }
            }
        }
    }
}
