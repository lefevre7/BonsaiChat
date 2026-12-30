# Changelog

Every change bumps the version (`AGENTS.md`): **major** when it breaks what people have or removes a feature, **minor** for a new feature or a change people will notice, **patch** for fixes, tests, docs and internal changes. `versionCode` goes up by 1 each time.

## 0.3.1 (versionCode 6), 2026-12-30: patch (the owner's choice)

The owner's four requests, with the answers to 17 questions (`docs/PLAN.md` decision 38).
- **New default system prompt:** "You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant."
  - A saved prompt that's still the old default ("You are a helpful assistant.") moves to the new one; a prompt the user wrote, or left blank, stays.
  - Existing chats keep their prompt.
  - The summary step, and the "Continued" chats it starts from a chat on the old default, use the new one.
- **Settings opens faster:** on the emulator, the slowest frame after the tap went from 134–277 ms (0.3.0) to 50 ms.
  - Only the part of Settings on screen is built.
  - The storage and phone numbers are read once per visit on a background thread ("…" until then). 0.3.0 asked Android for the free storage on the main thread at every redraw, and every key typed in the system prompt redrew.
  - logcat (tag BonsaiChat) says how long the first frame took, to check on a phone.
- **"Saved" toasts:** each finished change says so, naming the setting, such as "Temperature (thinking off) saved".
  - Buttons, the switch and Reset say it at once, and sliders when let go.
  - Text boxes say it once, 1 s after typing stops, and nothing while a box holds no number.
  - Also the Wi-Fi computer address on the Models screen.
- **Copy and Edit your messages:** each of your messages has Copy and Edit.
  - Edit puts the message back in the composer. Sending replaces it and deletes the messages after it, after a dialog that says how many.
  - The chat keeps its memory from before the last question (`<id>.prev`; a rename, so storage only), so editing the last question needs no re-read. An earlier one is re-read up to it.
  - What you were typing comes back after the edit.
  - Edit is off while the chat writes.
  - Your messages' text can be selected, too.
- **Releases:** GitHub pre-releases use the debug-signed test build. `build-out/release/RELEASE_NOTES-0.3.0.md` now describes that build, and `RELEASE_NOTES-0.3.1.md` is new.
- **Tests:**
  - 248 JVM tests (1 skipped, opt-in) and 8 instrumented tests;
  - coverage: JVM 91.4% of lines (1,848 of 2,023) and 73.7% of branches (1,208 of 1,639); merged 91.7% (1,856) and 74.4% (1,220); minimums raised;
  - new tests for the prompt change, toasts, Settings' background numbers, Copy, Edit and the kept memory.

## 0.3.0 (versionCode 5), 2026-12-29: minor

The fixes from the 0.1.1 review, with the owner's 24 answers (`docs/PLAN.md` decision 36, all A), and an unsigned build for GitHub Releases (decision 37). Every bug below was seen on the emulator or found in the code; each now has a test.

**Crashes and lost data:**
- **A large text file crashed the app for good.** A 1.99 MB file (under the old 2 MB limit) made a 2.1 MB database row. Android reads back at most 2 MB of a row, so the app crashed whenever that chat was opened, and again on Delete. Now:
  - one message carries at most 350,000 characters (about 90K tokens, what a 100K chat can read);
  - a longer file is cut to 340,000, with a note, so a question still fits;
  - rows an older version saved too big read back as a short note and can be deleted.
- **Stop during "Saving the chat…" lost the answer from the chat's memory.** The answer stayed on screen, but the model forgot it (on the emulator, 60 of 8K tokens after a ~250-token answer). Saving can't be stopped now, and Stop isn't shown then. If saving fails anyway, the memory file is deleted and the chat is re-read next time.
- **Text files couldn't be attached on Android 12 and 12L.** The app used a read call that only exists from Android 13; lint reported it as an error.
- **Turning the phone** went back to the chat list and lost what was being typed. A shared item also made a second chat. Now the open screen and each chat's draft (text, pictures, files, detail) survive a turn of the phone, and leaving a chat keeps its draft.

