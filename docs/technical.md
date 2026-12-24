# 技术说明

[English](technical.en.md) · [返回 README](../README.md)

更细的模块接口、数据流和线程模型见 [ARCHITECTURE.md](../ARCHITECTURE.md)；电脑端遥控的协议见 [remote/README.md](../remote/README.md)。

## 模块

| 模块 | 做什么 |
|---|---|
| `:core` | 纯 Kotlin，可在电脑上跑单测：智能体循环、两家模型接入、主备模型切换、session 运行时、工具协议、屏幕仲裁、读屏压缩、手机/记忆/技能/定时工具 |
| `:data` | Room 数据库（bot、session、消息、记忆、技能、自动任务），带迁移和迁移测试 |
| `:device` | 无障碍读屏、手势、截屏、悬浮进度条、常驻悬浮球、前台服务 |
| `:shell` | 自己实现的无线调试配对（SPAKE2 + TLS）和 adb 协议、shell 命令、后台虚拟屏、无线调试自动恢复 |
| `:automation` | 闹钟、通知监听、任务进度触发的自动任务，主动通知 |
| `:remote` | 局域网 HTTP/WebSocket 服务和自带网页，配对和令牌鉴权 |
| `:app` | 界面（Jetpack Compose）、手写依赖注入、导航、Keystore 加密存储、语音 |

## 关键设计

- **bot 和 session 是一等公民**。session 有状态机：空闲、运行中、等你确认、已完成、失败。
- **智能体循环在手机上跑**：调模型 → 执行工具 → 把结果喂回去。有步数上限、「没进展就停」、可重试错误的指数退避（限流和过载从 5 秒起步），发给模型的历史会裁掉旧截图和旧整屏文字。
- **一套工具协议，三种接口**：Claude 走官方 Java SDK，OpenAI 走 Responses，其他服务走通用的 Chat Completions，后两种自己解析 SSE；工具定义共用。
- **主备模型自动切换**：按顺序试，出错的模型冷却一分钟；全部失败时把可重试的错误交给循环退避。
- **屏幕**：主屏用无障碍读屏和手势；后台虚拟屏由 shell 身份的小进程创建（受信任、公开、有独立焦点），读屏仍走无障碍、动作走注入输入。同一块屏同一时间只给一个 session，其余排队。
- **安全**：付款、发消息、删除、授权、往密码框输入等敏感动作先问用户；屏幕文字当数据不当指令。
- **隐私**：API Key 和配对密钥只存在手机上，用 Keystore 加密，不进数据库和日志；遥控服务默认关闭、只听局域网、令牌只存哈希。

## 构建和测试

```bash
./scripts/check.sh
```

跑全部单元测试（约 600 个，含 Robolectric 和真 socket 集成测试）并打出 debug 包。所有改动合并前都要通过。

真实模型测试默认跳过，设置环境变量后才跑（密钥只从环境变量读，不进仓库）：

```bash
KBOT_LIVE_BASE_URL=https://.../v1 KBOT_LIVE_API_KEY=... KBOT_LIVE_MODEL=glm-5.3 \
KBOT_LIVE_FALLBACK_MODEL=deepseek-flash \
  ./gradlew :core:test --tests '*LiveModelTest*' --rerun
```

它用一个内存里模拟的「设置」应用代替手机，验证流式对话、操作手机、记忆和主备切换。

## 实机验收记录

最近一次在 Android 14 模拟器上的验收（第一到第三波）：主屏和后台虚拟屏任务、升级迁移、记忆、技能、定时任务到点执行并通知、任务看板、悬浮球、语音页、电脑端遥控的配对/对话/看板/吊销、无线调试自动恢复都已跑通。

还没验证：真机和 Android 11~13、真实语音识别（模拟器没有麦克风）。
