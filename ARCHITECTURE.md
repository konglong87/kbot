# kbot 架构

kbot 是一个纯手机端的安卓应用：一群各有人设的 bot，既能聊天，也能替用户操作手机。智能体循环在手机上跑，工具都在本机执行，模型走网络（Claude、OpenAI 或 OpenAI 兼容接口）。

## 1. 两个一等公民

- **bot**：名字、头像、人设、语气、开场白、模型、工具开关（之后加记忆、技能）。见 `core/bot/Bot.kt`。
- **session**：属于某个 bot 的一个独立任务线程，多个可以并存。有状态、有自己的消息记录，可以置顶、改名、归档。见 `core/session/Session.kt`。

session 状态机（纯函数 `SessionStateMachine.next`）：

```
             Start                     Finish
IDLE ─────────────────▶ RUNNING ─────────────────▶ COMPLETED
COMPLETED/FAILED ─Start─▶  │  ▲                       
                NeedConfirmation  ConfirmationResolved
                           ▼  │
                    AWAITING_CONFIRMATION
RUNNING / AWAITING_CONFIRMATION ──Fail──▶ FAILED
RUNNING / AWAITING_CONFIRMATION ──Stop──▶ IDLE
```

排队等屏属于 RUNNING（悬浮条和事件里会说明「在排队」）。

## 2. 模块

| 模块 | 类型 | 职责 | 依赖 |
|---|---|---|---|
| `:core` | 纯 Kotlin/JVM | 所有接口和数据类；智能体循环；两家模型接入；session 运行时；屏幕仲裁；事件总线；手机工具的定义（只依赖屏幕接口）；读屏压缩 | coroutines、serialization、OkHttp、Anthropic Java SDK |
| `:data` | Android 库 | Room 数据库，实现 `BotRepository` / `SessionRepository` / `MessageRepository` | `:core` |
| `:device` | Android 库 | 无障碍服务（读屏、手势、截屏）、主屏动作执行、敏感操作识别、悬浮进度条和一键停止、前台服务、权限引导页 | `:core` |
| `:shell` | Android 库 | 无线调试配对与连接（按 AOSP 公开协议自己实现）、shell 命令、注入输入、后台虚拟屏、配对引导页 | `:core` |
| `:automation` | Android 库 | 自动任务：按时间（系统闹钟）、通知（通知监听）、任务进度触发 bot 主动干活，跑完通知用户 | `:core` |
| `:remote` | Android 库 | 电脑端遥控：手机在局域网里开 HTTP/WebSocket 服务并自带网页，电脑浏览器配对后就能看对话、发消息、管任务、看虚拟屏（第三波） | `:core` |
| `:app` | Android 应用 | 手写依赖注入容器、导航、所有业务页面（bot、session、聊天、设置）、Keystore 加密存储 | 以上全部 |

为什么这样分：

- `:core` 不碰 Android，智能体循环、模型协议、状态机、仲裁、读屏压缩这些最容易出错的逻辑都能在电脑上跑单测。
- `:device` 和 `:shell` 分开，是因为它们拿权限的方式完全不同（无障碍 vs. 无线调试 shell），用户可能只开其中一个；两者都只实现 `:core` 里的接口，互不依赖。
- `:device` 和 `:shell` 各自带自己的引导页（Compose），`:app` 只负责把它们挂到导航上，这样权限相关的界面和实现放在一起。
- 页面都在 `:app`，按目录分给不同的人，避免多模块之间来回跳。

## 3. 关键接口（都在 `:core`，改动只能由技术负责人做）

