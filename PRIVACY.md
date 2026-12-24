# 隐私说明

中文 · [English](#english)

kbot 没有自己的服务器，也不收集任何使用数据：没有统计、没有崩溃上报、没有广告。你的数据去哪儿，取决于你自己的配置。

## 数据留在哪儿

| 数据 | 存在哪 | 会不会离开手机 |
|---|---|---|
| 对话、bot、记忆、技能、定时任务 | 手机本地数据库 | 只有发给模型时才会带上相关内容（见下一节） |
| 模型 API Key | 手机本地，用 Android Keystore 加密 | 只发给对应的模型服务商做鉴权，不写日志 |
| 屏幕内容和截图 | 只在任务运行时临时读取 | 会发给模型（见下一节） |

## 什么会发给模型服务商

bot 工作时，kbot 会把这些内容发给**你在设置里配置的模型服务商**（例如 Anthropic，或你填的 OpenAI 兼容接口）：

- 你发的消息和图片；
- bot 操作手机时读到的屏幕文字和截图——屏幕上有什么就可能发出去什么，包括别的 App 里的聊天、订单、通知等；
- 这个 bot 用到的记忆和技能；
- 如果你建了「收到某个 App 的通知时触发」的定时任务：只有匹配到的那个 App 的通知标题和正文会被读取，并作为任务内容交给 bot。

为了更快更省，kbot 会请支持的服务商短时间缓存提示词（人设、记忆、对话和屏幕文字，Claude 默认约 5 分钟）；有些服务商会自动缓存，时间由它们决定。用 OpenAI 官方接口或「OpenAI」这一家的中转时，可能还会带一个由会话编号算出的匿名标识，看不出你是谁。选「OpenAI」这一家时，kbot 会要求它不要保存对话（`store=false`）；模型返回的加密推理内容会和对话一起存在手机上，继续对话时发回给 OpenAI。

这些数据怎么被保存和使用，由模型服务商的隐私政策决定。处理敏感内容前，请先看清你所用服务商的条款。

## 其他

- **KBot Live 云端通话（可选）**：只有在单独选择「开始云端通话」并接通后，才持续将麦克风音频发给阿里云百炼（北京）进行对话，可能产生费用。本地人声检测只用于尽早暂停手机扬声器，不会停止上行音频；云端处理仍适用服务商政策。默认该通话仅发送语音，不开放手机工具。用户在拨号前另行开启屏幕共享后，UI 摘要和限频画面（WSS 发送 JPEG，WebRTC 使用视频轨道）会发送给百炼，并开放手机读屏/操作工具；检测到已知敏感线索、个人号码、输入框、弹出的通知或悬浮内容时不发送画面；已知敏感页面和密码框页面还会拒绝工具读取；普通输入框所在页面可以操作，但框里原有的内容不发送。过滤并非完备 DLP。敏感手机操作会在当前页面弹出卡片逐次确认。如配置自托管网关，自动取密钥和 WebRTC 模式会向界面显示的网关发送空间 ID 及访问码；WebRTC 还会通过网关交换含网络地址的 SDP。访问码只在本次通话使用。应用不将本次输入的 `st-` 临时密钥、录音或通话内容写入本地存储。点挂断或通知中的「退出 Live」停止会话；切到后台不会自动挂断。
- **KBot Live 试用版**：练习页只使用内存中的示例。打开显示设置后，Live 通过无障碍服务在本地定位和复核深色主题开关，定位后可按页面变化跟随 30 秒，不截屏、不向模型发送内容。点麦克风或「说话」开始一次识别。「仅本机识别」失败不自动联网重试。主动开启「耳机插话」后，在有线耳机朗读回复时可额外在本机听一句（最多 8 秒），这句不能直接修改开关。普通系统识别与各模式的系统朗读可能联网。关闭胶囊、离开设置、锁屏或达到 5 分钟时限会结束会话。

- **语音模式**用的是手机系统自带的语音识别和朗读服务；录音是否离开手机，取决于你的系统和识别服务的设置。
- **电脑端遥控**默认关闭。打开后，同一个 Wi-Fi 里输入了配对码的浏览器能看到你的对话、让 bot 操作手机；付款、发消息这类敏感操作只能在手机上同意，网页上只能拒绝。配对码 5 分钟过期，配对过的浏览器 30 天不用就要重新配对。连接走局域网，不经过任何外部服务器，目前没有加密，只在可信的网络里打开。
- **无线调试（shell 权限）**只在你主动配对后使用，用于在后台虚拟屏里操作和注入输入。

## 使用风险

kbot 会替你点击、输入、打开 App。付款、发消息、删除这类敏感操作会先请你确认，但模型仍然可能看错、点错。请在你能承担后果的场景里使用；不要在无人看管时让它处理钱和重要账号。部分 App 的用户协议不允许自动化操作，使用前请自行确认，由此产生的后果由使用者自己承担。

---

## English

kbot has no servers of its own and collects no usage data: no analytics, no crash reporting, no ads.

- Conversations, bots, memories, skills and automations stay in a local database on the phone. API keys are encrypted with Android Keystore and are sent only to the matching model provider.
- While a bot works, kbot sends your messages and images, the screen text and screenshots it reads (whatever is on screen, including other apps), and the bot's memories and skills to **the model provider you configured**. For notification-triggered automations, only the title and text of matching apps' notifications are read and handed to the bot. To save time and cost, kbot asks supporting providers to cache the prompt briefly (persona, memories, conversation and screen text; about 5 minutes by default on Claude), and some providers cache automatically. Requests to OpenAI's own API, or through a relay configured under the "OpenAI" provider, may also carry an anonymous per-conversation identifier. With the "OpenAI" provider, kbot asks OpenAI not to store the conversation (`store=false`); encrypted reasoning returned by the model is kept on the phone with the conversation and sent back to OpenAI when it continues. The provider's own privacy policy governs that data.
- Optional KBot Live cloud calls continuously send microphone audio to Alibaba Cloud Model Studio (Beijing) after you explicitly start a call and it connects. Charges may apply. Local voice activity detection can pause phone playback but does not stop microphone audio from streaming to the provider. By default only voice is sent and phone tools are unavailable. Only after separately enabling “Share current screen”, UI summaries and rate-limited images (JPEG over WSS, video track over WebRTC) are sent to Model Studio and existing phone tools are exposed. No image is sent while known sensitive signals, personal numbers, input fields, pop-up notifications or floating windows are detected. Phone tools also refuse known sensitive pages and pages with password fields; on pages with ordinary input fields they can act, but existing field contents are not sent. This heuristic is not complete DLP. Sensitive actions such as sending, payment and deletion ask for confirmation each time, on a card shown over the current page. Managed WSS and WebRTC send the workspace ID and in-memory access code to the displayed self-hosted gateway. WebRTC also exchanges SDP, which can contain network addresses, through that gateway. The app does not persist the temporary `st-` call token, recording or conversation; provider policies govern cloud processing. Tap Hang up or “Exit Live” in the foreground notification to stop; sending continues in the background until then.
- KBot Live practice runs in memory. In Android Settings, Live checks the dark theme switch locally via accessibility and follows it for up to 30 seconds after guidance, without screenshots or model calls. Tap the microphone to start recognition. On-device mode never retries online. If you enable headset interruption, Live may listen locally for one additional utterance (up to 8 seconds) during a wired-headset reply. That utterance cannot change the switch. Standard system recognition and text-to-speech in any mode may use the network.
- Voice mode uses the system speech recognizer and text-to-speech. The desktop remote is off by default; when on, any browser on the same Wi-Fi that enters the pairing code can see conversations and drive the phone, over plain HTTP on the local network. Sensitive actions can only be approved on the phone; the pairing code expires after 5 minutes and a paired browser must pair again after 30 days without use. Wireless-debugging shell access is used only after you pair it yourself.
- kbot taps and types for you. Sensitive actions ask first, but the model can still misread the screen. Some apps forbid automation in their terms; you are responsible for how you use it.
