# AGENTS.md: Bonsai Chat

An Android app for chatting with PrismML's Ternary Bonsai 2 (2B or 4B) on the phone. It uses PrismML's llama.cpp fork on the CPU. It offers 8K, 32K and 100K context, a 4-bit KV cache whenever possible, and image reading built in.

**Read first:**
- `docs/DESIGN.md`: how the app is built and why;
- `docs/PLAN.md`: the owner's decisions (1–39), the model files, the memory estimates and the test plans;
- `docs/APP.md`: what the current version does;
- `CHANGELOG.md`: every version.

**Status (2026-12-31):** Bonsai Chat 0.4.0 (versionCode 7): memory files for the 3 most recently used chats only (rules in `data/MemoryFiles.kt`), the chat following the answer as it's written (with a ↓ button), and New chat asking only for the model (`docs/PLAN.md` decision 39), plus two reviews' fixes. Before it, 0.3.1 (decision 38) and 0.3.0 (decision 36). It is checked on the Mac (engine), on the JVM, with lint, and on the 4GB_Ram emulator (instrumented tests plus the opt-in engine test). It has not been tried on the owner's phone yet.

## To do

- **The training-free loop** (owner, 2026-12-30; decision 39.1): add it a few weeks after PrismML's llama.cpp pull request #509 ("fixed-pass looping for qwen35", open since 2026-12-03) is merged into the fork, so the app's engine can take it from there instead of carrying its own C++.
  - What it is: the owner's `lef7/Ternary-Bonsai-2-2B-Looped` and `-4B-Looped` on Hugging Face (MLX, no weights): layers 4–15 (2B) or 4–19 (4B) run a second time, keeping a quarter of the change (`h = h + 0.25 × (band(h) − h)`), each pass with its own memory. The loop study's notes are in `~/AndroidStudioProjects/gemma-lab/bonsai2/docs/LOOP_RESULTS.md`.
  - Its measured gain is small: on the 114 app checks the 2B scored 97 against 94 plain and the 4B 101 against 103; the four public benchmarks gave +0.75 for the 2B (p = 0.53) and +1.4 overall for the 4B (p = 0.017).
  - Its cost (estimates): 1.5× the layer work per token (the 2B writing about 21 instead of 31 tokens a second on the S21 FE), and 50% more KV cache and linear-attention state, so memory files about 30 MB instead of 20.
  - Before building it, ask the owner again: on or off by default, per chat or for all; built in or downloaded with the model; checking it against the MLX version on the Mac.
- **An edit that shrinks the chat** (owner, 2026-12-31; decision 39.11): editing away a long question that grew a chat to 32K or 100K leaves it at that size. With the 2B and a 4-bit cache, 100K is 3,456 × 100,000 = 345.6 MB of cache at every load of that chat, which can fail on a phone with less free memory. To build it: when the kept memory (`.prev`) is restored, use the smallest size that fits it. First add a check to `native/engine_test.cpp` that a memory file saved at 32K loads into 8K (only 8K into 32K is checked today), then ask the owner.

## Every change (each PR, or each commit to main)

