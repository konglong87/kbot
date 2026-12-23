# KBot Live · 深色主题练习

首页 → **KBot Live**。先点「指给我」，再点「帮我开」。在 2.5 秒内点「停止」即可取消；超过该时间，点击可能已派发，停止不等于撤销。练习只改变示例，不需要 API Key、麦克风、无障碍或无线调试。也可以在输入框输入「深色主题在哪里」「打开它」「把刚才那个关掉」。指代在 30 秒后或目标变化时失效。

## 云端通话（实验功能）

<img src="screenshots/live-call-modes.png" width="200" alt="默认仅语音，未配置网关"> <img src="screenshots/live-call-sharing.png" width="200" alt="开启屏幕共享后的确认说明"> <img src="screenshots/live-call-settings.png" width="200" alt="跨应用只读验收页面">

1. 在 Live 右上角选择「云端通话」，建议使用耳机。默认选择 WSS，不需要部署 KBot 网关；提供百炼北京业务空间 ID 和自行获取的 `st-` 临时密钥即可。不要输入长期密钥。
2. 如需自动取密钥或 WebRTC，先部署[个人实时网关](../server/realtime/README.md)并在构建时配置网关域名。选择相应模式，核实显示的 HTTPS 域名，输入空间 ID 和 `kb-` 访问码。访问码仅交给配置的网关，托管 WSS 每次连接重新获取短期凭证；WebRTC 由网关完成 SDP 转发。没有配置网关的构建禁用这两项，不会偷偷切换线路。
3. 默认只发语音。可在拨号前选择「共享屏幕并允许手机操作」，需无障碍服务。授权麦克风，点「填写凭证」→「开始云端通话」。接通后会持续向百炼发送声音，可能产生费用。**切到后台不会挂断**；点「挂断」或通知中的「退出 Live」停止通话和共享。更换授权范围需要重新拨号。

**WebRTC**：单次 HTTPS 信令，等待本地 ICE 收集、远端应答和连接就绪。通过收到 `session.created` 的 DataChannel 完成 `session.update`，收到 `session.updated` 后才绑定上行轨道。RTP 承载音频和可选的限频屏幕画面，控制事件与工具输出走 DataChannel。没有相机采集，也不包含通用 TURN 中继；部分网络可能连不上。手机使用原生音频模块及可用的 AEC/NS，插话时本地静音，云端确认后保持静音至新回答；不承诺清空已经在途的 RTP 音频。不要将 WSS 首包指标当成 WebRTC 实测结果。

**WSS**：当前接入 qwen3.8-omni-flash-realtime，使用北京业务空间 WSS 地址。收到 session.updated 才创建录音器。20 ms 一帧，单声道 PCM16，输入 16 kHz、输出 24 kHz。WebRTC VAD 在手机本地复用同一组上行音频帧；连续约 60 ms 的语音候选会先暂停扬声器，但录音仍继续发送给云端。若云端确认 speech_started，就清空旧播放缓冲并取消旧回复，按回答 ID 丢弃迟到音频。若没有云端确认，且本地检测到至少 200 ms 静音，最多再等 600 ms 后恢复播放；持续有人声时不会自动恢复到用户说话上。依赖设备可用的系统回声消除，VAD 会把任何类似人声的输入（包括未消干净的扬声器回声）视为候选。

本机测试使用静音和程序生成的类语音信号验证 VAD 原生库可用，不代表真人或环境噪声识别率。真机外放/AEC 与插话实际停声仍待测。日志中的 afterSpeechEventMs 是收到服务端语音结束事件到收到首个音频块的间隔，并非实际开口延迟。

**验证范围**：本地 MockWebServer 用模拟音频在单一 WebSocket 上跑了十轮回答，另测超时不开麦、断线释放、播放积压、插话和迟到音频。复现：`./gradlew :core:test --tests '*DuplexCallTest'`。Android 14 只读模拟器验证入口、一次性授权、无凭证禁用拨号、取消返回。密钥弹窗禁止截屏。没有使用真实百炼账号或真机音频，以上结果不代表云端兼容性或实际延迟。本机 VAD 额外用 Android 14 arm64 模拟器验证静音及合成类语音信号（仪器测试：`./gradlew :app:assembleDebugAndroidTest`，设备运行 `com.konglong.kbot.test/androidx.test.runner.AndroidJUnitRunner`）。

**真机验收**：先戴耳机连续问答十轮，中间打断一次，确认旧回复没有恢复。然后分别测试静默、外放和中途断网；挂断后检查麦克风指示器。用外部录音测量说完至首声、插话至停声，记录设备和网络条件。

## 在系统显示设置中使用

