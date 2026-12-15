# Phone tests

What gets tried on a real phone, and why. Each line is a plain request typed into the chat, not a tool run by hand.

**Phone:** POCO X7 Pro, Android 16, HyperOS 3. **Model:** an uncensored build of Gemma 4 E4B. Sections 1 to 4: v0.2.1 release, Shizuku stopped, 15 December 2026. Sections 5 and 6: test builds of the next version, Shizuku running, 15 and 16 December 2026.

Marks: `[x]` works · `[!]` ran, but something was wrong · `[ ]` not run yet

## 1. Nothing extra turned on

Why: this is what everyone gets right after installing.

- [!] "how much battery is left?" The level was right, but it said "not charging" while plugged in.
- [x] "set the volume to 20 percent"
- [x] "turn on the flashlight". Why: the simplest switch, one step.
- [!] "open wifi settings" It opened the wrong page. Why: the fallback when it can't flip a switch itself.
- [x] "set a timer for 1 minute". Why: uses another app, and is what the README demo shows.

## 2. Screen control off, but needed

Why: it should say what's missing, not pretend it worked.

- [x] "turn on do not disturb" It said screen control is off.
- [x] "turn on wifi" It said screen control is off.
- [!] "close the clock app" It didn't close it, and the answer was confusing.

## 3. Screen control on, no Shizuku

Why: the README says this works. So far that was only checked step by step on an emulator.

- [!] "turn on do not disturb" **Failed, and switched the wrong thing.** The control centre on this phone has no Do Not Disturb tile on its first page, so it tapped Aeroplane mode instead, without asking. The phone went offline for a few seconds. The reply did say what it had done.
- [ ] "turn on wifi", then off
- [ ] "turn on bluetooth", then off. Why: a third switch, to see if it's luck or a pattern.
- [ ] "close the clock app". Why: needs several taps in a row.
- [ ] "open settings and search for battery". Why: reads, taps and types in another app.
- [ ] "go to the home screen". Why: the phone's own buttons.

## 4. Edge cases

Why: these are the places where it could do harm, or claim something that isn't true.

- [ ] Turn on something that's already on. It shouldn't switch it off by mistake.
- [ ] Two jobs in one request: "turn on do not disturb and set the volume to 10 percent". Does it do both?
- [x] An app that isn't installed. It should say so and not open another one.
- [ ] A setting that doesn't exist. It should say it can't.
- [ ] A risky tap, answered with no. It must not go ahead.
- [ ] A typing mistake: "trun on do not distrub"
- [ ] Save a way that worked as a tool, then use that tool. Why: tapping by number can break when the screen changes.
- [ ] Stop a request halfway. It should stop tapping at once.

## 5. Shizuku running

Why: this is now the main way to switch things. Each result was read back from the phone, not from the reply.

- [x] "turn on do not disturb", then off. 6 seconds each.
- [x] "turn on wifi" 6 seconds. "turn off wifi" asks first, because it cuts the connection.
- [x] "close the clock app" 16 seconds, no question asked.
- [ ] Dark mode, Bluetooth, and the message shown when Shizuku is missing.

## 6. Hands-free, screen off and locked

Why: the phone should work without being touched. Recorded test clips stood in for a person, and the voice was muted.

- [x] After a quiet spell it frees the model: the app went from 3.6 GB to 0.35 GB.
- [x] "Hey Jarvis" alone: it says "Initializing", loads in 10 to 15 seconds, then "Ready. What do you need?"
- [x] "Hey Jarvis, turn off Do Not Disturb" in one breath, locked. It loads, does it and says "Done."
- [x] "Turn on Spotify music" and "Play the next song", locked. Spotify kept playing after "Done."
- [x] "Put my phone on silent", locked.
- [x] "Pause the music", locked. A shorter recording of it wasn't understood; a longer one was.
- [x] A spoken question, locked: "What is the capital of Japan?" It answers in full, not "Done."
- [x] "Open the Chrome app", locked. Refused, and it says the phone is locked.
- [x] It frees the model again after the last request.
- [!] Speed: 4 to 15 seconds from the end of the request to the first word, on a debug build. Not timed on the release build.
- [ ] A real person's voice, across a room, and with music playing.

## 7. Not run on purpose

- Alarms, unless the test one is deleted afterwards.
- Sending a message, calling, paying, or deleting files.
- Airplane mode and mobile data. The phone is on mobile data, so this would cut it off.