**Stopping, memory and background work:**
- A Stop pressed between reading and writing was forgotten, and the whole answer was written. A Stop now holds until the next turn.
- The notification's Stop now stops downloads too, not only answers.
- **Auto speed mode** reloaded the model in Faster on the next chat, because it counted Less memory's file-mapped weights twice. It now keeps the mode the model loaded with, and moves to Less memory only when Faster no longer fits.
- **Growing the context** checked too little memory: it left out the copy of the chat's memory held while growing. 8K → 32K on the 2B now needs about 143 MB, where 94 MB was counted before.
- Turning picture reading off frees the image reader (about 365 MB plus its working memory).
- Deleting a chat, or its memory file, while it's being written stops the answer first. Before, the turn wrote messages and a memory file for a chat that no longer existed.

**Chats:**
- A full chat, or a message too big for any chat, leaves a note in the chat. Before, a full chat only showed a dialog, which was missed when the chat wasn't open.
- A chat that's re-read leaves out questions that never got an answer (stopped, failed or full), as its memory did. The system prompt now always opens the memory.
- An answer cut short by an engine error says so.
- **Summaries:**
  - an empty chat can't be summarized (it made a nonsense summary);
  - a last message over 24,000 characters keeps its end (the summary read nothing before);
  - Stop makes no new chat;
  - the summary reads the end of the chat that fits in 6,000 tokens, counted by the model, not guessed from characters.

**Screens:**
- Settings' number boxes no longer rewrite what's typed (typing 0, ., 3 showed 000, 0.00, 0.30). They take a dot or a comma in any language.
- Status-bar icons show in light mode (they were white on white).
- The New chat button no longer covers the last chat's Delete.
- "Detail 512" shows Settings' own detail, and only when Fine detail would change something.
- No stale speed beside "Saving the chat…".
- The live token count no longer counts twice after growing mid-answer.
- Notes show their Markdown, and `#hashtag` is no longer a heading.
- A share the app can't read says so, instead of making an empty chat.

**Downloads and files:**
- A download whose `.part` file was already whole failed forever with HTTP 416. It's now checked and kept.
- Download progress from the model and its image reader no longer overwrite each other.
- Connections are closed.
- Removed and leftover pictures, camera photos and snapshots are deleted at the next start.

**Privacy and security:**
- Chats never go to a cloud backup. Moving to a new phone (device-to-device) still brings everything.
- Share-to reads only `content://` addresses.
- The native bridge checks that each picture's bytes match its size.
- Plain HTTP stays for the Wi-Fi computer, with a comment: the sha256 check protects the files.

**Engine:**
- New stop rules (`reset_cancel`, `set_cancellable`).
- A token longer than 256 bytes is no longer dropped.
- logcat gets llama.cpp's information, warnings and errors without its debug lines and the 75 loading-dot lines.
- Unused code removed.

**Build and tests:**
- Lint runs at every change, and its warnings fail too. The owner's accepted exceptions are in `app/lint.xml`.
- New build type `unsignedRelease` for GitHub Releases.
- Tests:
  - 217 JVM tests (1 skipped, opt-in), 8 instrumented tests, plus the opt-in engine test;
  - the Mac engine check has 2 new Stop checks;
  - tests use the current Compose test rules;
  - device tests start with no models or chats;
  - the fake engine follows the Stop rules.
- Coverage minimums raised:
  - JVM: 90.3% of lines (1,625 of 1,799) and 71.6% of branches (1,129 of 1,577);
  - merged: 90.8% (1,633 of 1,799) and 72.4% (1,141 of 1,577).

**Measured, not changed:** keeping the empty think block in past answers would skip the save step's re-read, but the 2B then wrote a stray `</think>` in 29 of 60 answers. The owner decided to keep the exact form for both models (`docs/RESULTS.md`).

## 0.2.0 (versionCode 4), 2026-12-29: minor

- **Open-source licenses in the app:**
  - Settings has a new **About** section: the version, the Apache 2.0 license and the source code link.
  - Its **Open-source licenses** button opens a screen listing everything in the APK that others wrote. Each entry shows its license's full text on request.