1. 开启 KBot 手机操作无障碍服务，回到 Live 页面。需要语音时开启「胶囊提供语音按钮」并允许录音，否则可全程使用按钮。
2. 点「打开显示设置并启动 Live」。如开关不在当前屏，请手动滚动再点「指给我」。标注不拦截触控。点「打开」或「关闭」会真实修改手机主题。Live 会重新读取控件状态，无法核实就不报成功。
3. 点「说话」听一句中文，语音请求收到结果后尝试用系统语音朗读。等待动作时点「停止」或麦克风立即取消待派发动作；不会一直监听周围声音。识别不可用时可继续使用按钮。
4. 点 × 退出。离开设置、锁屏、服务断开或满 5 分钟也会退出。若要恢复原主题，重新定位并切换回原状态。

仅支持系统设置包 `com.android.settings` 中唯一、可见、带受支持中英文名称、可读取开关状态的深色主题控件。不同品牌的控件结构可能不同；不支持时不会猜坐标。此入口不接入普通会话的任意工具，不做通用跨应用操作或后台常听。普通对话仍从聊天页进入。

### 跟随开关（本地）

「指给我」定位成功后，在 30 秒内按设置页事件跟随同一个控件。滑动停止后合并更新，旧版本读取结果不再使用。圈选最多显示 6 秒；开关不可见或无法核实时禁用操作，重新出现也不会自动点击。停止、发新指令或退出会结束该次跟随。跟随不发送画面到云端。

Android 14 模拟器验收：点「指给我」，向上滑动后查看标记，点「停止」并滑回原处。此次定位日志 51 ms，只计算定位，不含语音、滚动和绘制。

| 初次定位 | 滚动后跟随 | 停止后滚回 |
| --- | --- | --- |
| ![初次定位](screenshots/live-follow-guide.png) | ![滚动后](screenshots/live-follow-moved.png) | ![停止后](screenshots/live-follow-stop.png) |

## 本机识别和耳机插话（2026-12-19）

练习页和设置胶囊共用进入时选择的语音模式。点麦克风开始，单次最多听 15 秒。系统提供中间结果时，字幕会随说话更新；只有最终结果能提交指令。

- **仅本机识别**：Android 12 及以上且系统提供端侧识别时默认选中。识别失败不会自动联网重试。系统报告支持不等于已安装中文语音包。可以继续用文字或按钮，也可以主动取消选中，改用可能联网的系统识别。任何模式下系统朗读都可能联网。
- **耳机插话**：Android 13 及以上，在本机识别模式下手动开启。系统报告单一有线耳机输出且本轮朗读开始后，额外在本机听一次，最多 8 秒。未检测到人声时随朗读结束；检测到人声或收到非空中间结果时先请求停播，再等这一句的最终结果。拔掉耳机、点停止或退出会取消监听。外放、蓝牙或无法确认路由时不自动开麦。
- **插话权限**：插话可以停止、询问状态或请求指引，不能直接修改开关。要操作开关，请再点麦克风说一次或使用按钮。背景人声也可能触发停播。

| 本机识别失败提示 | 点「指给我」后恢复指引 |
|---|---|
| <img src="screenshots/live-voice-error.png" width="200" alt="提示检查中文语音包，未转到联网识别"> | <img src="screenshots/live-voice-guide.png" width="200" alt="示例开关保持关闭，重新显示定位圈"> |

Android 14 模拟器验证了语音选项、授权、失败提示与手动恢复。用假引擎验证插话、朗读初始化失败、拔线、超时和退出：`./gradlew :app:testDebugUnitTest --tests '*LocalSpeechTest'`。尚未完成真机中文识别和耳机验收。

真机复测：安装中文离线语音包，接入有线耳机，选中两个选项，点麦克风问「深色主题在哪」。听到回答后插话「帮我打开」，检查朗读停止、示例保持关闭，并提示再次点麦克风。再试拔线、静默和外放，确认没有持续监听。用外部录音测量用户开口至实际停声的间隔；KBotLive 日志的 callbackMs 仅计回调内发出停播请求的耗时，不包含识别和音频硬件延迟。

## Android 14 模拟器实测

| 只读指引 | 点击前停止 | 再次执行并复核 |
|---|---|---|
| <img src="screenshots/live-guide.png" width="200" alt="圈出尚未打开的开关"> | <img src="screenshots/live-stop.png" width="200" alt="停止后开关保持关闭"> | <img src="screenshots/live-verified.png" width="200" alt="深色主题已打开并核实"> |

使用按钮在真实系统设置页验证了开启、关闭、切换主题重建窗口、点击前停止和返回退出。语音服务测试覆盖授权、前台运行和退出释放。模拟器关闭音频，识别成功和朗读路径用假引擎测试，真机语音仍需验收。复现单测：`./gradlew :core:test --tests '*LiveTest' :app:testDebugUnitTest --tests '*LiveInteractionTest'`。

