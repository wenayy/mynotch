<p align="center"><img src="docs/icon.png" width="128" alt="MyNotch icon"></p>

<h1 align="center">MyNotch</h1>

<p align="center">
<b>Your MacBook notch, turned into a command center.</b><br>
Your Android phone's calls and messages, live Claude Code &amp; Codex limits, music, clipboard, files and more, one hover away.
</p>

<p align="center">
<a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wenayy/mynotch?style=flat-square&color=D97757" alt="release"></a>
<img src="https://img.shields.io/badge/macOS-14%2B-black?style=flat-square" alt="macOS 14+">
<img src="https://img.shields.io/badge/Apple%20Silicon-native-black?style=flat-square" alt="Apple Silicon">
<img src="https://img.shields.io/badge/Android-8%2B-black?style=flat-square" alt="Android 8+">
<img src="https://img.shields.io/badge/license-MIT-green?style=flat-square" alt="MIT">
</p>

<p align="center"><img src="docs/home.png" width="760" alt="MyNotch home"></p>

---

MyNotch is two apps that work together: one for the Mac, and an optional one for your Android phone. No account, no subscription.

## Install

### On the Mac

1. Get **`MyNotch.dmg`** from the [latest release](../../releases/latest), open it and drag **MyNotch** into **Applications**.
2. The first time, macOS says it can't verify the developer, because the app isn't notarized by Apple. Open **System Settings → Privacy & Security** and click **Open Anyway**.
3. Move your pointer to the notch.

Needs macOS 14 or later and an Apple Silicon Mac. Macs without a notch get a drawn one.

### On an Android phone (optional)

1. On the Mac, open the notch and click the **Phone** tab. A code appears.
2. Scan it with the phone's camera. The page that opens has the app: download it and install it.
3. Go back to that page and tap **Connect this phone**, then allow what you want to use. Every permission is explained, and you can say no to any of them.

You do this once. After that the phone reconnects by itself, also after a restart or when the hotspot gives the Mac a new address.

Phone and Mac have to be on the same Wi-Fi, or the Mac on the phone's hotspot. Needs Android 8 or later.

<details><summary><b>"App blocked to protect your device"</b></summary>

