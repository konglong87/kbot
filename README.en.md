<div align="center">

# kbot

**A crew of hands-on bots living on your phone.** They chat with you — and get things done on your phone.

<img src="docs/badges/version.svg" alt="version 0.2.0"> <img src="docs/badges/android.svg" alt="Android 11+"> <img src="docs/badges/kotlin.svg" alt="Kotlin 2.1"> <img src="docs/badges/compose.svg" alt="Jetpack Compose"> <img src="docs/badges/models.svg" alt="Claude · OpenAI-compatible"> <img src="docs/badges/tests.svg" alt="600+ tests">

[中文](README.md) · English

<img src="docs/screenshots/01-home.png" width="200"> <img src="docs/screenshots/02-chat-running.png" width="200"> <img src="docs/screenshots/03-main-screen.png" width="200"> <img src="docs/screenshots/04-virtual-result.png" width="200">

</div>

## What it does

- 🎭 **Bots with personalities** — name, avatar, persona and tone are all yours to shape; ships with a phone butler, a sharp-tongued editor and a late-night octopus.
- 🧵 **Parallel tasks** — every conversation is its own session with a state; pin, archive, search.
- 📱 **Operates your phone** — reads the screen, taps, types, swipes, opens apps; asks before paying, sending messages and the like.
- 🪟 **Background virtual screen** — a bot works on an invisible display while you keep using your phone.
- 🧠 **Memory & skills** — remembers your preferences; follows reusable how-tos you attach.
- ⏰ **Reaches out first** — runs on a schedule, on a matching notification or when another task finishes, then notifies you.
- 🫧 **Floating bubble & task board** — check progress, stop, confirm, or say something to a bot from anywhere.
- 🎙️ **Voice mode** — hands-free, full-screen conversation.
- **[KBot Live (experimental)](docs/live.md)** — practise "show me → do it for me → stop", or toggle the dark theme on Android's display settings by voice. Experimental cloud calls support WSS, a [self-hosted gateway](server/realtime/README.md) and WebRTC, with separately enabled screen sharing. Not yet verified against the real service or on physical phones.
- 💻 **Remote control** — drive it from a browser on the same Wi‑Fi.
- 🔀 **Several providers with fallback** — Claude, OpenAI (GPT / Codex) and OpenAI-compatible APIs; switches to a backup model when the primary fails.

## Screenshots

| My bots | Character card | Attach skills | Memory |
|:-:|:-:|:-:|:-:|
| <img src="docs/screenshots/06-bots.png" width="180"> | <img src="docs/screenshots/07-character-card.png" width="180"> | <img src="docs/screenshots/08-card-skills.png" width="180"> | <img src="docs/screenshots/09-memory.png" width="180"> |
| **Skills** | **Scheduled tasks** | **Done notification** | **Inside the virtual screen** |
| <img src="docs/screenshots/10-skills.png" width="180"> | <img src="docs/screenshots/11-automations.png" width="180"> | <img src="docs/screenshots/12-notification.png" width="180"> | <img src="docs/screenshots/05-virtual-display.png" width="180"> |
| **Task board** | **Floating bubble** | **Voice mode** | **Remote control** |
| <img src="docs/screenshots/13-dashboard.png" width="180"> | <img src="docs/screenshots/14-bubble.png" width="180"> | <img src="docs/screenshots/15-voice.png" width="180"> | <img src="docs/screenshots/16-remote.png" width="180"> |

**Remote control**: pair a browser on the same Wi‑Fi to chat, send tasks and watch the board — including a live view of the background virtual screen.

<img src="docs/screenshots/17-web-chat.png" width="49%"> <img src="docs/screenshots/18-web-board.png" width="49%">

<sub>Screenshots from an Android 14 emulator using the built-in demo model. The UI is in Chinese.</sub>

## Quick start

1. Build from source and install (Android 11+): run `./scripts/check.sh` and install the apk from `app/build/outputs/apk/debug/`. No signed release yet.
2. In Settings, add an API key for one provider (or start with the demo model), then enable the phone-control permissions.
3. Start a conversation and ask 小满: 「打开设置，点「显示」，把「深色主题」打开」 (open Settings, tap Display, turn Dark theme on).

Virtual screen, remote control and fallback models: see **[Install & set up](docs/guide.en.md)**.

## Docs

- [Install & set up · FAQ](docs/guide.en.md)
- [Technical notes](docs/technical.en.md) · [Architecture (Chinese)](ARCHITECTURE.md) · [Remote protocol (Chinese)](remote/README.md)

## Roadmap

Next up: a Feishu bot entry point and real-device tuning.

## Privacy and safety

kbot has no servers of its own and collects no usage data; your keys stay encrypted on your phone — never uploaded, never logged. While a bot works, your messages and the screen content and screenshots it reads are sent to the model provider you configured. See [Privacy](PRIVACY.md).

kbot taps and types for you, and the model can still misread the screen; do not leave it unattended with money or important accounts. Some apps forbid automation in their terms — check before you use it.

Report security issues privately as described in [SECURITY.md](SECURITY.md).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[Apache-2.0](LICENSE)
