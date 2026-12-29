# Changelog

Every change bumps the version (`AGENTS.md`): **major** when it breaks what people have or removes a feature, **minor** for a new feature or a change people will notice, **patch** for fixes, tests, docs and internal changes. `versionCode` goes up by 1 each time.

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