1. **Run the tests**, and don't commit while any fails:
   - always: `./gradlew --offline testDebugUnitTest jvmCoverageVerification lintDebug` (lint warnings fail too; an exception needs the owner's OK and a reason in `app/lint.xml`);
   - when screens, the service, storage or the engine manager change: also `./gradlew --offline mergedDebugCoverageVerification`, with an emulator or phone connected (see "Run the tests");
   - when `native/` changes: also `tools/build_llama.sh mac-test` (all PASS), then `tools/build_llama.sh jni`, then the opt-in engine test on an emulator or phone.
2. **Bump the version** in `app/build.gradle.kts`: `versionCode` goes up by 1, and `versionName` goes up by one of:
   - **major** (1.0.0 → 2.0.0): breaks what people already have, or removes a feature. Examples: chats, memory files or settings that no longer open; a database change without an upgrade step.
   - **minor** (0.1.1 → 0.2.0): a new feature, or a change in behaviour people will notice.
   - **patch** (0.1.1 → 0.1.2): fixes, tests, docs and internal changes.

   Bump once per PR (or commit), not once per file. When unsure between two levels, take the higher one.
3. **Write it down:**
   - add the version to `CHANGELOG.md` and to `docs/APP.md`;
   - update `docs/DESIGN.md` when the architecture changes;
   - update this file when the commands or rules change.
4. **Coverage minimums only go up.** They are in `app/build.gradle.kts`: `jvmCoverageVerification` and `mergedDebugCoverageVerification`. Raise them when coverage grows. Never lower them, or remove tests, to make a change pass. Ask the owner first.

## Rules

- **Downloads:** ask the owner before any download (model files, source code, Gradle or Python packages), and name the file, source and size.
  - Keep downloaded data in its own folder.
  - Run Python that reads it with `-I`.
  - Gradle runs `--offline`, with libraries already in this Mac's cache only.
- **Git:** the repository is public at https://github.com/lefevre7/BonsaiChat (branch `main`). Commit locally at milestones; push only when the owner asks. Push as the owner's `lefevre7` account: the remote URL carries the user name (`https://lefevre7@github.com/…`), because the GitHub CLI here is logged in to a work account. End commit messages with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never commit secrets, models, APKs or the owner's private details: everything here is public.
- **Models:** never requantize, fine-tune or train. Use PrismML's files as published (pinned commits, sha256 checked).
- **Other apps:** don't change StockSignal, XCalendar or ListenAndLearn from here.
- **Questions:** the owner answers numbered questions with lettered options (A = the recommendation). Ask before building anything not in `docs/PLAN.md`.
- **Numbers:** show every number cited and explain terms in plain words.
- **Other people's phones:** the app is for them too. Never hard-code the owner's phone; read the memory, CPU features and GPU of each phone.
- **Licenses in the app:** whenever llama.cpp, `native/` or a library changes, update the notices: the list `OpenSourceNotices` in `ui/LicensesScreen.kt`, and its texts in `app/src/main/assets/licenses/`. Check what the release build really ships:
  - the native side with the NDK's `llvm-nm` on the unstripped `third_party/llama.cpp/build-android/bin/*.so`. On 2026-12-29 libmtmd held stb_image, miniaudio, and SHA-256 with rotate-bits; not xxHash, SHA-1 or the video helper;
  - the Java side with `./gradlew --offline :app:dependencies --configuration releaseRuntimeClasspath`. All of it was Apache 2.0.

  Copy each license text word for word from its source.
- **Tests must not fill the disk.** Fake model files must be sparse (`TestData.fakeDownload` writes one byte at the end, then checks with `du`). Never use `RandomAccessFile.setLength` for that: on macOS it writes every byte. On 2026-12-29 a test run wrote about 880 MB per test this way and filled the Mac's disk.

## Build and run

Use Android Studio's Java for every Gradle command:
`export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`

1. **Engine libraries** (only after `native/` or llama.cpp changes): `tools/build_llama.sh jni`. It builds `native/engine.cpp` and `native/jni.cpp` with the NDK and copies them, with llama.cpp's stripped libraries, into `app/src/main/jniLibs/arm64-v8a/`. Before that:
   - `tools/build_llama.sh android` builds llama.cpp for Android;
   - `tools/build_llama.sh strip` strips the libraries into `build-out/android-arm64`.

   The script never downloads. Set `ANDROID_NDK` if the NDK isn't in `~/Library/Android/sdk/ndk/28.2.13676358`; `README.md` says where the sources come from.
2. **The app:**
   - Release, for the phone: `./gradlew --no-daemon --offline assembleRelease` makes `app/build/outputs/apk/release/app-release.apk`. It's signed with the debug key so it sideloads; app id `io.github.lefevre7.bonsaichat`.
   - **GitHub pre-releases** (decision 38) use the debug-signed release build: copy it to `build-out/serve/bonsai-chat-<version>.apk` as for the phone, and write `build-out/release/RELEASE_NOTES-<version>.md` with its sha256. The owner publishes.
   - Unsigned release, kept for a future signed release: `./gradlew --no-daemon --offline assembleUnsignedRelease` makes `app/build/outputs/apk/unsignedRelease/app-unsignedRelease-unsigned.apk`: the same app with no signature, for the owner to sign. Copy it to `build-out/release/bonsai-chat-<version>-unsigned.apk` with its sha256. It can't be installed until it's signed, and a phone with the debug-signed build must uninstall that first (different signatures).
   - Debug: `./gradlew --no-daemon --offline assembleDebug` makes a separate app, `io.github.lefevre7.bonsaichat.debug` ("Bonsai Chat (debug)"), with coverage turned on. Tests use this one.
3. **On the emulator:**
   - start it: `~/Library/Android/sdk/emulator/emulator -avd 4GB_Ram -no-window -no-audio -no-snapshot-save -gpu swiftshader_indirect` (API 36, arm64, 2 GB of memory despite its name, 6 GB of storage, about 5 GB free after the 2026-12-29 wipe). `swiftshader_indirect` draws on the CPU and leaves the Mac's GPU to the looped-Bonsai study;
   - it cold-boots in about 25 s. Keep `-no-snapshot-save`: a saved Quickboot state costs 2 GB on the Mac and makes the emulator forget everything written after it (see Gotchas);
   - install: `adb install -r app/build/outputs/apk/release/app-release.apk`.
   - Models can be pushed instead of downloaded. Push the file to `/data/local/tmp/`, then use the app's Import button, or the engine test's copy step.
4. **On the owner's phone:**
   - copy the APK to `build-out/serve/bonsai-chat-<version>.apk`;
   - run the Wi-Fi server only while the owner tests, with Apple's Python: `/usr/bin/python3 -I -u tools/serve_test_files.py --dir build-out/serve --results bench/results/phone`;
   - the owner opens `http://<Mac's IP>:8765` on the phone.
5. **The engine on the Mac:** `tools/build_llama.sh mac-test` runs `native/engine_test.cpp` on the CPU: turns, growth (also mid-answer), memory files, thinking, a picture. The Mac's GPU is shared with the looped-Bonsai study; ask it before using the GPU.

## Run the tests

| What | Command | Needs |
|---|---|---|
| JVM tests (unit, parameterized, MockK, coroutines, Robolectric, Compose UI, MockWebServer, integration) | `./gradlew --offline testDebugUnitTest` | nothing; about 1 minute |
| Lint (warnings fail too) | `./gradlew --offline lintDebug` (report: `app/build/reports/lint-results-debug.html`; accepted exceptions: `app/lint.xml`) | nothing |
| JVM coverage report and minimums | `./gradlew --offline jvmCoverageVerification` (report: `app/build/reports/jacoco/jvmCoverageReport/html/index.html`) | nothing |
| Instrumented tests (UI, notifications, database schema, PDF) | `./gradlew --offline connectedDebugAndroidTest` | an emulator or phone; installs and then uninstalls the debug app only |
| Merged coverage and minimums | `./gradlew --offline mergedDebugCoverageVerification` (report: `app/build/reports/jacoco/mergedDebugCoverageReport/html/index.html`) | an emulator or phone |
| Opt-in engine test with the 2B (speed in logcat, tag `BonsaiEngineTest`) | `adb push models/Ternary-Bonsai-2-2B-gguf/Ternary-Bonsai-2-2B-PQ2_0.gguf /data/local/tmp/bonsai-chat/`, then `./gradlew --offline connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.engine=true` | an emulator or phone with 1.5 GB free |
| Opt-in live test: the pinned Hugging Face links (reads the first 1 KB of each of the 4 files) | `./gradlew --offline testDebugUnitTest -Pbonsai.live=true --tests '*LiveTest'` | internet; ask the owner first |
| The C++ engine | `tools/build_llama.sh mac-test` | the 2B's two files in `models/Ternary-Bonsai-2-2B-gguf/`, the Mac build of llama.cpp (`tools/build_llama.sh mac`), ffmpeg |

**Where tests go.**
- JVM tests live in `app/src/test/kotlin/…`, grouped by package (`engine`, `data`, `util`, `ui`, `integration`, `live`).
- Instrumented tests live in `app/src/androidTest/kotlin/…`.
- Helpers:
  - `testutil/FakeLlm.kt` is a fake engine that follows the C++ engine's rules. Its `memory` is the text the model would have read.
  - `testutil/TestData.kt` holds builders: chats, pictures, small model files, sparse "downloaded" models, and `engineManager(fake)`.
- A new feature comes with tests at the right level. A bug fix comes with a test that fails without the fix.

## Layout

- `docs/`:
  - `DESIGN.md`: the design;
  - `PLAN.md`: decisions, files, engine, memory, tests, risks;
  - `APP.md`: the current version;
  - `SPEED_TEST.md`: Bonsai Bench 0.2.0/0.2.1, the llama.cpp speed test for the phone;
  - `RESULTS.md`: measurements.
- `CHANGELOG.md`: versions.
- `LICENSE`: Apache License 2.0. `README.md` says how others build the app, and notes llama.cpp's MIT license and the models' own license.
- `app/`: the Android app (Kotlin, Compose, Android's own SQLite).
  - The engine is used from one thread in `engine/EngineManager.kt`, through the `engine/Llm.kt` interface.
  - The chats' memory files and their rules (what's kept for editing, what an edit restores, which 3 chats keep a file) are in `data/MemoryFiles.kt`, tested on the plain JVM by `MemoryFilesTest`.
  - The chat format is in `engine/ChatFormat.kt`.
- `native/`: the engine (`engine.cpp`, over llama.cpp and libmtmd), its JNI bridge (`jni.cpp`) and its Mac check (`engine_test.cpp`).
- `tools/`:
  - `build_llama.sh`: targets `mac`, `android`, `strip`, `jni`, `mac-test`;
  - `serve_test_files.py`: the Wi-Fi server, a copy of bonsai2's that also lists `.gguf` files.
- `bench/`:
  - `mac/kv_quality.py`: KV-cache quality on the Mac (KLD, 30 app prompts, long-context recall);
  - `results/`;
  - `bonsai-bench-0.2.0.patch` and `bonsai-bench-0.2.1.patch`: the speed test's changes to `gemma-lab/bonsai2/android` (0.2.0 against 0.1.4, then 0.2.1 against 0.2.0). Change that folder only after agreeing with the looped-Bonsai session.
- Not in git:
  - `third_party/` (sources and their tarballs);
  - `models/` (PrismML's GGUFs);
  - `build-out/`: `android-arm64` (stripped libraries), `bench-staging`, `serve` (what the phone downloads), `engine-test`, `mac-quality`.

## Gotchas

- **The 4GB_Ram emulator** is shared with XCalendar and StockSignal. Until 2026-12-29 it booted into a Quickboot state saved on 17 April 2026, so every boot threw away the last session's changes (pushed models, installed apps). Its disk file had grown to 11.6 GB, plus 2.1 GB for the saved memory: the file grows with every write and never shrinks. The owner had it wiped on 2026-12-29: the folder went from 13 GB to 1.4 GB, and XCalendar's and StockSignal's installs on it went too. With no saved state, files now stay between boots, and the 4B engine test fits (about 2.5 GB: 1.27 GB pushed plus 1.27 GB copied into the app).
- **Two apps on one phone:** the debug build is a separate app (`….debug`). `connectedDebugAndroidTest` installs and uninstalls only that one, so it can't delete the real app's chats and models.
- **Offline cache:** test libraries must use versions already cached.
  - Espresso is pinned to 3.7.0 in JVM tests: Compose's test library asks for 3.5.0, whose jsr305 2.0.2 isn't cached.
  - JaCoCo is held at 0.8.13: something asks for 0.8.14, which isn't cached.
  - `org.json:json` isn't resolvable offline. Robolectric provides the real org.json, so JSON tests run under Robolectric.
- **Compose tests:**
  - The New chat button (an extended FAB) keeps its label outside the merged semantics tree: find it with `useUnmergedTree = true`.
  - Find dialog buttons with `hasAnyAncestor(isDialog())` when the screen behind has the same text.
  - The rules come from `androidx.compose.ui.test.junit4.v2` (the older ones are deprecated). A text box whose text changes as it's typed in is found by its place (`onAllNodes(hasSetTextAction())[i]`), not by its text.
- **Stop rules:** a Stop (`Llm.cancel`) stays until `resetCancel()`, which the manager calls as each turn's reading starts, and is ignored while the manager saves a turn (`setCancellable(false)`). `FakeLlm` follows the same rules; its `onRead` hook lets a test press Stop in the middle of a read.
- **Device tests start empty:** `AppDeviceTest` deletes the debug app's models and chats before and after each test. Pushed models for the engine test stay in `/data/local/tmp/bonsai-chat/`.
- **Drafts:** each chat's composer lives in `BonsaiApp.draft(id)`, not in the screen, so a turn of the phone keeps it. An edit (`Draft.startEditing`) keeps what the composer held before and brings it back after.
- **Settings is a lazy list:** tests scroll with `onNode(hasScrollToNodeAction()).performScrollToNode(...)` before using an item, and wait (`waitUntil`) for the storage and phone numbers, which come from a background thread. Number boxes have test tags (`number Temperature (thinking off)`).
- **MockK in a sandboxed shell:** if every MockK test fails with "Could not self-attach to current VM", the shell can't let the test JVM attach MockK's agent. Run Gradle outside the sandbox and with `--no-daemon` (a daemon started inside it passes the limits to its test JVMs).
- **Device test reports:** AGP's XML report lists a JUnit assumption failure (a skipped test) as a failure, though the build passes. That's why the engine test is left out with an annotation (`@OnDeviceEngine`) instead of skipped.
- **Broken test results:** a crashed test run can leave Gradle's binary results unreadable ("Java heap space" in `getPreviousFailedTestClasses`). Delete `app/build/test-results/testDebugUnitTest` and run again.
- **No saved logits:** this llama.cpp keeps no logits in any saved state. `Engine::grow_context` carries the last token's logits itself, so writing can go on after growing mid-answer (0.1.0 aborted there).
- **Vulkan flags:** every Vulkan tool needs `-dev Vulkan0` or `-dev none`. Otherwise a CPU run may still offload work to the GPU.
- **glslc:** the NDK's glslc lacks `GL_EXT_integer_dot_product`. That may slow Vulkan's quantized matrix products; a newer glslc would be a new download.
- **llama.cpp's command-line tools:** llama-completion ignores `--chat-template-kwargs`, and its `-rea off` doesn't stop thinking. Use llama-server with `chat_template_kwargs: {"enable_thinking": false}`.
- **Repacking memory:** weight repacking ("Faster") roughly doubles CPU memory while loading. llama-bench peaked at about 1.16 GB for the 2B on the emulator.
- **Image tokens:** llama.cpp warns that Qwen-VL models want at least 1,024 image tokens for grounding (pointing at things). 512 is fine for describing a picture.
- **Timing on the Mac:** time speed runs only while the Mac's GPU is free. A q4_0 run that overlapped the loop study's 27B job looked 7× slower. With the GPU free, the 4B writes at 82.4 tok/s with q4_0 and 89.7 with f16. 8-bit keys with 4-bit values really is slow to read on Metal: about 52 tok/s at 100K.
