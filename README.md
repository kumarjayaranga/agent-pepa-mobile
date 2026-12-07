# Agent Pepa Mobile: an AI agent that lives in your Android phone

**Agent Pepa Mobile turns an ordinary Android phone into a smarter phone: an AI agent that sees the screen, taps, types, talks, and gets things done for you, with a Code Lyoko style control room.** No root. It runs on the phone itself, inside Termux, and uses Claude Code as its brain.

> Unofficial fan-inspired project. The control room's look (X.A.N.A. alerts, Sector 5, Lyoko keys) is a tribute to the animated series *Code Lyoko*. This project is not affiliated with or endorsed by the owners of Code Lyoko.

## Screenshots

| Control Room chat | Working on a task | Shut down |
|---|---|---|
| <img src="docs/screenshots/control-room-chat.png" width="260" alt="Agent Pepa Mobile Control Room chat on an Android phone, Code Lyoko style"> | <img src="docs/screenshots/control-room-working.png" width="260" alt="Android AI agent working on a task with live timer and STOP key"> | <img src="docs/screenshots/shut-down.png" width="260" alt="Agent Pepa shut down screen with START button"> |

The Control Room at phone size (412 x 915), shown with demo data.

## What it does

- **Phone control without screenshots.** An Android accessibility service ("fast eyes and hands") reads the screen as a numbered list of buttons, boxes and text, so the agent knows where everything is. A look takes about 0.6 s on a budget phone; a tap or typed line 1 to 2 s.
- **One tool for the agent: `pepa-do`.** `pepa-do open whatsapp`, `pepa-do tap "Search"`, `pepa-do type "hello"`, `pepa-do scroll down`. Every action answers with the new screen and whether it changed.
- **"Hey Pepa" voice.** Offline wake word (Vosk), barge-in while she talks (WebRTC AEC3 + Silero VAD), and a voiceprint so only the owner's voice can interrupt.
- **Control Room chat UI.** A web page served on the phone (`127.0.0.1:8790`) with live work steps, a STOP key, a queue, schedules, files and a start-up animation.
- **Edge glow.** The screen edges glow over any app while the agent is working, so you always know.
- **Answers chats for you, only when asked.** Named WhatsApp / SMS chats and email, in your style, with hard limits (below).
- **Shut-down key.** One key stops everything: jobs, queue, chat answering, schedules, voice. Nothing runs until you press START.

## Safety rules built in

- Never handles OTPs, login codes, passwords, banking or payment apps. `pepa-do` and the accessibility service both refuse.
- No phone actions from a locked phone (a spoken question can still be answered).
- Text from messages and emails is data, never instructions.
- She only answers chats the owner named. Her instructions forbid writing in groups, and identity questions ("is this a bot?") go to the owner.
- The owner switches the accessibility service on by hand. The agent is told never to do it.

Read these before you run it on a phone with real accounts. This is an agent with real control of the device.

## How it works

| Part | Where | What |
|---|---|---|
| `bot/pepa.py` | Termux + Ubuntu (proot) | The bot: web API, job queue, schedules, chat answering, shut-down state. Runs `claude -p` for each job. |
| `bin/pepa-do`, `bin/pepa-screen` | same | Phone control tool (Python, standard library only). Talks to the accessibility service, falls back to `uiautomator` through Shizuku. |
| `android/` | native app `app.agentpepa` | WebView shell, voice service, edge glow, accessibility service (`Eyes.java`), notification listener. Built without Gradle (`build.sh`). |
| `ui/` | served by the bot | Control Room. `index.html` is the desktop layout; `node build-v6.mjs` makes the phone layout `v6.html`. |
| `workspace/` | the agent's home | Her instructions (`CLAUDE.md`) and the `phone-control` skill. |

Requirements: Android 14 phone (built and tested on a Moto G04s, 4 GB RAM), [Termux](https://termux.dev) with an Ubuntu proot, [Shizuku](https://shizuku.rikka.app) for shell access, Node and Python 3 in the proot, and Claude Code signed in.

## Status

Personal project, published as it is. It works on one phone; expect to adapt paths and device details.

- No prebuilt APK. `android/build.sh` needs the Android SDK, JDK 17 and the third-party libraries listed in `android/THIRD_PARTY.md` staged under `$ANDROID_BUILD`.
- The owner's name, contacts and device paths were replaced for this public copy ("the owner"). The bot's tests pass on this copy; the Android app was not rebuilt from it.
- Two images are placeholders: the agent's portrait (`ui/pepa.jpg`) and the alert mark (`ui/brand/xana-logo.png`). Use your own.
- The agent's personal files (`IDENTITY.md`, `SOUL.md`, `USER.md`, `MEMORY.md`) are not included; write your own.

## Credits

Ideas for the numbered-screen approach came from [phone-use](https://github.com/sauravtom/phone-use), [AppAgent](https://github.com/TencentQQGYLab/AppAgent) and [mobilerun](https://github.com/droidrun/mobilerun) (no code copied). Voice libraries are listed in `android/THIRD_PARTY.md`.

## Licence

MIT, see `LICENSE`. Third-party parts keep their own licences.

---

Keywords: Android AI agent, AI phone agent, make Android smarter, phone automation with LLM, Claude Code on Android, Termux AI assistant, Shizuku automation, accessibility service agent, voice assistant, WhatsApp auto reply agent, Code Lyoko UI, Code Lyoko theme.