- **What the list covers** (checked against the release build's libraries):
  - **llama.cpp**, with ggml and the image reader: MIT.
  - Three pieces compiled into llama.cpp's image reader:
    - stb_image: MIT, or public domain;
    - miniaudio: public domain, or MIT No Attribution;
    - the SHA-256 code (public domain) with rotate-bits (MIT).
  - **The Kotlin and AndroidX libraries:** Apache 2.0.
  - **PrismML's models:** a pointer to their own license.
- **Checked and left out, because the APK doesn't contain them:** llama.cpp's xxHash and SHA-1 code (not linked), and its video helper (built off for Android).
- **Tests:** 10 new JVM tests and 1 new instrumented test. One checks that the app's Apache text is apache.org's, word for word.

## 0.1.2 (versionCode 3), 2026-12-29: patch

The app itself is unchanged: a license, build instructions and build scripts others can use.
- **License:** Apache License 2.0 (`LICENSE`, the verbatim text from apache.org). The README notes that the APK includes PrismML's llama.cpp fork, which is under the MIT License, and that the models have their own license.
- **README:** how to build from source:
  - what to install;
  - where to get PrismML's llama.cpp fork and the Vulkan headers, with their checksums;
  - the build steps;
  - installing the APK and running the tests.
- **Build scripts:**
  - `tools/build_llama.sh` and the SPIR-V helper take the NDK's folder from `ANDROID_NDK`, so they no longer need this Mac's path;
  - `mac-test` makes its raw test photo with ffmpeg (byte-identical to the one used so far) and its own output folder.

## 0.1.1 (versionCode 2), 2026-12-29: patch

**Fixes.** The owner reported the first two; the tests added in this version found the rest.
- **Download a model** on the home screen did nothing: the empty chat list lay over the button and took the tap.
- **Settings:** the per-chat button is now **Delete chat**. It asks first, then deletes the whole chat (messages, pictures, memory file). It was "Delete memory".
- **The app crashed when an answer filled the chat's context.** Growing the context while writing lost the last token's logits, and llama.cpp aborted ("invalid logits id -1"). Likely in thinking mode, which can write 8,192 tokens in an 8K chat. The engine now carries the logits across the grow. A new Mac check and the on-device engine test fill a 1K context mid-answer, grow it to 4K, and check that the answer goes on.
- **The first message of every chat was read twice.** The chat was re-read with the new message in it, and then the turn read the message again. That doubled the reading time and cache space, which matters for a pasted file or a picture (about 27 s and 512 cache cells more on the S21 FE).
- **Stop didn't stop a download.** It went on and finished in the background.
- **The "Downloading" notification and its wake lock stayed on** after a download finished, until the next chat answer.
- **A file that couldn't be read crashed the app:** a password-protected or damaged PDF, a file that's gone, or a full phone while importing a model. These now give a message.
- **After a failed turn** (for example, no memory to grow), the next turn used a half-written memory. It now reloads the chat's saved memory. After a failed first read, the chat had also lost its system prompt.
- **"This chat is full"** appeared only after the snackbar before it went away (about 4 seconds).
- **Small screens:** the New chat dialog now scrolls on short screens and with large text.
- **Models screen:** a deleted model's row could still say "on the phone".

**Tests** (there were none in 0.1.0): the kinds StockSignal has, adapted. 157 JVM tests and 7 instrumented tests, plus an opt-in engine test and an opt-in live test. JaCoCo coverage: 88.9% of lines and 66.3% of branches from the JVM tests; 89.4% and 67.0% with the instrumented tests. `docs/DESIGN.md` lists them; `AGENTS.md` says how to run them.

**Other:**
- The debug build is now a separate app (`io.github.lefevre7.bonsaichat.debug`, "Bonsai Chat (debug)"), so instrumented tests can never delete the real app's chats and models.
- `docs/DESIGN.md`, the first design document, is new.
- `AGENTS.md` now says how to build, run and test, and that every change runs the tests and bumps the version.

## 0.1.0 (versionCode 1), 2026-12-29

The first build: chat with Bonsai 2 2B or 4B on the CPU, 8K → 32K → 100K context, a 4-bit KV cache, pictures, files, thinking, background answers. `docs/APP.md` describes it.
