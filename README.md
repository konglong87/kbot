<div align="center">

# kbot

**手机上的一群会动手的 bot。** 陪你聊天，也替你在手机上把事办完。

<img src="docs/badges/version.svg" alt="version 0.2.0"> <img src="docs/badges/android.svg" alt="Android 11+"> <img src="docs/badges/kotlin.svg" alt="Kotlin 2.1"> <img src="docs/badges/compose.svg" alt="Jetpack Compose"> <img src="docs/badges/models.svg" alt="Claude · OpenAI-compatible"> <img src="docs/badges/tests.svg" alt="600+ tests">

中文 · [English](README.en.md)

<img src="docs/screenshots/01-home.png" width="200"> <img src="docs/screenshots/02-chat-running.png" width="200"> <img src="docs/screenshots/03-main-screen.png" width="200"> <img src="docs/screenshots/04-virtual-result.png" width="200">

</div>

## 它能做什么

- 🎭 **多个有性格的 bot**：名字、头像、人设、语气都能定制，自带手机管家、毒舌编辑、深夜章鱼。
- 🧵 **多条任务并行**：每个对话是独立的 session，有状态、可置顶、归档、搜索。
- 📱 **替你操作手机**：读屏、点击、输入、滑动、打开 App；付款、发消息这类操作先问你。
- 🪟 **后台虚拟屏**：bot 在一块看不见的屏上干活，你照常用手机。
- 🧠 **记忆和技能**：记住你的偏好；挂上技能，照着可复用的方法做事。
- ⏰ **主动找你**：到点、收到某类通知、任务跑完时自动去办，办完发通知。
- 🫧 **悬浮球和任务看板**：随时看进度、停止、确认，或者直接对 bot 说一句。
- 🎙️ **语音模式**：全屏免提对话。
- **[KBot Live 试用版](docs/live.md)**：从首页练习「指给我 → 帮我开 → 停止」，也可在 Android 显示设置中圈出并切换深色主题。实验性云端通话支持 WSS、[自托管网关](server/realtime/README.md)和 WebRTC，可单独授权屏幕共享；真实云端和真机表现待验证。
- 💻 **电脑端遥控**：同一 Wi‑Fi 下用浏览器看对话、发消息、管任务。
- 🔀 **多家模型，主备切换**：Claude、OpenAI（GPT / Codex）和 OpenAI 兼容接口，主模型出错自动换备用。

## 截图

| 我的 bot | 角色卡 | 挂技能 | 记忆 |
|:-:|:-:|:-:|:-:|
| <img src="docs/screenshots/06-bots.png" width="180"> | <img src="docs/screenshots/07-character-card.png" width="180"> | <img src="docs/screenshots/08-card-skills.png" width="180"> | <img src="docs/screenshots/09-memory.png" width="180"> |
| **技能** | **定时任务** | **办完来通知** | **后台虚拟屏里的画面** |
| <img src="docs/screenshots/10-skills.png" width="180"> | <img src="docs/screenshots/11-automations.png" width="180"> | <img src="docs/screenshots/12-notification.png" width="180"> | <img src="docs/screenshots/05-virtual-display.png" width="180"> |
| **任务看板** | **悬浮球** | **语音模式** | **电脑端遥控** |
| <img src="docs/screenshots/13-dashboard.png" width="180"> | <img src="docs/screenshots/14-bubble.png" width="180"> | <img src="docs/screenshots/15-voice.png" width="180"> | <img src="docs/screenshots/16-remote.png" width="180"> |

**电脑端遥控**：同一 Wi‑Fi 下用浏览器配对后，看对话、发消息、管任务，后台虚拟屏的画面实时可见。

<img src="docs/screenshots/17-web-chat.png" width="49%"> <img src="docs/screenshots/18-web-board.png" width="49%">

<sub>截图来自 Android 14 模拟器，使用内置的演示模型。</sub>

## 快速开始

1. 从源码打包并安装（Android 11+）：运行 `./scripts/check.sh`，装 `app/build/outputs/apk/debug/` 里的 apk。签名的正式包还没发布。
2. 「设置」里填一家模型的 Key（没有也可以先用演示模型），再打开「手机操作权限」。
3. 新建对话，对小满说：「打开设置，点「显示」，把「深色主题」打开」。

后台虚拟屏、电脑端遥控、备用模型等配置见 **[安装与配置](docs/guide.md)**。

## 文档

- [安装与配置 · 常见问题](docs/guide.md)
- [技术说明](docs/technical.md) · [架构](ARCHITECTURE.md) · [电脑端遥控协议](remote/README.md)

## 路线图

接下来：飞书机器人入口、真机适配。

## 隐私与安全

kbot 没有自己的服务器，不收集使用数据；密钥只加密保存在你的手机上，不上传、不写日志。bot 工作时，你的消息、它读到的屏幕内容和截图会发给你配置的模型服务商。详见 [隐私说明](PRIVACY.md)。

kbot 会替你点击和输入，模型仍可能看错、点错；不要在无人看管时让它处理钱和重要账号。部分 App 的用户协议不允许自动化操作，请自行确认。

发现安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。

## 参与贡献

见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 许可证

[Apache-2.0](LICENSE)
