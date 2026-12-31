# Bonsai Chat (current version: 0.4.0, 2026-12-30)

What the app does, how a turn works, and where it differs from `docs/PLAN.md` (owner's answers 1–39). `docs/DESIGN.md` has the design; `CHANGELOG.md` lists every version.

## 0.4.0 (2026-12-30)

The owner's four requests (`docs/PLAN.md` decision 39), then two reviews' fixes; `CHANGELOG.md` has the details.
- **Memory files for 3 chats:** a 400-word chat's memory file is about 20 MB with the 2B because 19.27 MiB is the model's fixed linear-attention state, so only the 3 most recently used chats keep one now. The copy kept for editing the last question stays only for the chat written last (so that chat takes about 40 MB).
- **The chat follows the answer** at the very bottom while you're at the bottom; touch the list to read and it stops; the ↓ button, or sending, goes back down and follows again.
- **New chat** asks only for the model, and starts at once when one model is downloaded. The KV cache is set in Settings.
- **Edit** waits while the chat has a question running or waiting. Editing a question that got no answer needs no re-read.
- **Deleting** a chat that's writing stops it, even while its model loads, and the chat goes as soon as its turn ends.
- **Settings:** Reset shows PrismML's values even in a box that's being typed in. **The chat** stays at its bottom when the keyboard opens or the composer grows.
- **"Saved" toasts** name every change still unannounced ("Temperature (thinking off) and Top-p (thinking off) saved"), and the **"Waiting" line** says whether a question here waits or one sent now would.
- **Not in this release:** the training-free loop, until PrismML's llama.cpp adds looping, and an edit that shrinks a chat that grew (to-dos in `AGENTS.md`).

**Checked:** 306 JVM tests (1 skipped, opt-in) and 10 instrumented tests, 0 failures, plus the opt-in engine test; merged coverage 92.6% of lines and 76.7% of branches; lint clean; the engine's Mac check passes; a live test on the emulator with the 2B (`CHANGELOG.md` lists what).

## 0.3.1 (2026-12-30)

The owner's four requests (`docs/PLAN.md` decision 38); `CHANGELOG.md` has the details.
- New chats' default system prompt: "You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant."
- Settings opens faster: 50 ms for the slowest frame on the emulator, down from 134–277 ms.
- Each finished settings change says "<setting> saved".
- Copy and Edit under each of your messages. Editing your last question needs no re-read: the chat keeps its memory from before it.

**Checked:**
- JVM: 248 tests (1 skipped), 91.4% of lines and 73.7% of branches.
- Emulator: 8 instrumented tests; merged with the JVM tests, 91.7% of lines and 74.4% of branches.
- Lint: no issues.
- Emulator, by hand:
  - the new prompt in Settings;
  - "Speed or memory saved" at once, and "Penalty window (thinking on) saved" once, after typing;
  - Copy and Edit under each question;
  - editing the last question ("Add 100." to "Add 200."): no re-read, and the model still had 900 in mind ("900 + 200 = 1100").

## 0.3.0 (2026-12-29)

The fixes from the 0.1.1 review (`docs/PLAN.md` decision 36), and an unsigned build for GitHub Releases. `CHANGELOG.md` has every fix. The ones people will notice:
- a large text file no longer breaks a chat: a message carries at most 350,000 characters, and a longer file is cut to 340,000 with a note;
- Stop works while the app reads and writes, and isn't shown while it saves, so a chat's memory always keeps the whole answer;
- turning the phone keeps the open chat and what was being typed;
- text files attach on Android 12 too;
- the notification's Stop stops downloads too;
- Auto keeps the speed mode the model loaded with;
- a full chat leaves a note in the chat;
- chats never go to a cloud backup.

**Checked:**
- JVM: 217 tests (1 skipped, opt-in), 90.3% of lines and 71.6% of branches.
- Lint: no issues.
- Mac engine check: 24 checks pass.
- Emulator: 8 instrumented tests plus the engine test, 90.8% of lines and 72.4% of branches merged. By hand on the emulator:
  - the 2 MB file is cut with its note, and the chat reads, stops and reopens;
  - no Stop while saving, and the memory holds the answer (256 of 8K tokens);
  - turning the phone keeps the chat and its draft;
  - status-bar icons show.

**Measured:** keeping the empty think block in past answers would skip the save step's re-read (about 13 s per 1,000 tokens on the phone). But the 2B then wrote a stray `</think>` in 29 of 60 answers. The owner decided to keep the exact form for both models (`docs/RESULTS.md`).

## 0.2.0 (2026-12-29)

Settings has an **About** section with the version and the source code link. It also has an **Open-source licenses** screen. That screen lists:
- llama.cpp (MIT), and the code compiled into its image reader: stb_image, miniaudio, SHA-256 and rotate-bits;
- the Kotlin and AndroidX libraries (Apache 2.0);
- PrismML's models, with a pointer to their own license.

Each entry shows its full license text on request. `CHANGELOG.md` has the details.

## 0.1.2 (2026-12-29)

The app is the same as 0.1.1. The repository gained:
- the Apache 2.0 license;
- build-from-source steps in the README;
- build scripts that work outside this Mac's folders.

`CHANGELOG.md` has the details.

## 0.1.1 (2026-12-29)

A patch release. Full list in `CHANGELOG.md`.
- **The owner's two reports:**
  - the home screen's **Download a model** works;
  - Settings has **Delete chat**, which asks first and deletes the whole chat, instead of "Delete memory".
- **Bugs the new tests found:**
  - the app crashed when an answer filled the chat's context (the engine lost the last token's logits when it grew);
  - every chat's first message was read twice;
  - Stop didn't stop a download;
  - the download notification and wake lock stayed on after a download finished;
  - unreadable files (such as a password-protected PDF) crashed the app;
  - a failed turn left a half-written memory for the next one;
  - "This chat is full" came about 4 seconds late;
  - the New chat dialog didn't scroll on short screens;
  - a deleted model's row could still say "on the phone".