| 文件 | 内容 |
|---|---|
| `model/Messages.kt` | `ChatMessage`、`ContentBlock`（文字 / 图片 / 工具调用 / 工具结果），可序列化，落库就是这个 JSON |
| `model/ModelProvider.kt` | `ModelProvider.stream()` 流式接口、`ModelRequest`、`ModelStreamEvent`、`ModelException`（是否可重试）、`ProviderConfig` |
| `tool/Tools.kt` | 工具协议：`ToolSpec`（JSON Schema + 组名）、`ToolCall`、`ToolResult`、`Tool`、`ToolContext`、`ToolRegistry` |
| `agent/Agent.kt` | `AgentRunner`、`AgentRunInput`、`AgentLimits`、`AgentListener`、`AgentOutcome` |
| `session/Session.kt` | `Session`、`SessionState`、状态机、`SessionRuntime` |
| `event/Events.kt` | `KbotEvent`、`EventBus`（SharedFlow，丢最旧） |
| `screen/Screen.kt` | `DisplayTarget`（主屏 / 虚拟屏）、`ScreenSnapshot`、`UiNode`、`ScreenAction`、`ScreenReader` / `ScreenActuator` / `ScreenCapturer`、`ScreenController`、`SensitivityClassifier`、`VirtualDisplayHost` |
| `screen/DisplayArbiter.kt` | 屏幕仲裁：同一块屏同一时间一个 session，其余先来后到排队 |
| `confirm/Confirmation.kt` | 敏感操作确认 `ConfirmationGate` |
| `repo/Repositories.kt` | 三个仓库接口 |
| `settings/Settings.kt` | `SecretStore`、`ModelSettings` |
| `shell/Shell.kt` | `ShellAccess`、`ShellState` |
| `memory/Memory.kt` | 长期记忆 `MemoryItem`、`MemoryRepository`（第二波） |
| `skill/Skill.kt` | 技能 `Skill`、`SkillRepository`；bot 用 `BotConfig.skillIds` 挂技能（第二波） |
| `automation/Automation.kt` | 自动任务 `Automation`、触发条件 `Trigger`、`AutomationRepository`、`AutomationScheduler`（第二波） |
| `session/PromptContributor.kt` | 往系统提示词里追加上下文（记忆、技能），运行时按顺序拼接（第二波） |

各模块对外的入口类（构造函数签名固定，`:app` 的 `AppContainer` 直接用）：`DataModule`、`DeviceModule`、`ShellModule`、`DefaultSessionRuntime`、`DefaultAgentRunner`、`DefaultModelProviderFactory`、`PhoneTools`、`KeystoreSecretStore`、`PrefsModelSettings`。

## 4. 数据流：用户说一句话之后

```
ChatScreen ──send(sessionId, UserTurn)──▶ SessionRuntime
   ▲                                         │ 1. 用户消息落库，状态 → RUNNING
   │                                         │ 2. 取 bot、拼系统提示词、按工具开关过滤工具
   │                                         │ 3. ModelSettings.resolve → ModelProviderFactory.create
   │                                         ▼
   │                                    AgentRunner.run ◀──────────────┐
   │                                         │ ModelProvider.stream    │
   │  KbotEvent.TextDelta ◀──────────────────┤ (文字片段)              │
   │                                         │ 有工具调用？             │
   │                                         ▼                         │
   │                              Tool.execute(call, ToolContext)      │
   │                                         │ ctx.screen() 第一次调用时│
   │                                         │ 向 DisplayArbiter 申请屏 │
   │                                         │ 敏感动作 → ConfirmationGate
   │                                         │   (状态 → AWAITING_CONFIRMATION)
   │                                         ▼                         │
   │                                 ScreenController                 │
   │                          主屏：无障碍读屏 + 无障碍手势          │
   │                          虚拟屏：无障碍读屏 + shell 注入输入    │
   │                                         │ 工具结果 ────────────────┘
   │                                         ▼
   │  仓库 Flow（消息、session 状态） ◀── 每条新消息落库；结束时状态 → COMPLETED / FAILED / IDLE
   │                                         释放屏幕占用
   └── 悬浮条 / 前台服务（:device）也订阅 EventBus，点停止 → SessionRuntime.stop
```

原则：**仓库是事实来源，事件只用来做实时刷新**。界面列表、消息记录都从仓库的 Flow 读；流式文字、工具进度、确认弹窗、悬浮条从 `EventBus` 读。事件丢了最多是动画少几帧，数据不会错。

### 屏幕