In some countries, India included, Google Play Protect blocks every app from a browser that asks to read notifications, whoever made it ([Google's explanation](https://developers.google.com/android/play-protect/warning-dev-guidance)). Don't switch Play Protect off. Install over USB instead:

1. On the phone: Settings → About phone → tap **Build number** seven times, then turn on **USB debugging** in Developer options.
2. Connect the cable and run `adb install mynotch.apk`, or `./scripts/android.sh install` in this project.
3. Turn USB debugging off again when you're done.
</details>

**iPhone:** Apple doesn't let apps read calls or notifications. You can still move files and text through a page in the browser. It's off by default, because a browser can't encrypt this. See [Security](#security).

## Features

### ✳︎ AI usage — Claude Code & Codex
<img src="docs/ai.png" width="760" alt="AI usage">

- **Real plan limits**, not estimates: Claude's 5-hour session % and weekly %, with reset times (the same numbers `/usage` shows).
- **Pace forecast** — "at this pace you'll hit the limit ~4:24 PM".
- **Codex limits** through the official `codex app-server`, including free resets.
- Tokens today, this window, messages, tool calls, 7-day trend, 14-day chart, streak heatmap, per-project breakdown.
- **Live sessions** — see which agents are working, idle or waiting for you; click to jump to the terminal.
- **Closed-notch live activity** — the Claude spark spins with your session % while an agent works, and turns yellow when it needs you.
- Banners when an agent **finishes**, **needs input**, or you cross **80%** of your session.

### 📱 Your Android phone
<img src="docs/phone.png" width="760" alt="Phone tab with messages from the phone">

**Calls.** See who's calling and answer, decline or hang up from the notch, for normal calls and for apps like WhatsApp. The Mac rings with a macOS ringtone or your own song and pauses your music. You talk on the phone or its headset. Can't talk? Decline with a text.

**Notifications.** Messages pop up in the notch, also when the phone is on Do Not Disturb. Reply, use their buttons, or clear them on both at once. Pause them for an hour or until morning.

**Files, both ways, up to 2 GB each.** On the phone, share to MyNotch from any app. On the Mac, drag onto the notch and drop on Phone: they land in the phone's Downloads.

**Texts and clipboard.** Write a text message on the Mac and your phone's SIM sends it. Copy on one, paste on the other.

**Find my phone, find my Mac.** Each can make the other ring.

The buttons in the Phone tab:

| Button | What it does |
|---|---|
| **Pencil** | Write a text message |
| **Bell** | Find my phone: rings the phone out loud, even on silent |
| **Arrow** | Sends files, or what you last copied, to the phone |
| **Clear all** | Clears the notifications on the Mac and the phone |
| **Apps** | Choose which apps pop up |
| **⋯** | Pause alerts, connect another phone, forget this one |

The ⋯ on a notification first lists that app's own buttons (Mark as read, Mute…), then asks which of its notifications may pop up:

| Choice | What happens |
|---|---|
| **Important ones** | Messages, missed calls and reminders pop up. The rest waits in the list. This is the default |
| **All of them** | Everything from that app pops up |
| **None, just list them here** | Nothing pops up, but you can look them up in the Phone tab |
| **Block** | Nothing from that app leaves the phone |

### 🗂 Everything else

| Tool | What it does |
|---|---|
| **Home** | Clock, next meeting, mini player, AI rings, your dock |
| **Apps** | Pinned apps, folders, files and sites. Drop files on an app icon to open them with it |
| **System** | CPU, memory, disk, network, battery health + cycles, local screen time. Warns when CPU or memory stays high |
| **Timers** | Pomodoro, multiple countdowns, lap stopwatch, hydration reminders |
| **Clipboard** | Grid with big previews, filters, multi-select, **Paste N into the app you were in**. Images paste into Claude Code / Codex as `[Image #N]`. Auto-cleans after 3 days |
| **Phone** | [Your Android phone](#-your-android-phone) in the notch: calls, messages, texts, files |
| **Shelf** | Drag files onto the notch from anywhere, drag them back out later. AirDrop zone |
| **Convert** | WebP/HEIC/PNG/JPG/… ⇄ JPG, PNG, HEIC, TIFF · images → PDF · PDF → images · merge PDFs · **DOCX, CSV, TXT, MD, RTF, HTML → PDF**. Everything lands in `Downloads/MyNotch Converted/` |
| **Notes** | Quick-thought box + notes. Press **⌃⌥J** anywhere to jot something down |
| **Now Playing** | Any player (Spotify, Music, YouTube in your browser) with artwork, scrubbing and **live lyrics**: the current line lights up in time with the song, and clicking a line jumps to it |
| **Weather · Search · Calendar · Converter · Sounds · Mirror** | Optional; turn them on in Settings › Tools |

<p align="center"><img src="docs/convert.png" width="760" alt="Convert"></p>

### ⌨️ Fast by design
- **Hover** the notch to open it; **hover a tab icon** to switch tools.
- **Drag tab icons** to reorder them.
- **Your own shortcut** — including two-step ones like `⌃N` then `O`.
- From the shortcut, the keyboard is yours: **← →** switch tools, **↓/Return** go in, **Esc** closes. On Notes, just start typing.
- Pin the notch open with the 📌 button.

### 🎨 Customizable
Themes (Midnight, Glass, Neon, Aurora), accent colors (including from album art), panel size, which tools show and in what order, every live activity, hover/close delays, haptics, clipboard retention, and more.

## Automation

Anything that can open a URL can talk to the notch:

```sh
open -g "mynotch://open?tool=ai"
open -g "mynotch://task?state=done&title=Build&seconds=134"   # banner when a build finishes
open -g "mynotch://task?state=failed&title=Tests"
open -g "mynotch://peek?title=Deployed&symbol=rocket.fill"
open -g "mynotch://convert?file=/path/a.png&to=pdf&run=1"
open -g "mynotch://ticker?text=On%20a%20call"
```

## Security

**Where your data goes.** Calls, notifications, texts, files and copied text go straight from your phone to your Mac over your own Wi-Fi or hotspot. They never pass through a server, and there are no accounts, analytics or telemetry.

**One small server is involved.** Your Mac's address changes when a hotspot restarts, so a Cloudflare Worker ([`link/`](link/worker.js)) remembers the current one, something like `192.168.1.7`. That's how the phone finds the Mac again without a new scan. It also serves the pairing page and the app download. Like any website, it can see the internet address of whoever asks. It never gets your messages, files or keys.

**What protects the connection:**
- The code on screen works once and expires. It's only used to agree on a new key that never leaves your two devices (ECDH P-256).
- Everything between the two apps is encrypted and tamper-proof (AES-256-GCM), files included. Recorded messages can't be played back later.
- The Mac listens to one phone at a time. A new one can only join with a code from the Mac's screen, and the Mac tells you.
- Files that arrive are marked like downloads, so macOS checks them before they can run.

**What protects your money:**
- **Codes and OTPs stay on the phone.** The app recognises login and bank codes and sends "Code hidden" instead. This is on by default. It's a filter, so it can miss an unusual message: for full certainty, set your bank and payment apps to **Block**.
- **Your Mac can't quietly text strangers.** Banks and UPI apps accept a text from your SIM as proof that it's you. So a text to anyone outside your contacts needs a tap on the phone, and short service numbers are refused.
- MyNotch never sees your UPI PIN, card or bank password.

**What it can't protect against:**
- Someone using your unlocked Mac or phone, or malware on either of them. They see what you see.
- Someone who scans the code on your screen before you do. If the Mac reports a phone you don't know, choose **⋯ → Forget this phone**.
- The browser page, if you switch it on. It has no encryption of its own, so anyone with the Wi-Fi password could read what goes through it.
- Neither app is signed through Apple or Google Play. Only install them from this repository.

Found a hole? Please open an issue asking for a private contact, without the details.

**On the Mac itself,** MyNotch reads the files Claude Code and Codex already keep (`~/.claude`, `~/.codex`) and calls only Anthropic's usage endpoint (with the token Claude Code already stores), Open-Meteo for weather, frankfurter.dev for currency rates and [LRCLIB](https://lrclib.net) for lyrics, if you use those tools. Lyrics are looked up only while the Now Playing tab is open, by song name, artist and length. For web videos it asks first, and you can turn it off in Settings.

## Permissions (all optional)

**Mac**

| Permission | Used for |
|---|---|
| Accessibility | Auto-paste from the clipboard; replacing the system volume/brightness HUD |
| Calendar | Agenda and meeting join buttons |
| Location | Local weather (or type a city) |
| Camera | Mirror tool, only while it's open |
| Local network | Talking to your phone |

**Phone**

| Permission | Used for |
|---|---|
| Notification access | Showing notifications and app calls on the Mac |
| Phone | Seeing, answering and declining normal calls |
| Text messages | Sending the texts you write on the Mac. It never reads your texts |
| Contacts | Finding people by name, and knowing who you may text without a tap |
| Photos | Only if you want new screenshots sent by themselves |
| Appear on top | Opening the call screen when you answer an app's call from the Mac |
| Unrestricted battery | Staying connected while the phone sleeps |

## Build from source

Only Xcode **Command Line Tools** are needed (Swift 5.10+).

```sh
git clone https://github.com/wenayy/mynotch.git
cd mynotch
./scripts/build.sh install      # builds MyNotch.app, installs to /Applications and launches
./scripts/package.sh            # builds build/MyNotch.dmg
./scripts/android.sh install    # builds the phone app and installs it over USB (needs the Android SDK and Java 17)
```

The phone app is signed with the key on the computer that builds it, and Android only updates an app signed with the same key. To move from one build to another person's, uninstall first.

To run your own address server: `cd link && npx wrangler deploy`, then change the address in `PhoneDrop.swift` and `Pairing.java`.

### How it works
- **Notch window** — a non-activating `NSPanel` above the menu bar, sized from `safeAreaInsets` / `auxiliaryTopLeftArea`; mouse monitors toggle `ignoresMouseEvents` so clicks pass through everywhere else.
- **Now Playing** — since macOS 15.4 MediaRemote only answers Apple-signed processes, so a tiny bridge (`Bridge/MediaBridge.m`) runs inside `/usr/bin/perl` and streams JSON.
- **Claude** — `api.anthropic.com/api/oauth/usage` + live status from `~/.claude/sessions` + an incremental memory-mapped parser over `~/.claude/projects/**/*.jsonl`.
- **Phone** — `PhoneSeal.swift` and `Wire.java` are the two halves of the encryption; the phone keeps one request waiting at the Mac, so commands arrive at once without polling.
- **Codex** — `codex app-server` JSON-RPC (`account/rateLimits/read`), falling back to session logs.

## Roadmap
- Signed & notarized builds, auto-update, the phone app on Google Play
- Intel / universal build
- More agents (Gemini CLI, Cursor…)

Issues and PRs welcome.

## Credits
Inspired by [boring.notch](https://github.com/TheBoredTeam/boring.notch), Notchix and NotchBuddy. Usage-endpoint research thanks to [CodexBar](https://github.com/steipete/CodexBar).

## License
[MIT](LICENSE)
