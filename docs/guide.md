# Rodeai guide: every tab and setting

The app has three tabs at the bottom: **Chat**, **Tools** and **Settings**. **Models** opens from the top of Settings, and the **Log** from the top of Tools. The app keeps its own text short. This page has the full story: what each tab shows, what every setting does, and what happens behind it. For how the app is built, see [How it works](../README.md#how-it-works) in the README.

- [Chat](#chat)
- [Models](#models)
- [Tools](#tools)
- [Log](#log)
- [Settings](#settings)
- [What it remembers](#what-it-remembers)
- [Safety rules](#safety-rules)

---

## Chat

Type a request, or tap **Listen** and say your wake phrase ("Hey Companion" unless you change it in Settings › Models › Wake word). Everything runs on the phone; nothing you say is sent anywhere.

**Under each reply:**
- **Worked for N s · K steps ▾** folds open to show every step the model took: its thought (when *Think before acting* is on), the tool it used, the values it gave, how long the step took, and the full result. Failed steps are red.
- **Started replying in N s** is how long it took to begin writing.

**Allow / Don't cards.** When a step needs your OK, a card appears in the chat (and in the floating bubble). Some cards also offer **Always allow**, which stops asking about that tool. No answer in 2 minutes counts as no.

**"Reading its instructions…"** appears after the instructions change (an app update, a tool switched on or off). The model has to read them all again, which takes a minute or two on a phone. Otherwise it's ready about 10 seconds after opening, because the instructions come back from a saved copy.

**The ↓ button** jumps to the newest message. The chat only follows new text while you're at the bottom, so you can scroll up and read without being pulled down.

**Old steps are trimmed.** The model keeps every result from the current reply, but only a one-line summary of steps from older replies, so long chats stay fast.

---

## Models

Open it from the top of **Settings** (or **Get the model** in the chat when none is loaded). **‹ Back** returns to Settings.

### The brain

The model that decides what to say and which tool to use. The phone runs one at a time, because each fills about 6 GB of memory. Tap **Use** to switch. If there's just one, it's used by itself.

### Download the model

**Nemotron 3.5 Bolt E4B** from Hugging Face (about 6.2 GB), NVIDIA's Gemma 4 E4B trained further for tool use; Gemma 4 E4B (about 4.6 GB) is offered too. It's the model the app is built for, and it needs a phone with about 8 GB of memory or more. You only need Wi-Fi or data for the download; after that everything is offline.

- The download is pinned to one exact file and its hash is checked.
- Keep the app open while it downloads (the screen stays on). If it stops, it carries on from where it was.
- Google's original model can refuse some requests. "Abliterated" versions with refusals removed aren't offered in the app; you can add your own file (below). What a model will or won't do is your choice and your responsibility.

### Add your own model

Tap **Add a model file (.gguf)**, or copy a `.gguf` into `Internal storage/Harness/models`. It appears in the list; tap **Use**.

- Any GGUF chat model that has its own chat template works (Qwen, Llama, Mistral, Phi, Gemma…): the app talks to it in that template and reads its tool calls.
- Gemma 4 starts fastest, because only its instructions can be saved between starts.
- Small models (under about 2B) pick tools poorly.
- If a file crashes the app while loading, the app won't load it again by itself, so it can't get stuck in a crash loop.
- Copying into that folder needs **All files access**. The app only uses it for that folder and your notes.

### Feeling (voice)

- **Pauses and pacing** (on): slower and softer with longer pauses when sad, quicker and brighter when excited, when the reply carries a mood tag like `[sad]`. Works with every voice. The model isn't asked to write mood tags while its tools are on, because that made it pick tools worse.
- **Real sounds** (on): lets it sigh, laugh and take a breath where it fits. Only Supertonic voices can make those sounds, so the model is only told about them when a Supertonic voice is chosen.

### Voice: four small models

Hands-free voice uses four models, one section each. Each shows the one in use, the built-in ones (with a download button), and **Add your own** (pick an unpacked [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) model folder; the app copies it in and checks it's the right kind).

| Section | Job | Your own model folder needs |
|---|---|---|
| Wake word | Listens for your phrase. Tiny, always running while Listen is on. | a zipformer keyword spotter: `encoder`, `decoder`, `joiner` `.onnx` and `tokens.txt` |
| Speech detector | Notices when you start and stop talking | one `.onnx` file (Silero-style VAD) |
| Listening | Speech to text | transducer (Zipformer, Parakeet…): `encoder`, `decoder`, `joiner` `.onnx` and `tokens.txt`; Whisper: `encoder`, `decoder` `.onnx` and `tokens.txt`; SenseVoice: a folder with "sense" in its name, one `.onnx` and `tokens.txt` |
| Voice | Text to speech | Piper or VITS: one `.onnx`, `tokens.txt` (plus `espeak-ng-data`); Kokoro: `.onnx`, `voices.bin` and `tokens.txt` |

**Wake phrase:** type your own under Wake word (two words or more; one word wakes it by mistake too often). **Record my voice** has you say it 3 times; it checks it can hear you and adjusts to how you say it.

---

## Tools

### What it can reach

Each line lets the chat (and your tools) reach more of the phone. Set up only what you need; each shows **Ready** or a **Set up** button.

| Access | What it unlocks | How it's given |
|---|---|---|
| Contacts and calendar | `read_data`: find people by name, read events | Android permission |
| Files | `files`: list, read and write your storage | All files access |
| Screen control (experimental) | `screen` and `phone_button`: read the screen, tap, type, scroll, press back or home, open quick settings (off by default) | Android accessibility service |
| Shell (Shizuku) | `shell` and **Record**: Android shell commands, scripts and recording tools (on by default; needs Shizuku running) | the [Shizuku](https://github.com/RikkaApps/Shizuku) app |
| Termux | your tools that run bash, Python or curl in [Termux](https://f-droid.org/packages/com.termux/) | Termux permission and `allow-external-apps = true` |

### Your tools

Tools the chat made for you, or you made by hand. A tool is **steps in order**, each one a built-in tool (or another of your tools) with its values. Parts that change are `{blanks}` the chat fills in, like `{name}` or `{message}`.

**How the chat makes one.** Ask for something no tool does yet, like "call mom". The chat finds the app (`find_app`), looks inside it (`look_inside`), looks up what it needs (`read_data`), and tries it (`do`). When a way that took more than one step works, it saves it with `save_tool` and tells you the name, so next time it's one step. It can only save steps that already worked in the same chat.

Each tool card shows its steps in plain words, which app it uses, an on/off switch, **Ask first**, **Try**, **Edit** and **Delete**.

- A new tool is on, and asks you the first time it runs. Pick **Always allow** to stop asking.
- **Record** lets you show the app a job once by hand (through Shizuku, no accessibility needed). Name it, do the job, and tap the red Stop button — or **Stop** in the notification while inside Settings (Android hides floating buttons there). On the review screen, **Try it** runs the script against what changed on the phone and shows any approval question inline before you **Save**. Recorded calls become a `call` tool with a 3-second **Cancel** screen over any app; leaving that screen cancels.
- **New tool** asks the chat to make one from your words. You can watch it work in the chat.
- **Make one by hand** opens the step editor. One step per line, like:
  `read_data what=contacts find={name} one=true`
  `do action=dial target=tel:{step1}`
  `{step1}` is what step 1 gave back; `{today}` and `{now}` are the date and time.
- Older tools that run one link, intent, shell command or Termux command still work.

### Built-in tools

The few tools written in code that everything else is built from. Folded away by default.

| Tool | Does |
|---|---|
| `find_app` | Finds installed apps by what they do or their name |
| `look_inside` | Reads an app's manifest: the actions it accepts from other apps, its services, data it shares, its folders, and tools already saved for it |
| `do` | Opens an app, a link, `tel:`, `smsto:`, `geo:` (maps) or a settings page, or sends an app one of the actions it accepts, with text and extras. It never searches the web. |
| `read_data` | Contacts by name, calendar events, or any `content://` address |
| `screen` | Reads the screen as a numbered list; taps, types and scrolls by number |
| `phone_button` | Back, home, recent apps, notifications, quick settings, lock screen, screenshot |
| `phone` | Time and date, phone status (battery, internet, Wi-Fi…), volume, flashlight, music |
| `files` | List, read, write and delete files (off until you switch it on) |
| `notes` | Search your notes, save or forget a fact |
| `save_tool` | Saves steps that worked as one of your tools |
| `shell` | Android shell command or script with pipes, loops, variables and arrays (on by default; needs Shizuku) |

---

## Log

Open it with **Log** at the top of the **Tools** tab.


Every request, every tool the model or you ran (with what it was given and what it gave back), and every command, setting, file or note it changed, with the value before and after. Newest first, searchable, with filters **By chat**, **Changes** and **Problems**. Tap an entry for all of it.

- **Put back** on a setting change restores the old value (asked first, and logged too).
- **Save** exports the log; **Clear** deletes it from the phone for good (settings can't be put back from it after that).
- It keeps the newest 3,000 entries and never leaves the phone.

---

## Settings

Your choices stay saved. If it's listening when you change one, it restarts by itself (a few seconds).

### Appearance

Six themes, each with its own colours and font. **Terminal** is the default.

| Theme | Look | Font |
|---|---|---|
| Terminal | green on black, square corners | JetBrains Mono |
| GitHub Light | clean white and blue | the phone's own font |
| Catppuccin Latte | soft pastels on light grey | Atkinson Hyperlegible |
| Dracula | purple and pink on dark grey | Space Grotesk + Inter |
| Tokyo Night | soft blue on deep navy | Inter |
| Gruvbox | warm yellow and orange on brown, retro | Fraunces + Inter |

Colours come from each theme's published palette. **Text size** (small, medium, large) scales on top of the phone's own font size. **Match phone's light / dark** uses GitHub Light by day and Terminal at night; picking a theme turns it off. Fonts are bundled, so they work offline.

### Safety and openness

- **Turbo** (off by default): normally it asks before sending, paying, calling, raw taps and changing apps. Turn Turbo on to let it act right away when you ask; every action still shows under the reply and in the Log. Even with Turbo on it always asks before anything that can't be undone (deleting or overwriting files, deleting app data, uninstalling, unknown shell commands) and before sending anything out after it read the screen, a file or a note. See [Safety rules](#safety-rules).
- **Show where it touches** (on): draws a fading ring wherever it taps or types in another app. Needs screen control.

### Hands-free

Both are off at first. They work with **Listen**, which you tap once with the app open; after that it keeps listening with the screen off. It can't listen when the phone is switched off.

- **Rest until called**: after a quiet minute with the app closed, the model and voices are freed and only the wake word stays on. Say your wake phrase and it says "Initializing", loads everything, then asks what you need. You can also say it all at once: "Hey Jarvis, pause the music". When the job is done it rests again. If "Keep the model ready" is on, it doesn't rest.
- **Work while locked**: lets it change music, volume, the flashlight, Do Not Disturb, dark mode, silent mode and Bluetooth, and turn Wi-Fi on, while the phone is locked. Anyone near the phone could ask for these. Opening apps, messages, files and everything else still wait until you unlock.

When a spoken request was something to do and it worked, it only says "Done". The chat keeps the full reply.

### Speed

- **Keep the model ready** (off): phones like Xiaomi close or slow down the app soon after you switch away, so it loads the model again (about 10 seconds). With this on it stays loaded and answers at once, with a notification showing. The cost: the model's memory (about 6 GB) stays in use.
- **Think before acting** (off): the model works out its steps before each tool call and answer, and its thinking shows in the steps under the reply. In the PC test it got a few more multi-step jobs right (8 of 9 vs 7 of 9) but more simple requests wrong (83% vs 91%) and took about 3 times as long. Switching it makes the model read its instructions once more (a minute or two). Gemma 4 only.

### Screen control

Lets it read the screen and tap, type and scroll in other apps, and shows the floating bubble. It's an Android accessibility service; nothing it reads leaves the phone.

- If Android says the setting is restricted (sideloaded apps on Android 13+): **App info** > ⋮ (top right) > **Allow restricted settings**, then try again.
- **Floating bubble** (on): a small bubble over other apps that opens a chat panel. A request from the bubble includes the screen you're looking at. Shows only while screen control is on, never on the lock screen.

### Shizuku

[Shizuku](https://github.com/RikkaApps/Shizuku) is a free app that gives apps you approve the same access a computer has over USB debugging (adb), with no root. It's optional. Here it powers the `shell` tool and tools the chat makes with it, so switching Wi-Fi or Do Not Disturb or closing an app takes one command. Screen control can reach the same switches without Shizuku, by tapping them.

- Install it, start it with Wireless debugging (or USB), then tap **Allow Rodeai** here and Allow in Shizuku's question.
- It stops when the phone restarts; open it and start it again.
- On Xiaomi / HyperOS also turn on *Developer options > USB debugging (Security settings)*.
- On Android 17 use a Shizuku fork such as thedjchi's.
- Every app you allow in Shizuku gets that power, so only allow apps you trust. Rooted phones can use [Sui](https://github.com/RikkaApps/Sui) instead.

### What it remembers and Save chats

The memory note is shown here: see, delete or edit its lines. **Save chats** (on) keeps each chat as a text file on the phone so it can recall earlier chats ("what did I ask about the battery this morning?"). See [What it remembers](#what-it-remembers).

### Reset to default

Puts every setting back as it was at install: switches, voice choices and developer settings, including edited instructions. Your models, notes and saved chats stay. Can't be undone.

### Developer

**Developer options** (off) shows:
- **What the model is told:** the exact instructions and tool list sent before every request. Nothing else is hidden.
- **Edit the instructions**, with **Reset to default** to put the original back. A wrong edit can make it stop using its tools.
- **Temperature** and the **most tool steps per request**.
- An editor for what the chat reads about each built-in tool, in the Tools tab.

---

## What it remembers

The model forgets everything when a chat ends, so memory is **plain text (Markdown) files** in one folder of the app's own: `Android/data/io.github.rdilipkumar.companion/files/Memory`. It needs no permission. Uninstalling the app deletes it, so copy it somewhere if you want to keep it.

| File | What goes in it |
|---|---|
| `Harness/Memory.md` | **The memory note**: facts about you, one line each under headings (About you, People, Preferences…). Read at the start of every chat. "Remember…" adds a line, a newer fact about the same thing replaces the old one, "forget…" removes it. See, edit or delete lines in Settings. |
| `Chats/YYYY-MM-DD.md` | Each chat, one file per day: what you asked, its answer, and what it changed. Only while **Save chats** is on. |

The `notes` tool searches all of it. **Want it to use your Obsidian vault or another folder?** Give the app All files access and ask the chat: it can read and write any folder with the `files` tool, and save a tool for it. Versions before 0.2.0 had a vault picker in Settings; updating copies that vault's memory note into the app's folder once and leaves the vault untouched.

Search uses a keyword index (SQLite FTS5) kept in the app's own storage.

---

## Safety rules

- **Asks first** before risky steps (sending, paying, deleting, uninstalling, calling, raw taps, unknown shell commands), unless Turbo is on; then it still asks before anything that can't be undone.
- **Per tool:** any of your tools can be switched off or set to ask first.
- **Never runs**, whatever the model or you say: turning off USB debugging (it would cut off Shizuku), changing the lock screen, factory reset, removing or disabling core system apps, `kill`.
- **Shell rules:** single commands and full scripts (pipes, loops, variables, arrays) are parsed and checked command by command before running; anything that can't be checked first asks you. The rules live in [`ShellScript.kt`](../app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellScript.kt) and [`ShellPolicy.kt`](../app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellPolicy.kt) and are covered by unit tests.
- **Locked phone:** only harmless look-ups run, like the time or battery (unless *Work while locked* is on under [Hands-free](#hands-free)). No opening apps, messages, files or reading the screen, and it doesn't use its memory or your earlier chat, so nobody nearby can ask about you. The Allow button on a notification needs an unlocked phone too.
- **After reading outside text** (the screen, a file, a note), sending anything out asks first, so text it read can't quietly steer it into sending your data.
