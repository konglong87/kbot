# Install & set up

[中文](guide.md) · [Back to README](../README.en.md)

## Install

Requires Android 11 or later.

There is no signed release yet, so build from source:

1. Install JDK 17 and the Android SDK, then run `./scripts/check.sh` in the repository root.
2. Install the apk from `app/build/outputs/apk/debug/` on your phone and allow installing from unknown sources.

Signed releases will be published under [Releases](../../../releases). Uninstall the debug build before installing a signed one.

## 1. Models

kbot → Settings → Models:

| Option | What to fill in |
|---|---|
| Claude | API key; leave the base URL empty. Default model `claude-opus-5-5` |
| OpenAI (GPT / Codex) | An OpenAI Platform API key, billed by usage; leave the base URL empty. Default model `gpt-6.3-astra`; use any GPT or Codex model your account can access. Signing in with a ChatGPT account isn't supported yet |
| OpenAI-compatible | Base URL (up to `/v1`), API key, model name. Works with most hosted models |
| OpenRouter free route | Base URL `https://openrouter.ai/api/v1`, model `openrouter/free`, plus your own API key. A shared free pool: it may be rate-limited, and real-time voice is not guaranteed |
| Demo model | Nothing. Understands only sentences like "open Settings, tap 「显示」, turn 「深色主题」 on" — for a first look |

**Fallback models**: add one or more in order. When a bot's own model is rate-limited, overloaded, unavailable or not enabled, kbot switches to the next one and comes back after a one-minute cooldown. Fallbacks of the same provider reuse its URL and key — e.g. primary `glm-5.3`, fallback `deepseek-flash`.

Then open a bot under "My bots" and pick its model.

## 2. Phone-control permissions

Settings → Phone-control permissions:

- **Accessibility service**: turn on "kbot 手机操作" in system settings. Reading the screen, tapping and typing all go through it.
- **Notifications**: progress, results and confirmation requests reach you as notifications.

Only bots with "Operate phone" turned on in their character card will touch the phone.

Payments, sending messages, deleting and the like ask you first. After you approve, kbot looks at the screen again and does nothing if the page changed. When a bot is working on the main screen, stay in the target app and approve from the floating ball or the notification. Pages with carousels or live updates may keep failing this check; do those steps yourself.

## 3. Background virtual screen (optional)

Lets a bot work on an invisible screen instead of yours. It needs shell access through the built-in Wireless debugging; pair once:

1. Enable developer options: Settings → About phone → tap "Build number" 7 times.
2. Developer options → turn on Wireless debugging. In the dialog, **tick "Always allow on this network"** before tapping Allow.
3. kbot → Settings → Wireless debugging & virtual screen; allow notifications.
4. Back in Wireless debugging → "Pair device with pairing code". **Keep that dialog open**, pull down the notification shade and enter the 6-digit code in the "kbot 配对" notification.
5. Once it shows "connected" you're done. kbot reconnects by itself, and turns Wireless debugging back on when the system switches it off after a Wi‑Fi change or reboot.

Switch a conversation to "background virtual screen" from the chat's top-right corner.

## 4. Remote control from a computer (optional)

Settings → Remote control → turn it on, open the shown address in a browser on the same Wi‑Fi, and enter the 6-digit pairing code. Only enable it on networks you trust and turn it off afterwards; you can remove paired computers from the phone at any time.

## 5. Memory, skills, scheduled tasks

- **Memory**: turn on "Memory" in a character card and the bot remembers your preferences; edit them under "What it remembers".
- **Skills**: manage under Settings → Skills; tick the ones a bot should have in its character card. Built-in skills are read-only — duplicate one to change it.
- **Scheduled tasks**: Settings → Scheduled tasks, or just tell a bot "remind me to take my medicine every day at 8". Triggers: a time, a matching notification, or another task finishing. Without the exact-alarm permission a task may run a few minutes late; the page tells you.

## FAQ

**Virtual screen stopped working?** Check the status on the Wireless debugging page. If it says the system keeps turning it off, this Wi‑Fi isn't trusted for wireless debugging: turn it on once in developer options and tick "Always allow".

**Accessibility service turned itself off?** Some systems disable it after an app update, and some phone-cleaner apps change it too. Turn it back on in the permissions page.

**Same app on the main screen and a virtual screen?** Not possible — Android keeps a task on one display. kbot moves the app back when it opens it on the main screen.

**The bot says it's stuck?** After several identical steps with no change on screen it stops instead of tapping around. Tap "Continue" or rephrase.

**Rate-limited?** kbot backs off and retries, or switches straight to a fallback model if you configured one.