## 本地实时会话与屏幕复核（2026-12-18）

`RealtimeSession` 给每次输入分配一次性编号。练习和设置胶囊都使用 `LocalRealtimeSession`，只接收未被替换、未被打断的最终指令。暂停后可继续，关闭后不可复用。该本地流程不建立网络长连接或上传视频；单独的云端通话入口见上文。

设置胶囊显示期间订阅设置窗口的变化信号，退出时恢复原订阅。`ScreenContextEngine` 只用递增序号唤醒检查；在点击前记录序号，合并突发事件，240 ms 未收到信号也会检查。两次读屏均确认同一位置、同一开关已达到目标才通过快速复核，协调器还会重新读取最终状态。超时或目标失效时不补点。其他手机工具仍走原有等待路径。

**本地回归记录**：同一 Android 14 只读模拟器、同一显示页，分别从浅色开始，用胶囊按钮依次开、关、开、关。取 `KBotLive` 日志同一轮 `VERIFYING` 到 `DONE` 的时间差，另从 `LOCATING` 算含取消窗口的总耗时。每版仅 4 次，不含语音、模型或界面绘制，不能外推到真机或语音对话。

| 版本 | 点击派发至完成（ms，依次四次） | 中位数 |
|---|---|---:|
| 946d07a | 1222、1223、1171、1169 | 1196.5 ms |
| 事件复核 | 879、722、730、830 | 780 ms |

保留 2500 ms 的取消窗口。复现时先确认前台为系统显示设置并露出深色主题开关；每轮先指引再切换，同时对比系统开关和胶囊文字。另在等待期间点停止，超过窗口后确认没有切换。自动化测试见 `RealtimeTest`、`LiveTest` 和 `LiveInteractionTest`。

### 通话测速口径

用 `adb logcat -s KBotLive` 观察每次连接的 `setupMs`（连接到收到配置确认）。以收到服务端语音结束事件为起点，`first_audio` 记录第一段有效音频到达，`first_write` 记录 AudioTrack 首次接收数据，`queueMs` 是两者之间的时间，包含本地暂停等待。被取消且未写入的回答不会产生 `first_write`。`barge=local_pause afterVadMs` 从连续命中的第一帧检测结果计到本地暂停返回，不含第一帧采集、检测前延迟和扬声器余音。这些计时不能代替外部录音测得的实际首音和停声延迟。

## 多模态/工具链契约（Mock 协议联调，真实云端未验收）

`ScreenContextProjector` 将无障碍节点投影成有界 UI 文本：不传 `modelText`、截图或编辑框值；对含已知支付、身份、认证、密码线索的界面 fail-closed，并对邮箱、手机号和 6 位数字做遮罩。屏幕共享同意是当前进程内一次性对象，可显式撤销。敏感线索检测不是完备的个人数据识别，不能代替系统级敏感窗口保护；该投影已接入可选屏幕共享通话路径，但目前只用 Mock 协议验证，尚未由真实云端模型验收视觉理解。

`ToolDispatchGate` 已接入可选屏幕共享通话，为模型工具调用执行名字 allowlist 和调用 ID 去重。页面有没有过期由 `SharedScreen` 判断：拿模型最近看到的那一屏（`SeenScreen`）和最新一屏比对要操作的控件，时钟、动画等无关变化不算；用户确认之后、动手之前再比对一次，并且整页文字和勾选状态要和弹出确认时一致（倒计时和时钟除外）；金额、收款人变了而按钮没变也不执行。页面有轮播、实时刷新等内容时，需要确认的操作可能一直被拒绝，要由用户自己点。取消活跃工具仍由会话持有的协程 Job 完成，不能把已派发的 Android 操作伪装为撤销。

`ReconnectPolicy` 为当前 Qwen WSS 通话执行有上限的网络/超时恢复，不重放音频或工具调用。P3 屏幕共享、P4 手机工具安全门和 P5 WSS 有界重连均已接入客户端路径，并有本地自动化覆盖；不代表真实百炼联调或真机端到端验收。

## Realtime Agent P3/P4/P5 验证范围（无真实云端 API）

