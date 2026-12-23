<div align="center">

<img src="docs/logo.png" alt="Rodeai logo: a phone inside a horseshoe" width="96">

# Rodeai

### Ask your phone for something it can't do yet. It builds the tool itself.

Most tools are made by people. Here, the LLM makes them.<br>
It's the brain, Rodeai is the hands, and both live on your Android phone.

**No internet · No cloud · No account · No root**

[![Download the APK](https://img.shields.io/github/v/release/R-Dilipkumar/rodeai?label=Download%20APK&style=for-the-badge&color=1E7A4C)](https://github.com/R-Dilipkumar/rodeai/releases/latest)

![Tools: made on your phone](https://img.shields.io/badge/tools-made%20on%20your%20phone-E4572E)
![LLM: bring your own GGUF](https://img.shields.io/badge/LLM-bring%20your%20own%20GGUF-5B5BD6)
![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white)
![License: MIT](https://img.shields.io/badge/license-MIT-blue)

<img src="docs/demo.gif" alt="Screen recording: asked for a timer tool, Rodeai finds the Clock app, looks inside it, starts a real timer, and saves set_timer_clock_app as a new tool" width="280">

<sub>Recorded on my phone. It got two steps wrong, read the errors and fixed them itself.<br>The real run took about five and a half minutes. Step 3 is sped up 8x, and the clip is trimmed.</sub>

</div>

```
Fixed list   ask → not on it → stuck

Rodeai       ask → combine actions
                 → worked? save as a tool
                 → next time, one step
```

## Why it's different

- 🛠️ **It makes its own tools.** It starts with ten small actions, like find an app, look inside it, open, look up, tap and type. Ask for something bigger and the LLM puts them together.
- 🔍 **It looks inside your apps.** It reads what an app accepts from other apps, then tries it. So it can use apps nobody wrote code for.
- ✅ **It only saves what worked.** A step that hasn't run can't go into a tool. Every tool is plain steps you can read, edit, switch off or delete.
- 🧠 **You pick the brain.** Add any GGUF chat model your phone can hold. Swap it later and your tools stay. ([What I've tested](#bring-your-own-llm))
- ✈️ **It doesn't need internet.** Once the model is downloaded, the thinking happens on the phone. Your chats don't go to a server.
- ✋ **You hold the reins.** Risky steps ask you first, some things never run, and the Log shows every step.

> **Status:** early. It works, but a lot is still missing and most of it is still being tested. Details are in [Tested so far](#tested-so-far).

### There are other phone agents. Why this one?

There are some great ones. Most of the ones I looked at send the thinking to a cloud model, or come with dozens of tools somebody already built. I wanted to try the opposite: a short list of small actions, a model that stays on the phone, and tools that grow out of what you ask for. It's slower than the cloud, but it's yours.

## Watch it make a tool

Some things are already built in. "Turn on the flashlight" is one step, straight away.

Sending a text to someone isn't. There's no "text" tool, so the first time you ask, it works one out from the blocks:

```
you      text dad that I'm on my way
           ↳ read_data   what=contacts find=dad one=true                        → dad's number
           ↳ do          action=send target=tel:<number> text="I'm on my way"
           ↳ do          action=sendto target=smsto:<number> text="I'm on my way" → message open, words filled in
           ↳ save_tool   text_contact                                            → new tool saved
```

It tried `send` first, then `sendto`, and the tool it saved keeps the `sendto` way:

```
text_contact: Sends a text message to a contact by name.
  1. read_data what=contacts find={name} one=true
  2. do action=sendto target=smsto:{step1} text={message}
```

`{name}` and `{message}` are filled in each time, and `{step1}` is whatever step 1 found. That's all a tool is: plain steps you can read, change and reuse. From now on, texting anyone is one call: `text_contact name=… message=…`.

> To be clear about where this ran: this is from my PC test, with an uncensored build of Gemma 4 E4B (the app downloads the standard one) and a made-up phone answering each step. On my phone I've made a timer tool the same way, end to end: it found the Clock app, tried the timer, saved `set_timer_clock_app`, and later requests used it.

## How it makes a tool

| Step | Block | What it does |
|---|---|---|
| **Find** | `find_app` | Finds the installed app that fits the job |
| **Look inside** | `look_inside` | Reads that app's manifest to see what it accepts from other apps, so it can use apps nobody wrote code for |
| **Look up** | `read_data` | Gets what the job needs: a contact, a calendar event, any `content://` data |
| **Try** | `do`, `screen`, `phone`… | Does the job: opens, dials, sends, taps, types |
| **Save** | `save_tool` | Keeps the steps that worked as a new tool, with `{blanks}` for the parts that change |

A few rules keep it honest:

- It can only save steps that **already worked** in the same chat. `save_tool` checks.
- A new tool **asks you before it runs**, until you pick *Always allow*.
- Every tool it made is in the **Tools** tab in plain words. You can switch it off, edit it, try it or delete it.
- You can also write a tool by hand, or describe one and let the chat build it. A step can be another saved tool, so tools can build on tools.

<img src="docs/screenshots/v0.2/tools.png" alt="The Tools tab: what the app can reach on this phone, and tools the chat made" width="250">

## What it can control

**Most of it works without Shizuku, a computer or root.** The more it can reach, the more tools it can make.

**With nothing extra, it can:**

- Open apps, links and maps (it never searches the web)
- Jump straight to a settings page, like Wi-Fi, Bluetooth or Developer options
- Set a timer in your Clock app
- Dial a number or open a text with the words filled in
- Send text to other apps, like a note to Keep
- Change the volume, control music, switch the flashlight
- Check the time, battery, storage, and whether Wi-Fi, Bluetooth or Do Not Disturb is on
- Remember facts about you and recall earlier chats

**With a one-time Android permission:**

- Find people in your contacts and read your calendar
- Read and write your files (also switch on `files` in the Tools tab)

**With screen control** (a switch in Android's accessibility settings):

- Read the screen, then tap, type and scroll in other apps
- Press back, home or recent apps, lock the screen, take a screenshot
- Pull down quick settings and tap what's there, so it can switch **Wi-Fi** or **Do Not Disturb**
- Close an app with Force stop on its settings page

> **How far screen control is tested:** on an Android 16 emulator with no Shizuku running, its tools switched Wi-Fi and Do Not Disturb off and on and force-stopped an app, when I ran them one step at a time. Asked in plain words, the smaller test model (an uncensored Gemma 4 E2B) didn't finish the job by itself. I haven't tried these with Gemma 4 E4B or on my phone yet.

- **Record a tool (Shizuku):** tap **Record** in **Tools**, name the job, do it once by hand, and tap the red Stop button (or Stop in the notification while inside Settings). Rodeai reads what changed and turns it into a saved tool with `{blanks}` — a direct `call` with a 3-second Cancel screen for calls, Android's own command for settings/timers/alarms, or replayed presses when no command fits. **Try it** checks the phone before you save, and approval questions show inside the review screen.

### Going further with Shizuku (recommended)

**Shizuku is the main way to change phone settings and record tools.** Screen control is now off by default and labelled experimental, because small models can still tap the wrong tile on custom phone skins (details in [`docs/phone-tests.md`](docs/phone-tests.md)).

- **One command instead of several taps.** The `shell` tool is **on by default** (it still needs [Shizuku](https://github.com/RikkaApps/Shizuku) running and allowed in Settings). Switching Wi-Fi or Do Not Disturb, closing an app, or changing dark mode becomes one step.
- **Run real shell scripts.** Besides single commands, `shell` runs pipes, loops, variables and arrays on the phone without Termux ([`ShellScript.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellScript.kt)). Every command inside is checked first, and anything that can't be checked asks you first.
- **Then keep it.** A command or recorded job can be saved as a tool like any other block.

Shizuku is a free app you start with Android's own Wireless debugging (or USB). [The guide](docs/guide.md#shizuku) has the steps.

Every command is checked first ([`ShellPolicy.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellPolicy.kt)): read-only ones just run, risky ones ask you first, and things like a factory reset, turning off USB debugging, changing the lock screen or removing apps the phone needs never run.

## Bring your own LLM

The harness is the part that stays: the loop, the building blocks, the safety checks and the tools you've collected. The LLM is the part you swap. Saved tools are plain JSON, separate from the model, so they're still there when you change it.

- **What fits:** any GGUF chat model with its own chat template (Qwen, Llama, Mistral, Phi, Gemma…). Add the file in **Models**, and the harness talks to it in its own format.
- **What doesn't:** cloud models. There's no API key box. The model has to run on the phone, so the phone has to be strong enough for it.
- **What I've really tested:** Nemotron 3.5 Bolt E4B, the default download, and Gemma 4 E4B, which it was trained from. Qwen3 0.6B loaded and called tools on my phone, but models under about 2B pick tools poorly.
- **Gemma 4 gets extra help:** some of the [tool-call fixes](#the-part-that-took-the-longest-tool-calls), the fast start and *Think before acting* are made for its format. Other models go without those.

Turn on Developer options in Settings and you can see and edit the exact instructions the model gets, change what it reads about each built-in tool, and set the temperature and how many tool steps it may take per request. Reset to default puts it all back.

## Try it

1. **Install:** download the newest APK from [Releases](https://github.com/R-Dilipkumar/rodeai/releases/latest) and open it. Android will ask you to allow installs from your browser or file app.
2. **Get the model:** tap **Get the model** in the chat, then **Download** on Nemotron 3.5 Bolt E4B (about 6.2 GB, Wi-Fi recommended; Gemma 4 E4B, 4.6 GB, is there too). Or add your own `.gguf` file.
3. **Ask it for something it can't do yet,** and watch the steps under the reply.

**You'll need** an Android 12+ phone with an arm64 chip and about 8 GB of memory or more (on my phone the default model held 3.6 to 3.9 GB while loaded).

**Optional, for more power:**
- **Screen control** (Settings): read the screen, tap and type in other apps, and a floating chat bubble. No Shizuku needed. ([How far it's tested](#what-it-can-control))
- **[Shizuku](https://github.com/RikkaApps/Shizuku)** (Settings): adb-level access with no root, for the shell tool.

## What it can't do yet

- **Direct calls need Record + permission:** normally it opens the dialer filled in, and you tap. A recorded call saves a `call` tool that places the call after a 3-second Cancel screen over any app (leaving that screen cancels; emergency numbers are refused).
- It doesn't send messages by itself. It opens the message with everything filled in, and you tap. If it's about to tap Send itself with screen control, it asks you first.
- It doesn't see pictures. It reads the screen as text, which small models handle better.
- It isn't fast. Simple requests take about 5 to 15 seconds; jobs in other apps take longer.
- While it works on a request (or runs **Try it** on a recording) it shows a "Rodeai is working on your request" notification. Without it, Android slows or freezes the app when another app comes in front.
- Voice is experimental and English only; hands-free screen-off listening (*Rest until called* and *Work while locked*) is opt-in in Settings.
- Small models (under about 2B) pick tools poorly. Nemotron 3.5 Bolt E4B, NVIDIA's Gemma 4 E4B trained further for tool use, is the default.

## How it looks

<p>
  <img src="docs/screenshots/v0.2/chat.png" alt="The chat: turning the flashlight on and off, and reading the battery, each in one step" width="250">
  <img src="docs/screenshots/v0.2/recall.png" alt="In a new chat it searches saved chats and recalls an earlier battery question" width="250">
  <img src="docs/screenshots/v0.2/log.png" alt="The Log, opened from Tools: every request and tool call with what it was given and what came back" width="250">
</p>

**Six themes,** each with its own colours and font: Terminal (the default), GitHub Light, Catppuccin Latte, Dracula, Tokyo Night and Gruvbox.

<img src="docs/screenshots/v0.2/themes.png" alt="The chat in all six themes: Terminal, GitHub Light, Catppuccin Latte, Dracula, Tokyo Night and Gruvbox" width="760">

**[The guide](docs/guide.md)** explains every tab and setting in full: each switch, how tools get made, what the Log keeps, the voice models, the memory note and the safety rules.

---

## Why I built this

I was always fascinated by Google Assistant. You just say what you want and it does it on your phone. I wanted that, but offline. The problem was that offline models were too dumb to do it on their own. So I built this harness around the model, and now it works more or less like that.

I wanted to build this for a long time, but my technical knowledge was always the thing holding me back. I came back to it, and it worked. There's still a lot missing, and I want to keep working on it. Right now it's mostly at the testing stage.

Think of Rodeai as a shell. I built the building blocks. The tools I haven't built get made on your phone, when you ask for something new.

A few choices I made along the way:

- **Fewer built-in tools, not more.** A small model on a phone picks better from a short list. When I cut 35 tools down to ten, the score on my tool test stayed at 91%, with about 40% fewer instructions (2,452 tokens vs 4,034). It's 89% after later prompt changes.
- **It learns your phone.** The tools it makes are for the apps you have and the things you ask for.
- **Private.** The model runs on the phone. The internet is only used to download it. No accounts, no analytics.
- **Nothing hidden.** Every step shows under the reply, and the Log keeps every action with its before and after.
- **Asks first.** Risky steps need your OK, and some things never run, whoever asks.
- **Open source.** MIT licence. Kotlin and llama.cpp.

*Rodeai* ("ro-day-eye") is rodeo + AI: you hold the reins, a local, private model rides your phone.

## Things you might not expect

Some of my favourite bits are small, so here they are in one place.

- **It writes itself an example.** When `look_inside` reads an app's manifest, it also hands the model a filled-in call for that app's most useful action, like `do action=… target=… app=…`, so a small model sees the exact shape before it tries ([`AppDoors.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/apps/AppDoors.kt)).
- **A tool can be a script.** Besides steps, a saved tool can be one link, one Android intent, one shell command or one [Termux](https://f-droid.org/packages/com.termux/) command, so bash, Python or curl on your phone can become a tool the model calls. (Termux tools: not tested by me yet.)
- **There's an undo for settings.** Every Android setting it changes with a single `settings` command (not inside a longer script) is logged with the value before and after, and **Put back** in the Log restores the old one.
- **It can sigh and laugh.** With a Supertonic voice and *Real sounds* on, the model is told it may write `<sigh>`, `<laugh>` or `<breath>`, and the voice makes the real sound; other voices don't get that hint. A mood tag like `[sad]` slows and softens the voice, but the model isn't asked for one: asking made it pick tools worse in my test (82% vs 89%).
- **The wake phrase learns your voice.** Say your own phrase three times and it tunes itself to how you say it. On my test audio the default caught 32 of 36 clips with no false alarms in 44 minutes.
- **It tunes itself to your phone.** While reading, it now and then times 4 against 8 CPU threads and keeps the faster, because phones change speed when they get warm. It also keeps itself under HyperOS's memory limit so the system doesn't kill it.
- **It won't crash-loop.** If a model file crashed the app while loading, it won't load that file again by itself next time.
- **The bubble sees what you see.** Ask from the floating bubble over another app and the screen you're on goes in with your question. (Screen control: not tested by me yet.)

## Experiments to try

If you like poking at models, this is a good playground:

- **Swap the brain.** Drop in another GGUF (Qwen, Llama, Mistral, Phi…) and run the PC tool test on it. It writes a report you can compare with mine in [`bench/results`](bench/results).
- **Think or don't.** *Think before acting* (Gemma 4 only) did better on multi-step jobs in my test (8 of 9 vs 7 of 9) but worse on simple ones (83% vs 91%), and took about 3 times as long. See if you can get both.
- **Rewrite the instructions.** Developer options shows the exact prompt and lets you edit it, along with what the model reads about each tool. Change one sentence and see what breaks or gets better.
- **Turn the knobs.** Temperature and the most tool steps per request are both in Developer options.
- **Teach it something new.** Ask for something none of the blocks does directly and watch it explore. If it saves a tool you like, I'd love to see it.

## How it works

This part is for people who like to look under the hood. Everything here is in the code, with the file names so you can check.

### The loop

```
you ask
  │
  ▼
prompt = [ instructions + 10 built-in tools ]  ← saved to disk, re-used every start (Gemma 4)
       + [ your saved tools + memory note ]    ← kept at the end, only this re-read when it changes
       + [ the chat so far ]
  │
  ▼
the LLM on the phone (llama.cpp) ──▶ tool call? ──no──▶ reply
  ▲                                     │
  │                                    yes
  │                                     ▼
  │                         ToolRunner: locked phone? ask first? permanent? steered by outside text?
  │                                     │
  │                                     ▼
  └───────── result (+ "save this way" hint) ◀── the tool runs
             up to 10 steps per request, tool list refreshed after every step
```

The loop lives in [`Conversation.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/Conversation.kt) (`ask`). Every call goes through [`ToolRunner.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/ToolRunner.kt), which runs the safety checks and writes the Log entry.

### How a tool gets made

1. **The instructions point the way.** When no tool fits, the model is told to work it out like a phone automation engineer: `find_app`, then `look_inside`, then try it with `read_data` or `do` ([`AgentPrompts.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/AgentPrompts.kt)).
2. **`look_inside` reads the app's manifest** straight from its APK ([`AppManifest.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/apps/AppManifest.kt)): the actions it accepts from other apps, its services and the data it shares. That's how it can use an app nobody wrote code for.
3. **The app nudges it to save.** When a `do` works after a look-up, the result comes back with a hint to save the way it found ([`SaveHint.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/SaveHint.kt)).
4. **`save_tool` checks before it saves** ([`CustomToolsConnector.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/custom/CustomToolsConnector.kt)). Every step must name a real tool and match a call that already worked in this chat, with `{blanks}` allowed where values change. If not, it answers with an error telling the model which step hasn't worked yet.
5. **The new tool is a real tool.** Its `{blanks}` become its parameters, it's declared to the model like any built-in one, and it's usable from the very next step, because the tool list is rebuilt after every call. It starts with *ask first* on.

Saved tools live in one JSON file on the phone (`tools.json`), roughly like this:

```json
{
  "name": "text_contact",
  "description": "Sends a text message to a contact by name.",
  "app": "Phone",
  "params": [
    { "name": "name", "description": "The name." },
    { "name": "message", "description": "The message." }
  ],
  "steps": [
    { "tool": "read_data", "values": { "what": "contacts", "find": "{name}", "one": "true" } },
    { "tool": "do", "values": { "action": "sendto", "target": "smsto:{step1}", "text": "{message}" } }
  ]
}
```

A tool can have up to 10 steps, and its steps can call other saved tools, up to 3 deep ([`Workflows.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/custom/Workflows.kt)).

### Fitting it on a phone

A small model on a phone is slow to read, so a few things are there just for speed. (The fixes for how it calls tools have [their own section](#the-part-that-took-the-longest-tool-calls).)

- **The prompt is cached on disk.** The instructions and built-in tools are read once and the model's state is saved to a file ([`LlamaEngine.kt`](app/src/main/java/io/github/rdilipkumar/companion/llm/LlamaEngine.kt)). Things that change often (your saved tools, the memory note) go at the very end, so saving a new tool only means re-reading the tail. That's the difference between about 10 seconds and about 2 minutes to start.
- **Gemma's own format, by hand.** [`GemmaPrompt.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/GemmaPrompt.kt) writes Gemma 4's chat format directly (a test checks it against the real template). Any other GGUF goes through its own chat template instead ([`TemplateChat.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/TemplateChat.kt)).
- **The screen as a numbered list.** Screen control turns the screen into short lines like `3. button SAVE`, and the model taps by number ([`ScreenItems.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/screen/ScreenItems.kt)). No pictures, which small models handle badly.

### Safety

- **Risk levels.** Every tool says whether a call reads, changes or is dangerous ([`ToolSpec.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/tools/ToolSpec.kt)). Risky ones ask you, and anything permanent always asks, even with asking turned off.
- **Prompt injection.** Text from the screen, a file or a command could carry instructions. Once the model has read any of it, every call that could send data out asks you first. That outside text is also wrapped so it can't turn into the model's control tokens.
- **Locked phone.** Only harmless look-ups run, like the time or battery. It won't change anything or read your files, notes, memory, earlier chat or screen, so nobody in earshot can make it.
- **Shell rules in code.** Scripts are parsed into commands and checked before running ([`ShellScript.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellScript.kt), [`ShellPolicy.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/shell/ShellPolicy.kt)), covered by unit tests. Anything that can't be checked first asks you.

## The part that took the longest: tool calls

If there's one part of this repo I'd point you to, it's this one. Getting a ~4B model to pick the right tool and write the call correctly, step after step, was most of my time. It kept going wrong in small ways, and each small mistake broke the whole chain. Here's what it kept doing, and what the app does about each one now.

| What the model kept doing | What the app does now |
|---|---|
| Got confused by a long tool list | I cut 35 tools down to 10 blocks. About the same score on the tool test (91%), with about 40% fewer tokens of instructions (2,452 instead of 4,034). |
| Typed the call as plain text, like `find_app{...}` inside its answer | It spots the tool name and asks again with `<\|tool_call>call:find_app{` already written, so the model only has to finish it ([`ReplyReader.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/ReplyReader.kt)). |
| Said "I'll open that", "I need to check first", "I can't open the camera" or "I've saved it" with no call behind it | Caught, and asked once more with a tool call already opened ([`Promises.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/Promises.kt)). |
| Wrote odd shapes like `call:screen:tap{number:3}` | Read as the `screen` tool with `action=tap` ([`GemmaToolFormat.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/tools/GemmaToolFormat.kt)). |
| Gave `"yes"` for true, `"3"` for 3, or one string for a list | Converted, and when it can't be, the error says which argument and why ([`ToolCall.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/tools/ToolCall.kt)). |
| Made up a tool name | "There is no tool called X. The tools you have are: …", so the next try lands ([`ToolRunner.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/ToolRunner.kt)). |
| Mixed up common actions, like texting a `tel:` number | The error says exactly what to use instead: "To text a number use target=smsto:NUMBER, not tel:." ([`AppsTools.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/apps/AppsTools.kt)). |
| Looked up a contact that wasn't there, or matched three | No match is an error ("No contact matches …"), and several matches are named with "Ask the user which one." So a saved tool stops instead of texting the words "Nothing found" ([`QueryConnector.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/data/QueryConnector.kt)). |
| Hit a tool that threw an exception | It becomes an `Error: …` the model can read and fix, instead of closing the app. |
| Filled its context with old results | Only the newest reply keeps full tool results. Older ones shrink to one line, and old screens are dropped ([`ToolResults.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/tools/ToolResults.kt)). |
| Could read text from a screen or file as its own control tokens | Outside text is wrapped so it's always read as plain text ([`GemmaPrompt.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/GemmaPrompt.kt)). |
| Forgot to save what worked | A working `do` after a look-up comes back with a nudge to save it ([`SaveHint.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/SaveHint.kt)). |
| Tried to save steps it never ran | `save_tool` refuses and names the step: "Step 2 (...) hasn't worked in this chat yet." ([`CustomToolsConnector.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/custom/CustomToolsConnector.kt)). |

The re-asks (a call typed as plain text, a promise with no call) and the odd-shape reading are for Gemma 4's format only. The rest works for any model.

Most of the fixes turned into the same idea: **every error is written for the model.** It says what went wrong and what to do instead, because a small model can't guess, but it follows a clear direction well. Most of these have their own unit tests in [`app/src/test`](app/src/test) (`PromisesTest`, `ReplyReaderTest`, `GemmaToolFormatTest`, `DoorsTest`, `QueryToolsTest`, `SaveHintTest`, `WorkflowsTest`), and the PC tool test in `bench/` is how I measured each change.

## Memory, and where it's going

The model forgets everything when a chat ends, so I built memory out of plain files and a small SQLite database. All of it lives in the app's own `Memory` folder as Markdown, so you can open it in Obsidian or any text editor.

- **One memory note, read in every chat.** `Harness/Memory.md` has sections (About you, People, Preferences, Places, Dates, Projects, Other) and one dated line per fact ([`MemoryNote.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/vault/MemoryNote.kt)). The `notes` tool saves, forgets and searches.
- **Newer facts replace older ones.** "My favourite colour is teal" and later "my favorite color is blue" have the same subject, so the new line replaces the old one instead of piling up.
- **It sits at the end of the prompt.** The lines that fit (about 1,500 characters: who you are and your preferences first, then the newest) go after the cached part, so a new fact doesn't mean re-reading the instructions.
- **You stay in charge of it.** Settings shows every line, and you can delete one or edit the whole note. Each change the model makes goes in the Log with the lines it removed and added. And once the model has read outside text, like a screen or a file, saving to memory asks you first, so a page can't quietly plant a "fact".
- **Saved chats.** With Save chats on, each request, answer and what it did goes into `Chats/YYYY-MM-DD.md`, one file a day.
- **Search is keyword search on SQLite FTS5.** Notes are cut into chunks of up to 600 characters under their heading ([`MarkdownChunker.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/vault/MarkdownChunker.kt)), stored in an FTS5 table with stemming, and ranked with BM25 ([`FtsVaultSearch.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/vault/FtsVaultSearch.kt)). Before each search it only re-reads files whose size or date changed, so it stays quick.

**Ready for RAG, later.** Today there are no embeddings or vectors in the app. Search is keywords only. But the pieces a meaning-based search needs are already in place:

- Search sits behind one small interface ([`VaultSearch.kt`](app/src/main/java/io/github/rdilipkumar/companion/connectors/vault/VaultSearch.kt)), so a vector or hybrid search can replace or join the keyword one without touching the tools.
- Notes are already cut into small chunks with their headings, which is exactly what you'd embed.
- Embedding GGUF files are already kept out of the chat model list, so one can sit in the same folder as the chat model.

Why not now: running an embedding model next to a 4B chat model on a phone costs memory and time, and processing speed is the real limit today. But models keep getting better with fewer GB, so I kept the door open. The plan from the start was hybrid memory, keywords plus meaning.

## Where this could go

It's a shell, so most of what's next is up to whoever picks it up. Ideas the design already leaves room for:

- **Sharing tools.** Saved tools are plain JSON with plain steps, so a way to share and import them would let people swap what their phones learned.
- **New building blocks.** Each group of tools is a `Connector` ([`Connector.kt`](app/src/main/java/io/github/rdilipkumar/companion/agent/tools/Connector.kt)). A new block makes every saved tool more capable.
- **Meaning search for memory.** Add an embedding model behind `VaultSearch` and mix its results with the keyword ones, once phones can run it next to the chat model comfortably.
- **Testing other models.** The PC tool test runs any GGUF through `llama-server` and writes a report to `bench/results/`. Results for other models would help a lot.
- **Fine-tuning for tools.** The [`training`](training) folder has the start of fine-tuning Gemma 4 E4B; an adapter for tool use is planned once the tool format settles.

## Numbers

### Speed

Measured on a POCO X7 Pro (Dimensity 8400, 12 GB) with Gemma 4 E4B:

| When | How long |
|---|---|
| Opening the app | about 10 s to load the model |
| First start after an update | about 2 minutes to read the instructions again |
| A one-step request (flashlight, battery) | about 5 to 15 s |
| Coming back after other apps | Xiaomi phones close the app, so it loads again (about 10 s), unless *Keep the model ready* is on |

### Tested so far

- **Phone:** POCO X7 Pro (Android 16, HyperOS 3). Flashlight on and off, battery, the time, finding and opening apps, timers in the Clock app, saying no to a tool, making a new tool end to end, recalling an earlier chat in a new one, the screens and themes, in the debug build. With Shizuku running (test build): Do Not Disturb, Wi-Fi (turning off asks first), closing Clock without asking, and hands-free screen-off commands (Spotify play/next/pause, silent, DND on/off, a question, refusing Chrome, freeing and reloading memory) using recorded test clips. The v0.2.1 release build: the model loads and a timer request works, with the ask-first question. Earlier versions also tested Shizuku, the shell, files, links, dialing and messages on this phone. A debug build of v0.4.1 with Nemotron 3.5 Bolt: battery, Do Not Disturb, dark mode, saving, recalling and deleting a fact, refusing a file deletion, telling nothing about me while locked, and changing the voice while it listens.
- **Emulator** (Android 16, Gemma 4 E2B and Shizuku): Record a tool without accessibility (timer, dark mode, screen timeout, location off, Wi-Fi off with `ApprovalBar` inside review for both `Don't` and `Allow`, hotspot page review, recording nothing, and call with the 3-second Cancel screen tested across Cancel/home/back/lock), plus shell scripts with loops, `if`, variables and arrays. Earlier checks verified ask-before-sending checks and step-by-step screen control.
- **PC tool test** (an uncensored build of Gemma 4 E4B, 56 one-line requests): 89% right with 10 tools and 2,518 tokens of instructions (91% before the v0.2.1 prompt changes). Multi-step jobs on a made-up phone: 7 of 9. With the hands-free prompt changes (63 requests, 2,466 tokens): 58 of 63 (92%, temperature 0) and 10 of 10 jobs. Reports are in [`bench/results`](bench/results).
- **Unit tests:** 335 in `app/src/test` (327 passing, 8 skipped).
- **Not tested yet:** Record a tool and in-app LLM script writing on a real phone, beyond one job (turning Wi-Fi on: recorded, tried, saved and used again in a debug build); Turbo switch and Shizuku-missing replies on the phone; real-voice hands-free across a room and over music; alarms (they'd leave an alarm on my phone); Termux tools; lock screen and screenshot buttons; phones other than Xiaomi.

### Privacy

- Runs offline, privacy-first: zero data egress. The only network use is downloading a model or voice part from Hugging Face or GitHub, when you tap Download. It never searches the web; a question about you is answered from your own notes, or with "Sorry, I don't know about that."
- No accounts, no analytics, no ads.
- The memory note and saved chats are plain Markdown files in the app's own folder on the phone. Turn off *Save chats* in Settings to keep chats only in memory.

## Build from source

Needs Android Studio (or the SDK command-line tools), JDK 17, Android SDK 36, NDK `30.0.16248370` and CMake `4.1.2`.

```bash
git clone https://github.com/R-Dilipkumar/rodeai
cd rodeai
bash scripts/setup_third_party.sh    # llama.cpp b12020, KleidiAI, sherpa-onnx (checked)
./gradlew assembleDebug              # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest          # unit tests
```

- Phone builds are arm64 only. For an x86_64 emulator, add `-Pcompanion.abis=x86_64`.
- **Tool test on a PC:** start `llama-server -m <gguf> -c 8192 --port 8089 --jinja --reasoning off`, then run `AGENT_EVAL_URL=http://127.0.0.1:8089 ./gradlew testDebugUnitTest --tests "*AgentToolChoiceEval*" --rerun`. Add `AGENT_EVAL_THINK=1` to test with thinking on. Reports go to `bench/results/`.
- Debug builds have an adb-only test hook, for example: `adb shell "am broadcast -a io.github.rdilipkumar.companion.TEST -p io.github.rdilipkumar.companion --es prompt 'turn on the flashlight'"`.
- Release builds are signed from a `keystore.properties` you provide (not in git); without it they fall back to the debug key.

## Contributing

This is very much a work in progress, and I test it mostly on one phone. If you try it, especially on a phone that isn't a Xiaomi, an issue with what worked and what didn't helps me a lot. So does sharing a tool it made for you. Pull requests are welcome too.

If you like where this is going, a ⭐ helps other people find it.

## Credits and licences

- [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT), [KleidiAI](https://github.com/ARM-software/kleidiai) (Apache-2.0), [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0), [Shizuku API](https://github.com/RikkaApps/Shizuku-API) (MIT), Jetpack Compose (Apache-2.0), Apache Commons Compress (Apache-2.0).
- Fonts (SIL Open Font License): JetBrains Mono, Inter, Space Grotesk, Fraunces, Atkinson Hyperlegible; see [docs/fonts.md](docs/fonts.md). Theme palettes from GitHub Primer, Catppuccin, Dracula, Tokyo Night and Gruvbox (MIT).
- Models are not bundled. Gemma 4 is released by Google under Apache-2.0. Each voice model keeps its own licence.

## License

[MIT](LICENSE) © 2026 Dilipkumar R