- 每个 session 有 `DisplayMode`：`MAIN`（用户眼前的屏）或 `VIRTUAL`（后台虚拟屏）。VIRTUAL 模式下运行时在第一次需要屏时通过 `VirtualDisplayHost` 为该 session 建一块专属虚拟屏，session 结束或删除时释放。
- `DisplayArbiter` 保证同一块屏同一时间只有一个 session 在操作，其余排队；占用状态以 `KbotEvent.DisplayOccupancyChanged` 广播。虚拟屏一人一块，所以实际只有主屏会排队。
- 屏是在工具第一次调用 `ToolContext.screen()` 时才申请的，纯聊天的 session 不占屏；一轮运行结束（正常、失败、停止）时统一释放。
- 读屏统一走无障碍服务（API 30 起可以按 displayId 取窗口）；虚拟屏要建成无障碍看得到的样子（受信任、有自己的焦点）。
- 动作：主屏用无障碍手势（`GestureDescription`），打开 App 用启动 Intent；虚拟屏用 shell 注入输入并带 displayId，打开 App 用 `am start --display`。
- 截屏：主屏用无障碍 `takeScreenshot`，虚拟屏用 `screencap -d`。

### 手机工具

工具定义在 `:core` 的 `tools/phone`，只依赖 `ScreenController` 和 `SensitivityClassifier`，所以能在电脑上用假屏幕测。组名 `phone`，bot 的工具开关里打开这一组才拿得到。

已登记的工具组：

| 组名 | 内容 |
|---|---|
| `phone` | 读屏、点击、长按、输入、滑动、滚动、返回、回桌面、打开 App、截屏 |
| `memory` | 记住、回想、忘掉关于用户的事 |
| `skills` | 读取挂在 bot 上的技能全文 |
| `schedule` | 帮用户定提醒、定时任务，查看和取消 |

## 5. 线程模型

- 全部用协程，不直接开线程。`AppContainer.appScope = SupervisorJob + Dispatchers.Default`，生命周期跟进程一样长；页面关掉 session 照样跑。
- `SessionRuntime` 为每个 session 的每一轮运行开一个子 Job，`stop()` 就是取消这个 Job；取消会一路传到模型请求、工具调用、排队等屏和等待确认。
- 网络（模型、OkHttp）和数据库在 `Dispatchers.IO`；Room 的挂起函数自带后台线程。
- 无障碍相关调用（取窗口、`dispatchGesture`、`takeScreenshot`）在需要主线程的地方切到 `Dispatchers.Main`，结果用 `suspendCancellableCoroutine` 包成挂起函数。
- shell 连接是一条长连接，在 `:shell` 内部用单独的读协程收数据、按流分发；对外的 `exec` 可以并发调用。
- 界面只在 `Dispatchers.Main` 上收集 Flow（`collectAsStateWithLifecycle`），不做阻塞操作。
- 有 session 在运行时 `:device` 启动前台服务，防止进程被杀；全部停下后关掉。

## 6. 存储

Room 数据库 `kbot.db`（`:data`），表结构见 `data/.../db/Entities.kt`，结构导出在 `data/schemas/`：

- `bots`：bot 配置，头像存 JSON，工具组存逗号分隔字符串。
- `sessions`：外键到 `bots`（级联删除），索引 `bot_id`、`(pinned, updated_at)`。
- `messages`：外键到 `sessions`（级联删除），`(session_id, seq)` 唯一，内容是 `List<ContentBlock>` 的 JSON。

- `memories`、`skills`、`automations`：第二波加入（v2），迁移见 `data/.../db/Migrations.kt`，有 Robolectric 迁移测试。

改表必须升 `version` 并写 Migration，迁移语句从导出的结构 JSON 里取。

密钥：API Key 只存在 `SecretStore`（Android Keystore 加密），不进数据库、不进日志、不进仓库。无线调试配对得到的密钥对同样放在应用私有目录，由 Keystore 保护。

## 7. 依赖注入

手写，没有框架。`AppContainer` 是唯一的组装点，`KbotApp.onCreate` 里创建并 `start()`。各模块只暴露一个入口类（`DataModule` 等），内部怎么组织由模块自己决定。页面拿 `AppContainer` 和 `Navigator`。

导航用 `nav/Navigator.kt` 里的极简返回栈，页面在 `Route` 里登记。

## 8. 目录所有权（第一波）