- P3 屏幕共享是一次通话内显式开启的能力。开启后订阅无障碍变化，350 ms 合并后读取；独立 `NodeStore` 避免观察器覆盖手机工具正在使用的控件 ID。页面持续变化时摘要也会按节奏更新，内容没变不重发；JPEG 最多约 1 帧/秒、原始字节上限 190 KiB。WSS 的最新 JPEG 和 UI 摘要暂存到下一次语音轮次；WebRTC 在就绪后直接发送合规的屏幕帧，UI 摘要仍在说话时发送，挂断/重连时丢弃；服务端按音频 VAD 提交轮次。锁屏、无单一聚焦应用窗口、输入法遮挡、系统权限窗口、弹出的通知（收到后 10 秒内）、其他应用或 KBot 自己的悬浮内容、已知账户/支付/认证线索、含可编辑字段或可检测个人号码的页面不发送视觉帧。UI 过滤是启发式，不是通用 DLP；未被识别的敏感内容仍可能进入已授权的屏幕共享。关闭共享则既不发 UI/图像，也不向模型暴露任何手机工具。
- P4 仅在显式共享屏幕时开放现有 `PhoneTools`。参数先解析、按 allowlist 派发、核对目标控件和模型看到的是否一致，再经过敏感分类和确认门。有普通输入框的页面可以操作，但原有内容不发给模型；密码框所在页面仍然拒绝。支付/发送/删除等会在当前页面上弹出确认卡片，由用户逐次批准；未响应 45 秒按拒绝。用户插话会取消模型回答和尚未完成的工具协程；已进入 Android 系统的无障碍手势不承诺可撤销，结果不确定时要求先重新读屏，绝不自动重试。
- P5 两种通话均仅对网络断开/连接超时重连，指数退避带随机抖动（最多 6 次，等待封顶 8 秒）；鉴权和协议错误不循环重连。每次重连新建连接/音频设备并等待一份新的屏幕版本，不重放旧音频、图片、对话转录或工具调用；因此旧模型上下文不会恢复，用户可能需要重述上一句。内存回压上限为有界事件队列、工具参数 16,384 字符、工具结果 8,000 字符、图片 190 KiB。

核心协议用 MockWebServer 验证：session.update 配置、语音后图像/UI 轮次、function call 解码、同连接回传工具结果和 response.create、VAD 插话取消工具、敏感确认/控件变化/断网策略等。**这证明客户端工程路径，不证明百炼真实部署接受配置、模型确实调用工具、真实图像理解正确或真机时延达到指标。** 真实 API 与真机音频/跨 App 确认验收仍需后续联调。确认卡片用无障碍悬浮层直接显示在当前应用上，用户不用切回 KBot；等待期间锁屏按拒绝处理，页面变了则批准也不执行，需重新读屏。

**协议参考（核对日期：2026-12-20）**：阿里云百炼 [Qwen-Omni-Realtime WebSocket 接入](https://help.aliyun.com/zh/model-studio/omni-realtime-websocket-access)、[WebRTC 接入](https://help.aliyun.com/zh/model-studio/omni-realtime-webrtc-access)、[客户端事件](https://help.aliyun.com/zh/model-studio/client-events)、[服务端事件](https://help.aliyun.com/zh/model-studio/server-events)和 [API Key 防泄漏最佳实践](https://help.aliyun.com/zh/model-studio/api-key-leak-prevention)。实现使用 `session.update` 的 `audio.input/output.format`、`input_image_buffer.append`、`response.function_call_arguments.done`、`conversation.item.create(function_call_output)` 后接 `response.create`。模型/区域是否对具体业务空间开放仍需真实账号确认。


分层与验收见 [Realtime Provider Architecture ADR](architecture/realtime-provider.md)。本地验证不能代替真实账号权限、模型行为、真机回声与弱网验收。

### 本地验收复现（不需要云端账号）

- 根目录用 `./gradlew --no-parallel --max-workers=1 :core:test testDebugUnitTest assembleDebug :app:assembleDebugAndroidTest` 构建。另在 `server/realtime` 执行 `go test ./...`。
- 仅在一次性 Android 14 arm64 模拟器测试，使用 `-read-only -no-snapshot -audio none`，安装 debug APK 与 androidTest APK。给 KBot 录音权限，不接入主机麦克风。用 `adb -s <模拟器序号> shell am instrument -w -e class com.konglong.kbot.realtime.RtcLoopbackTest,com.konglong.kbot.realtime.LocalVadTest com.konglong.kbot.test/androidx.test.runner.AndroidJUnitRunner`。不访问外部信令，检查两个原生 Peer 的音频包计数、合成蓝色画面解码、工具请求与输出。不能据此推断真人对话时延或云端首音。
- 同命令单独运行 `com.konglong.kbot.realtime.ScreenBridgeTest`，在测试进程启动后 10 秒内在一次性模拟器上启用 KBot 无障碍（instrumentation 启动会重启目标进程，可能需要重新启用）。保持系统显示设置无遮挡，验证 UI 摘要、JPEG、真实 `read_screen`、重复请求和未声明工具拒绝。仅使用本地假模型，不修改主题，不采集真机内容。测试后关闭只读模拟器。
- 发布前还需配置真实网关与最小权限空间，分别验收两条传输、跨应用敏感操作、切网恢复、长通话、设备外放及真人插话。计时区分建连、模型首包和实际扬声器出声。