- **Tests:** 157 JVM tests and 7 instrumented tests (there were none), plus an opt-in engine test and an opt-in live test.
  - JVM coverage: 88.9% of lines (1,351 of 1,519) and 66.3% of branches (860 of 1,298).
  - JVM and instrumented together: 89.4% of lines and 67.0% of branches.
- **The debug build is a separate app** (`io.github.lefevre7.bonsaichat.debug`). Instrumented tests install and uninstall only that one.
- **Emulator check** (4GB_Ram, API 36): all 8 instrumented tests pass, including the engine test with the 2B.
  - The 2B loaded in 1.3 s, read at 62.7 tok/s and wrote at 52.7 tok/s, using 977 MB.
  - A second run while Gradle was busy on the Mac: 26.4 and 13.7 tok/s, 1,104 MB.
  - These are emulator numbers, not the phone's.

## What it does

- **Models:**
  - Chat with Bonsai 2 2B or 4B, picked per chat; the default is the last one used.
  - Downloads come from Hugging Face (pinned commits, sha256 checked) or from a computer on the same Wi-Fi. A file already on the phone can be imported.
- **Context:** chats start at 8K tokens and grow to 32K, then 100K, when they fill up and the phone has the memory. Growing carries the chat's memory over, so nothing is re-read. When a chat can't grow, the app offers a new chat that starts with the model's summary.
- **KV cache:** 4-bit by default; 8-bit keys with 4-bit values, or 8-bit, per chat.
- **Speed or memory:**
  - *Auto* (the default) uses *Faster* when it fits in free memory, otherwise *Less memory*, and says which. Once loaded, the model keeps its mode for later chats (since 0.3.0); it moves to *Less memory* only when *Faster* no longer fits.
  - *Faster* rearranges the weights for the CPU at load.
  - *Less memory* skips that.
- **Pictures:**
  - Up to 4 per message, from the photo picker, the camera, or "Share to Bonsai Chat".
  - 512 image tokens by default; "Fine detail" uses 1,024.
  - The image reader loads the first time a chat has a picture. It can be turned off in Settings.
- **Files:** .txt, .md, code and PDF attachments. PDF text uses Android's own reader: built in from Android 15, or on 12–14 with Google's "S extension" 13. A message carries at most 350,000 characters (about 90K tokens); a longer file is cut to 340,000, with a note (since 0.3.0).
- **Thinking:** off by default, with a Think switch per chat. The thinking text folds away under each answer.
- **Chat memory:** a chat saves its memory (KV cache plus linear-attention state) to `files/chats/<id>.state` after each answer, so it continues without re-reading. Since 0.4.0 only the 3 most recently used chats keep one (about 20 MB each with the 2B and 53 MB with the 4B, however short), and only the chat written last keeps the copy for editing its last question; older chats are re-read when continued. Settings shows their sizes, with a Delete chat button for each (since 0.1.1; it asks first), and warns below 1 GB of free storage.
- **Background:** answers, long reads and downloads keep running with a notification whose Stop button stops them all. A second notification appears when an answer finishes while the app is in the background.
- **Settings:** (a toast says each change is saved, since 0.3.1)
  - samplers (PrismML's values by default, a slider and number box each, separate sets for thinking on and off);
  - answer length limits (4,096 / 8,192 tokens);
  - system prompt;
  - image reading and detail;
  - the default KV cache;
  - speed or memory;
  - About (since 0.2.0): the version, the source code link, and the open-source licenses.
- **Under each answer:** written tokens, reading and writing speed, time to first token, and context used. Tap the answer for memory and mode details.

## How a turn works (0.1.0, still true)

The engine is `native/engine.cpp`, a thin C++ layer over PrismML's llama.cpp and libmtmd, reached through `native/jni.cpp`. A turn runs on one background thread (`EngineManager.kt`):
1. Load the chat's model and context, and its memory file if there is one. With no memory file, the chat is re-read from its saved text, pictures and files, without the message being sent (0.1.1: before, that message was read twice).
2. Append the user turn in Bonsai's chat format (`ChatFormat.kt`, matching the template inside PrismML's GGUF).
3. Save a snapshot, append the answering prefix (`<think>\n\n</think>\n\n` with thinking off), and write.
4. Restore the snapshot and append the answer as the template renders history: no thinking and no think tags. The model's memory then matches what re-reading the chat would give, and thinking doesn't use up context.
5. Save the chat's memory file.