| 负责人 | 目录 |
|---|---|
| 技术负责人 | 根目录构建脚本、`gradle/`、`scripts/`、`ARCHITECTURE.md`、`core/.../{model/Messages.kt, model/ModelProvider.kt, tool, confirm, event, screen, repo, settings, shell, bot, agent/Agent.kt, session/Session.kt}`、`core/.../model/fake/`、`app/.../{AppContainer.kt, KbotApp.kt, MainActivity.kt, nav/}`、`app/src/main/AndroidManifest.xml` |
| W1 | `core/.../agent/`（除 `Agent.kt`）、`core/.../model/`（除上面两个接口文件和 `fake/`）、`core/.../session/`（除 `Session.kt`） |
| W2 | `data/`、`app/.../ui/{bots,sessions,theme,components}` |
| W3 | `device/`、`core/.../tools/phone/`、`core/.../screen/compress/` |
| W4 | `shell/` |
| W5 | `app/.../ui/{chat,settings}`、`app/.../settings/` |

每人的测试放在自己目录对应的 `src/test` 下。字符串资源各自建 `res/values/strings_<区域>.xml`，不共用一个文件。

## 9. 构建和检查

- JDK 17，Gradle 8.11.1，AGP 8.7.3，Kotlin 2.1.20，compileSdk 36，minSdk 30，targetSdk 35。
- 合并前必须通过 `scripts/check.sh`（全部单元测试 + `assembleDebug`）。

## 10. 第二波目录所有权

| 负责人 | 内容 | 目录 |
|---|---|---|
| W6 记忆 | 记忆仓库、记忆工具、记忆注入提示词、记忆管理页 | `data/.../repo/RoomMemoryRepository.kt`、`core/.../memory/`（除 `Memory.kt`）、`app/.../ui/memory/` |
| W7 技能 | 技能仓库、内置技能、技能工具、技能注入提示词、技能列表/编辑页、角色卡里的技能勾选 | `data/.../repo/RoomSkillRepository.kt`、`core/.../skill/`（除 `Skill.kt`）、`app/.../ui/skills/` |
| W8 自动任务 | 自动任务仓库、定时工具、排期与触发、主动通知 | `data/.../repo/RoomAutomationRepository.kt`、`core/.../automation/`（除 `Automation.kt`）、`automation/`、`app/.../ui/automations/` |
| W9 看板与悬浮球 | 多 session 任务看管面板、常驻悬浮球 | `app/.../ui/dashboard/`、`app/.../bubble/`、`device/.../bubble/`（除 `BubbleBridge.kt`） |
| W10 语音 | 语音识别和朗读、全屏语音对话、聊天页的麦克风按钮 | `app/.../voice/`、`app/.../ui/voice/`，以及 `app/.../ui/chat/` 里加麦克风入口所需的最小改动 |

技术负责人在第二波开工前已经定好：上表接口文件、数据库 v2 和迁移、新路由（`Route.Dashboard / BotMemory / Skills / SkillEdit / Automations / AutomationEdit / Voice`）、各页面入口（首页看板按钮、设置页技能和自动任务入口、角色卡里的记忆入口和技能一栏、新的工具组开关）、`AppContainer` 接线。

## 11. 第三波目录所有权

飞书入口这一波先不做。

| 负责人 | 内容 | 目录 |
|---|---|---|
| W12 电脑端遥控 | 局域网服务、配对与鉴权、网页界面、遥控设置页 | `remote/`、`app/.../ui/remote/` |
| W13 遗留修复 | 悬浮球拖动和面板遮挡、语音模式只念最终回复、长任务的上下文裁剪、无线调试被系统关掉后自动重新打开 | `device/.../bubble/`、`app/.../voice/`、`app/.../ui/voice/`、`core/.../agent/`、`shell/` |

技术负责人在开工前已经定好：`RemoteModule` 的构造函数和公开成员、`Route.Remote` 和设置页入口、`AppContainer` 接线。

### 实时 Agent 适配边界（foundation）

`core/realtime/ScreenContextProjector`、`ToolDispatchGate` 和 `ReconnectPolicy` 是 P3–P5 的供应商无关核心契约。它们已经装配进云端通话（`app/.../live/` 的 `CloudConnections`、`SharedScreen`、`ScreenStream`），由单测和本地协议模拟验证，真实云端和真机还没有验收。屏幕投影不输出截图和输入框值，分享授权仅限一次内存会话；敏感线索 fail-closed 属启发式，真机跨 App 仍需平台安全窗口和人工授权验证。工具执行器必须利用 Android 现有原生节点复核并维持确认门；重新连接不得重放非幂等动作。
