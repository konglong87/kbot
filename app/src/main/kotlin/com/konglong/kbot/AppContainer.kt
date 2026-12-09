package com.konglong.kbot

import android.content.Context
import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.DefaultModelProviderFactory
import com.konglong.kbot.core.model.fake.DemoModelProvider
import com.konglong.kbot.core.screen.CompositeScreenController
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.FifoDisplayArbiter
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.session.DefaultSessionRuntime
import com.konglong.kbot.core.session.SessionRuntime
import com.konglong.kbot.core.settings.ModelSettings
import com.konglong.kbot.core.settings.SecretStore
import com.konglong.kbot.core.tool.ToolRegistry
import com.konglong.kbot.core.tools.phone.PhoneTools
import com.konglong.kbot.data.DataModule
import com.konglong.kbot.device.DeviceModule
import com.konglong.kbot.settings.KeystoreSecretStore
import com.konglong.kbot.settings.PrefsModelSettings
import com.konglong.kbot.shell.ShellModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 手写依赖注入：整个应用只有这一个容器，在 [KbotApp] 里创建。 */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val events: EventBus = FlowEventBus()
    val arbiter = FifoDisplayArbiter()

    val data = DataModule(context)
    val secrets: SecretStore = KeystoreSecretStore(context)
    val modelSettings: ModelSettings = PrefsModelSettings(context, secrets)

    val shell = ShellModule(context, appScope)
    val device = DeviceModule(context, appScope, events, stopSession = { sessionRuntime.stop(it) })

    val tools = ToolRegistry(PhoneTools.create(device.sensitivityClassifier))

    val screens = ScreenControllerFactory { target ->
        when (target) {
            DisplayTarget.Main -> CompositeScreenController(target, device.screenReader, device.mainActuator, device.mainCapturer)
            is DisplayTarget.Virtual -> CompositeScreenController(target, device.screenReader, shell.shellActuator, shell.shellCapturer)
        }
    }

    val sessionRuntime: SessionRuntime by lazy {
        DefaultSessionRuntime(
            scope = appScope,
            bots = data.bots,
            sessions = data.sessions,
            messages = data.messages,
            settings = modelSettings,
            providers = DefaultModelProviderFactory(fake = DemoModelProvider()),
            agent = DefaultAgentRunner(),
            tools = tools,
            events = events,
            arbiter = arbiter,
            screens = screens,
            virtualDisplays = shell.virtualDisplays,
        )
    }

    fun start() {
        device.sessionLabel = { id -> data.sessions.get(id)?.let { s -> data.bots.get(s.botId)?.name } }
        appScope.launch { arbiter.occupancy.collect { events.emit(KbotEvent.DisplayOccupancyChanged(it)) } }
        device.start()
        shell.start()
    }
}