## Findings while building 0.1.0

- **About 480 MB saved:** llama.cpp reserves logits for a whole batch unless told otherwise. On the 2B that's 512 × 248,320 × 4 bytes, the ~506 MiB "compute buffer" in Bonsai Bench's runs. The engine sets `n_outputs_max = 1` (only the last token's logits are read) and uses 256-token batches.
  - The 2B's working buffer is 32 MiB at 8K and 44 MiB at 32K, instead of 513 and 537 MiB.
  - Reading speed is unchanged on the Mac CPU: 386.5 tok/s at 512-token batches, 408.5 at 256.
  - The phone should need about 480 MB less than the Bonsai Bench numbers. That's to be measured with this app.
- **Cache cells and positions differ with pictures.** A Qwen-VL picture fills 512 cache cells but moves the position by only its grid size (M-RoPE): on the Mac, n_past was 225 with 693 cells used. The app counts cells for "context used" and for growing.
- **Mac check** (`tools/build_llama.sh mac-test`, CPU only): everything passes, as follows.
  - Turns build on each other (36 × 25 = 900, then +100 = 1000).
  - Growing 8K → 32K keeps the chat.
  - Saving and reloading the chat memory works.
  - Thinking works.
  - A picture is read correctly, small print included.
- **Emulator check:**
  - Chats answer correctly: 900, then 1000.
  - A shared picture is read: "BONSAI 42" and the small print.
  - After closing and reopening the app, the chat continues from its memory file: 2000.
  - Thinking mode works (91 → "no").
  - The Models and Settings screens show no crashes.
  - Not tried on the emulator: camera, PDF, a long chat growing to 32K and 100K, the summary, background notifications. They need the phone.

## Differences from the plan

- **One process:** the engine runs inside the app process, kept alive by a foreground service, not in a separate process. Every message and each chat's memory file is saved as soon as it's written, so a crash loses at most the answer being written.
- **No drafting yet:** n-gram drafting gave +10% only on copying, and the 4B's draft layer wasn't measured on the phone. Both are left for a later version.
- **No PrismML key bias:** it recovered 10–14% of the 4-bit drift, under answer 10's "most of the loss".
- **GPU off:** Vulkan crashes on the Adreno 660 (answer 33A).
- **No extra libraries:** the app uses Android's own SQLite, PDF reader and image decoding, and a small Markdown renderer of its own. Nothing new was downloaded: the Gradle build runs offline.

## Build

```bash
tools/build_llama.sh jni   # engine + llama.cpp libraries into app/src/main/jniLibs
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew --no-daemon --offline assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`; copy it to `build-out/serve/bonsai-chat-<version>.apk` for the phone.

- 0.4.0, for the phone and GitHub pre-releases (debug key): sha256 `e8c7026e08a8c1c1cec117e59305e340f43e4138391b22cff3384f8c1bf2b188`, 29,239,494 bytes; notes in `build-out/release/RELEASE_NOTES-0.4.0.md`.
- 0.3.1 (debug key): sha256 `e632f87d31da3fdbfb4e215e32095d18e3edc51a3ca878e1a3a3445d6d22bd1e`, 29,215,442 bytes (in `build-out/old-apks/`).
- 0.3.0, for the phone (debug key): sha256 `5fe9c25af9e23c4370c2068154079cb438aeea037df297183e329b7b3086ae2d`, 29,147,222 bytes (in `build-out/old-apks/`).
- 0.3.0, unsigned (`build-out/old-apks/`): sha256 `a952930e17f27417ade4b8fcf1d0615a59eb548288ff1125ed6ff8f5d57b758e`, 29,139,030 bytes.
- 0.2.0: sha256 `3d818ae4fd743a8e074e8b279da510d5bf3ede34dd3d1b39436a41dd9a2cadf4`, 29,119,162 bytes (in `build-out/old-apks/`).
- 0.1.1: sha256 `f79aa3435fa22119a84070415a8340c17f9d9696d31eaf80b60349eaf18503cc`, 29,084,272 bytes (in `build-out/old-apks/`; 0.1.2 is the same app).
- 0.1.0: sha256 `924acf2cfa361d516687b04ad60d0088673c3910345c55bc1f4015f7739ccb38`, 29,070,144 bytes (moved to `build-out/old-apks/`).

Tests: see `AGENTS.md` ("Run the tests").
