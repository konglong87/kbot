# Technical notes

[中文](technical.md) · [Back to README](../README.en.md)

Module interfaces, data flow and threading are in [ARCHITECTURE.md](../ARCHITECTURE.md) (Chinese); the remote-control protocol is in [remote/README.md](../remote/README.md).

## Modules

| Module | What it does |
|---|---|
| `:core` | Pure Kotlin, unit-testable on a computer: agent loop, both model providers, model fallback, session runtime, tool protocol, display arbitration, screen compression, phone/memory/skill/schedule tools |
| `:data` | Room database (bots, sessions, messages, memories, skills, automations) with migrations and migration tests |
| `:device` | Accessibility screen reading, gestures, screenshots, floating progress bar, floating bubble, foreground service |
| `:shell` | Our own Wireless-debugging pairing (SPAKE2 + TLS) and adb protocol, shell commands, background virtual displays, auto-restore of Wireless debugging |
| `:automation` | Alarm-, notification- and task-triggered automations; proactive notifications |
| `:remote` | LAN HTTP/WebSocket server with a bundled web UI; pairing and token auth |
| `:app` | UI (Jetpack Compose), hand-written DI, navigation, Keystore-encrypted secrets, voice |

## Key design points

- **Bots and sessions are first-class.** A session has a state machine: idle, running, awaiting confirmation, completed, failed.
- **The agent loop runs on the phone**: call the model → run tools → feed results back. Step limit, stop-when-no-progress, exponential backoff for retryable errors (5 s start for rate limits and overload); old screenshots and old full-screen dumps are trimmed from the history sent to the model.
- **One tool protocol, three APIs**: Claude via the official Java SDK, OpenAI via Responses, and other services via Chat Completions, the last two with our own SSE parser; tool definitions are shared.
- **Automatic model fallback**: candidates are tried in order, a failing model cools down for a minute; if all fail, a retryable error is handed back to the loop's backoff.
- **Screens**: the main screen uses accessibility reading and gestures; background virtual displays are created by a small process running as shell (trusted, public, own focus), read through accessibility and driven by injected input. One session per display at a time; others queue.
- **Safety**: payments, sending messages, deleting, granting permissions, typing into password fields, etc. ask the user first; on-screen text is treated as data, never as instructions.
- **Privacy**: API keys and pairing keys stay on the phone, encrypted with the Keystore, never in the database or logs; the remote-control server is off by default, LAN-only, and stores only token hashes.

## Build & test

```bash
./scripts/check.sh
```

Runs all unit tests (about 600, including Robolectric and real-socket integration tests) and builds the debug APK. Every change must pass it before merging.

Live-model tests are skipped unless these environment variables are set (keys are read from the environment only, never committed):

```bash
KBOT_LIVE_BASE_URL=https://.../v1 KBOT_LIVE_API_KEY=... KBOT_LIVE_MODEL=glm-5.3 \
KBOT_LIVE_FALLBACK_MODEL=deepseek-flash \
  ./gradlew :core:test --tests '*LiveModelTest*' --rerun
```

They replace the phone with an in-memory fake Settings app and check streaming chat, operating the phone, memory and fallback.

## Device acceptance

Last run on an Android 14 emulator (waves 1–3): main-screen and virtual-screen tasks, upgrade migration, memory, skills, scheduled task firing and notifying, task board, floating bubble, voice screen, remote control (pairing, chat, board, revoke) and Wireless-debugging auto-restore all passed.

Not yet verified: real devices and Android 11–13, real speech recognition (the emulator has no microphone).
