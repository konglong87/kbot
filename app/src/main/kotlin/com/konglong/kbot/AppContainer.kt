package com.konglong.kbot

import com.konglong.kbot.remote.RemoteModule
import com.konglong.kbot.voice.VoiceModule
import com.konglong.kbot.core.skill.SkillTools
import com.konglong.kbot.core.skill.SkillPromptContributor
import com.konglong.kbot.core.memory.MemoryTools
import com.konglong.kbot.core.memory.MemoryPromptContributor
import com.konglong.kbot.core.automation.ScheduleTools
import com.konglong.kbot.bubble.AppBubbleBridge
import com.konglong.kbot.automation.AutomationModule
import android.content.Context
import com.konglong.kbot.core.agent.DefaultAgentRunner
import com.konglong.kbot.core.event.EventBus
import com.konglong.kbot.core.event.FlowEventBus
import com.konglong.kbot.core.event.KbotEvent
import com.konglong.kbot.core.model.DefaultModelProviderFactory
import com.konglong.kbot.core.model.ModelConnectivityChecker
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
class AppContainer(private val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val events: EventBus = FlowEventBus()
    val arbiter = FifoDisplayArbiter()

    val data = DataModule(context)
    val secrets: SecretStore = KeystoreSecretStore(context)
    val modelSettings: ModelSettings = PrefsModelSettings(context, secrets)
    val modelProviderFactory = DefaultModelProviderFactory(fake = DemoModelProvider())
    val connectivityChecker = ModelConnectivityChecker(modelProviderFactory)

    val shell = ShellModule(context, appScope)
    val device = DeviceModule(context, appScope, events, stopSession = { sessionRuntime.stop(it) })

    val automation = AutomationModule(
        context = context,
        scope = appScope,
        automations = data.automations,
        bots = data.bots,
        sessions = data.sessions,
        events = events,
        runtime = { sessionRuntime },
    )
    val voice = VoiceModule(context)

    val tools = ToolRegistry(
        PhoneTools.create(device.sensitivityClassifier, ownPackage = context.packageName) +
            MemoryTools.create(data.memories) +
            SkillTools.create(data.skills, data.bots) +
            ScheduleTools.create(data.automations, automation.scheduler),
    )

    val live by lazy { com.konglong.kbot.live.LiveHost(context, arbiter, device.sensitivityClassifier, device, screens, tools) }

    val screens = ScreenControllerFactory { target ->
        when (target) {
            DisplayTarget.Main -> CompositeScreenController(target, device.screenReader, device.mainActuator, device.mainCapturer, device::watchScreen)
            is DisplayTarget.Virtual -> CompositeScreenController(target, device.screenReader, shell.shellActuator, shell.shellCapturer, device::watchScreen)
        }
    }

    val remote = RemoteModule(
        context = context,
        scope = appScope,
        bots = data.bots,
        sessions = data.sessions,
        messages = data.messages,
        events = events,
        arbiter = arbiter,
        screens = screens,
        runtime = { sessionRuntime },
    )

    val sessionRuntime: SessionRuntime by lazy {
        DefaultSessionRuntime(
            scope = appScope,
            bots = data.bots,
            sessions = data.sessions,
            messages = data.messages,
            settings = modelSettings,
            providers = modelProviderFactory,
            agent = DefaultAgentRunner(),
            tools = tools,
            events = events,
            arbiter = arbiter,
            screens = screens,
            virtualDisplays = shell.virtualDisplays,
            contributors = listOf(MemoryPromptContributor(data.memories), SkillPromptContributor(data.skills)),
            trace = { android.util.Log.d("KBotTiming", it) },
        )
    }

    fun start() {
        device.sessionLabel = { id -> data.sessions.get(id)?.let { s -> data.bots.get(s.botId)?.name } }
        appScope.launch { arbiter.occupancy.collect { events.emit(KbotEvent.DisplayOccupancyChanged(it)) } }
        device.bubbleBridge = AppBubbleBridge(context, data.bots, data.sessions, events, runtime = { sessionRuntime })
        device.start()
        shell.start()
        automation.start()
        remote.start()
    }
}
