# Bonsai Chat: plan

**Status (2026-12-28, evening):**
- The owner answered all 31 questions and approved the downloads.
- Downloaded and checked: PrismML's four GGUF files (sha256 match), the llama.cpp fork source and Vulkan-Headers.
- llama.cpp is built for the Mac and for Android (`tools/build_llama.sh`).
- Bonsai Bench 0.2.0, the phone speed test, is built, checked on the emulator, and applied in `gemma-lab/bonsai2/android` with the loop study's OK. It's ready for the owner; `docs/SPEED_TEST.md` explains it.
- The Mac quality test (`bench/mac/kv_quality.py`) is running. Results go to `bench/results/mac/`.
- Phone, first try (0.2.0): llama.cpp on the CPU reads 78.7 and writes 31.2 tok/s (LiteRT-LM GPU: 224.8 / 10.3). Vulkan crashed and an 8-thread step stalled. 0.2.1 (2026-12-29) adds time limits, big cores only, its own CPU/GPU choice, and a Vulkan diagnosis.
- Phone, second try (0.2.1, 2B, CPU): 100K works with 4-bit KV (73.5 / 26.5 tok/s, 1,519 MB peak). The KV type barely changes speed, heat halves speed after about 5 minutes, and Vulkan crashes in buffer allocation with every memory setting. `docs/RESULTS.md` has the numbers.
- **Bonsai Chat 0.1.0 is built (2026-12-29),** CPU only, after the owner's 32A, 33A and 34A. It's checked on the Mac and the emulator; `docs/APP.md` describes it and its differences from this plan. The engine reserves logits for one token, which saves about 480 MB.
- **0.1.1 (2026-12-29):** the owner's two reports fixed (Download button, Delete chat). Tests of the kinds StockSignal has were added (157 JVM, 7 instrumented, plus opt-in engine and live tests); they found a crash when an answer outgrows its context, a doubled first read, and download Stop/notification bugs, all fixed. `docs/DESIGN.md` and `CHANGELOG.md` are new.

## Goal

An Android app for chatting with PrismML's Ternary Bonsai 2 (2B or 4B). It runs on the phone and works offline. It should have:
- long context: 8K, 32K or 100K tokens;
- a 4-bit KV cache (the model's memory of the chat so far);
- image reading built in.

It must work on the owner's Galaxy S21 FE and on other people's phones.

## Decisions (owner's answers, 2026-12-28)

| # | Topic | Decision |
|---|---|---|
| 1, 24 | Engine | llama.cpp (PrismML's fork). It runs on the CPU on every phone, and on the GPU through Vulkan wherever a quick self-test passes. LiteRT-LM stays out. If Vulkan fails on the owner's phone, ask the owner before adding it. |
| 2 | Order | Speed test on the owner's phone first (Bonsai Bench 0.2.0), then build the app. |
| 3 | GPU test | The speed test tries Vulkan. |
| 4 | 4B file | PrismML's 4B file with the built-in MTP draft layer (it guesses the next 2 tokens). |
| 26 | 2B drafting | PrismML made no draft layer for the 2B, and training one is out. The smallest Qwen3.5 (0.8B, 563 MB in 4-bit) is bigger than the 2B itself. The speed test tries llama.cpp's draft-free n-gram modes on both models instead. |
| 5 | Image reader | PrismML's Q8_0 mmproj file. |
| 6 | Weight proof | None. Trust PrismML's GGUF files. |
| 7 | Owner's testing | Model files come from the Mac over Wi-Fi (`gemma-lab/bonsai2/tools/serve_test_files.py`). |
| 28 | Other people | The app downloads from Hugging Face (pinned commits, sha256 checked) and can import a file already on the phone. |
| 8 | Context | 8K (8,192), 32K (32,768) and 100K (100,000 tokens). New chats start at 8K. |
| 9, 25 | KV cache | 4-bit whenever possible; 8-bit selectable per chat. If a backend can't do 4-bit, fall back to 8-bit, then 16-bit. |
| 10 | 4-bit kind | Plain `q4_0` for keys and values. PrismML's key bias and the 8-bit-key/4-bit-value mix are added only if they're easy and recover most of the quality loss; the Mac quality test decides. |
| 11 | Too-big combinations | Show the memory estimate and let the user try. |
| 12 | Full chat | Grow to the next context size if the phone can take it. The chat's memory carries over, so nothing is re-read. |
| 27 | Can't grow | Offer a new chat that starts with a summary of the old one, written by the model. |
| 13 | Image reader | On by default and loaded at a chat's first image. It can be turned off in Settings. |
| 14 | Image input | Photo picker, camera, and "Share to" from other apps; up to 4 images per message. |
| 15 | Image detail | 512 image tokens by default; "fine detail" is 1,024 (one token covers about 32×32 pixels). |
| 16 | Thinking | Off by default, with a Think switch in the chat bar. |
| 17 | Model choice | Picked at the start of each chat. The default is the last-used model, or the last downloaded if none has been used. |
| 18 | Chat memory | Save the model's memory (KV state) for every chat. |
| 31 | Storage | Never delete saved memory automatically. Warn when storage runs low; Settings shows sizes and has delete buttons. |
| 19 | Attachments | .txt, .md, code and PDF files. |
| 20 | Background | Answers and long reads keep running in the background. |
| 21 | Stats | A stats line under each answer. |
| 22 | Identity | "Bonsai Chat", package `io.github.lefevre7.bonsaichat`, this repository. |
| 23 | Git | Local commits at milestones; never pushed unless the owner asks. |
| 29 | Distribution | Google Play or APK is decided later; keep both possible. |
| 30 | Devices | Android 12+ (minSdk 31), arm64-v8a only. |
| 32 | Speed or memory (owner, 2026-12-29) | A user setting: **Faster** (llama.cpp rearranges the weights at load: on the phone, 2.8× faster reading and 1.8× faster writing) or **Less memory** (no rearranging). Default (32A): Faster, unless free memory can't fit it; then Less memory, with a message. The user's choice always wins. |
| 33 | GPU | CPU only for now. Retry Vulkan with a later llama.cpp release. |
| 34 | Next step | Build the app; the 4B is tested inside it. |
| 35 | Delete chat (owner, 2026-12-29) | Settings' per-chat button is **Delete chat**: it asks first, then deletes the whole chat (messages, pictures, memory file). Deleting only the memory file stays in the chat's ⋮ menu. Built in 0.1.1. |
| 36 | Review fixes (owner, 2026-12-29, all A) | The 0.1.1 review's 24 answers, built in 0.3.0: |
| 36.1 | Scope | Fix every bug the review found. |
| 36.2 | Attachment limit | One message carries at most 350,000 characters (about 90K tokens, what a 100K chat can read). A longer file is cut to 340,000, with a note, so a question still fits. |
| 36.3 | Stop while saving | Stop is hidden while a turn is saved, and saving can't be stopped. |
| 36.4 | Notification Stop | Stops the answer and the downloads. |
| 36.5 | Auto mode | Keeps the mode the model loaded with (no reload between chats); it moves to Less memory only when Faster no longer fits. Mapped weights aren't counted twice. |
| 36.6 | Re-reading a chat | Only questions that got an answer are re-read, as the memory holds them. |
| 36.7 | Chat full | A note stays in the chat, as well as the dialog. |
| 36.8 | Delete while writing | The answer is stopped first, then the chat (or its memory file) is deleted. |
| 36.9 | Image reader | Freed when picture reading is turned off. |
| 36.10 | Saving speed | Measure on the Mac whether keeping the empty think block in past answers (no re-read) changes answers, before deciding (`docs/RESULTS.md`). Measured: the 2B then wrote a stray `</think>` in 29 of 60 answers; the 4B was unaffected (59 of 60 the same). **Owner's decision (2026-12-29): keep the exact form for both models**, re-read included. |
| 36.11 | Backup | No cloud backup; moving to a new phone (device-to-device) brings everything. |
| 36.12 | Plain HTTP | Kept for the Wi-Fi computer (sha256 protects the files), with a comment. |
| 36.13 | Share-to | Only `content://` addresses are read. |
| 36.14–36.21 | Process | Lint at every change (warnings fail it; decided exceptions in `app/lint.xml`); no Android 37 yet; coverage minimums keep rising; tests use the current Compose test rules; device tests start with no models or chats; the fake engine follows the engine's Stop rules; all the small fixes; unused code removed. |
| 36.22–36.24 | Release | A minor version (0.3.0, since another session's licenses screen took 0.2.0); one local commit, not pushed; the APK goes to `build-out/serve` for the phone test. |
| 37 | GitHub release (owner, 2026-12-29) | A separate `unsignedRelease` build type makes the unsigned APK (same app id, minify off); the debug-signed `release` stays for phone tests. Open-source notices live in Settings (the licenses screen). Claude builds and commits locally; the owner signs, pushes and publishes. |
| 38 | Pre-releases (owner, 2026-12-30) | GitHub pre-releases use the debug-signed test build from `build-out/serve` (it installs; the unsigned one doesn't until signed). The `unsignedRelease` build type stays for a future signed release (38.16). Claude writes each release's notes in `build-out/release/` for the debug-signed APK (38.17). |
| 38.1–38.4 | System prompt | New default: "You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant." (the owner's words). A saved prompt still equal to the old default moves to it; one the user wrote stays. Existing chats keep their own prompt. The summary step and "Continued" chats use the new one. Not measured (38.5B). |
| 38.6–38.7 | Settings speed | It took about 5 s on the owner's phone every time. Fixed: Settings is a lazy list (only what's on screen is built), storage and phone numbers are read off the main thread (when Settings opens and when the chats change), and the free-storage call no longer runs at every redraw. Emulator: 134–277 ms → 50 ms for the slowest frame after the tap. |
| 38.8–38.10 | Saved toasts | One toast per finished change, naming the setting ("Temperature (thinking off) saved"): buttons, the switch and Reset at once; sliders when let go; text boxes 1 s after typing stops; none while a box holds no number. The Wi-Fi address on the Models screen too. |
| 38.11–38.14 | Copy and Edit | "Copy" and "Edit" under each of the user's messages. Editing puts the message back in the composer; sending replaces it and deletes what followed. The memory from before the last question is kept (`<id>.prev`, a rename, no extra writing), so editing the last question needs no re-read; an earlier one is re-read. A dialog says how many messages will go. Edit is off while that chat writes. |
| 38.15 | Version | 0.3.1 (a patch, the owner's choice). |
| 39 | 0.4.0 (owner, 2026-12-30) | The owner's next four requests: |
| 39.1 | The loop | The training-free loop (`lef7/Ternary-Bonsai-2-{2B,4B}-Looped`) waits for a later release: a few weeks after PrismML's llama.cpp PR #509 is merged. A to-do in `AGENTS.md`. |
| 39.2 | Memory files | A chat's memory file is about 20 MB with the 2B however short (19.27 MiB is the linear-attention layers' fixed state, as 32-bit floats; each token adds 3,456 bytes), and compressing saves 6%. **Only the 3 most recently used chats keep a memory file** (by when it was last written); older chats are re-read when continued. This replaces answer 31B ("never deleted automatically"). |
| 39.3 | Kept memory | The memory from before a question (`<id>.prev`, 38.12) stays only for the chat written last (6A). |
| 39.4 | Not now | Saving the fixed state at half precision (7A). Existing files follow the new rules from the next answer on, not at startup (8B). |
| 39.5 | Scrolling | The chat follows the answer at the very bottom while the list is at the bottom; scrolling up stops it; a ↓ button goes back down and follows again; a chat opens at its bottom (9A). |
| 39.6 | New chat | Only the model choice; the KV cache comes from Settings. With one model downloaded, New chat starts the chat at once (10A). |
| 39.7 | Reviews | Two subagent reviews in turn (report only; Claude fixes), then a live test on the emulator (11A). Version 0.4.0. |
| 39.8 | Sending | Sending a question or an edit goes back to the bottom and follows the answer, even when scrolled up to read (owner, after review 1). |
| 39.9 | Toasts | A change made while another setting's "saved" toast still waits names both: "Temperature (thinking off) and Top-p (thinking off) saved" (owner, 2026-12-31, after review 2). |
| 39.10 | Waiting line | While another chat writes: "Waiting: another chat is writing." only when a question of this chat waits; otherwise "Another chat is writing; a question sent here waits for it." (owner, 2026-12-31). |
| 39.11 | Edit size | An edit doesn't shrink a chat that grew to 32K or 100K: not in 0.4.0, a to-do in `AGENTS.md` (owner, 2026-12-31). |
| 39.12 | Memory files | The memory-file rules move out of `EngineManager` and `Db` into `data/MemoryFiles.kt`, with plain JVM tests, in 0.4.0 (owner, 2026-12-31). |
| — | Samplers | PrismML's values are the defaults. Every value can be changed with a slider or a number field on a settings screen. |

**PrismML's samplers:**
- With thinking: temperature 1.0, top-p 0.95, top-k 20, min-p 0, presence penalty 1.0, repetition penalty 1.0.
- Without: 0.7, 0.8, 20, 0, 1.5 and 1.0.
- Penalties apply over the last 64 tokens.

**Other defaults:**
- System prompt "You are a helpful assistant" (editable).
- Answers up to 8,192 tokens with thinking and 4,096 without.

## Model files

From PrismML on Hugging Face, pinned:
- `prism-ml/Ternary-Bonsai-2-2B-gguf` @ `a6032a5089ac27e96be3a80c7b42d1ad0bd89887` (2026-11-04);
- `prism-ml/Ternary-Bonsai-2-4B-gguf` @ `50ebba61be85e5be07e8083db468ace0fc1bac43` (2026-11-04).

| File | Bytes | sha256 |
|---|---:|---|
| `Ternary-Bonsai-2-2B-PQ2_0.gguf` | 517,312,992 | `d5f01a4ecaf49239653308ee732ad1a0c5f802c0ddb997549fc7b694c8b45928` |
| `Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf` | 364,664,352 | `ac9934e8d7966d0d62442c202ec8fdad99a045dea79366c1a4a246a46f5c0533` |
| `Ternary-Bonsai-2-4B-PQ2_0-MTP-Q8_0.gguf` | 1,274,642,176 | `0acf517de1dc3d85c403a60df6b8b07a4878ac174f368d4390be98406a4d6c0d` |
| `Ternary-Bonsai-2-4B-mmproj-Q8_0.gguf` | 366,894,624 | `db939d5f9b7014137810205e91d05e5f54afd72b0b3af9d33bd7d82f7906a55d` |

PQ2_0 is PrismML's packing for CPUs: ternary weights, one fp16 scale per 128. Only the fork reads it.

**Licenses:**
- Bonsai 2: Apache 2.0.
- llama.cpp: MIT.
- PdfBox-Android: Apache 2.0.

## Engine

- **Source:** PrismML's llama.cpp fork (`https://github.com/PrismML-Eng/llama.cpp`), release `prism-b12397-30256a2` (2026-12-24), built from source with the Android NDK r28c.
- **CPU:** build several CPU versions (plain ARMv8, dotprod, i8mm, SVE) and load the best one for each phone at run time. Check whether the fork's build does this for Android; if not, build the versions ourselves.
- **GPU:** Vulkan, with a self-test the first time on each phone:
  - load the model, run a short prompt, compare with the CPU's answer, time it;
  - fall back to the CPU on any failure or if it's slower.
- **KV cache:** flash attention on, `q4_0` keys and values. Fallback order: `q8_0`, then `f16`.
- **Images:** libmtmd with the Q8_0 mmproj, at 512 or 1,024 image tokens.
- **Drafting:** the 4B's MTP layer (`draft-mtp`, depth 2 per PrismML) and the n-gram modes (`ngram-simple`, `ngram-map-k`, `ngram-mod`, `ngram-cache`). Each is used only where the speed test shows a gain.
- **Chat memory:** save and restore it per chat (llama.cpp's sequence state). Growing a chat means:
  - save the state;
  - free the context;
  - create the bigger context;
  - restore the state.

  It may happen mid-answer: pause, grow, continue.

## Memory (my estimates; MB = 1,000,000 bytes)

**KV per token:**
- 2B: 6,144 numbers (6 full-attention layers × 2 KV heads × 256 × keys and values).
- 4B: 16,384 numbers (8 × 4 × 256 × 2).
- Bytes per number: `q4_0` stores 32 numbers in 18 bytes and `q8_0` in 34 bytes; `f16` takes 2 bytes each.

The linear-attention layers keep a fixed-size state instead: 20 MB for the 2B, 53 MB for the 4B.

| | 2B 8K | 2B 32K | 2B 100K | 4B 8K | 4B 32K | 4B 100K |
|---|---:|---:|---:|---:|---:|---:|
| Language model file | 517 | 517 | 517 | 1,275 | 1,275 | 1,275 |
| Image reader file | 365 | 365 | 365 | 367 | 367 | 367 |
| KV, 4-bit | 28 | 113 | 346 | 75 | 302 | 922 |
| KV, 8-bit | 53 | 214 | 653 | 143 | 570 | 1,741 |
| Fixed state | 20 | 20 | 20 | 53 | 53 | 53 |
| **Total, 4-bit KV** | **930** | **1,015** | **1,248** | **1,770** | **1,996** | **2,616** |
| Total, 8-bit KV | 956 | 1,116 | 1,555 | 1,837 | 2,265 | 3,435 |

On top of that:
- working memory: about 200–500 MB (guess);
- the image reader's working memory while it reads an image;
- with the 4B's drafting on, its draft layer's own cache, about one-eighth more KV.

For reference, the owner's phone has 5,365 MB of RAM. Earlier runs on it peaked at 1,140 MB (2B) and 2,037–2,238 MB (4B).

**Saved chat memory on storage:**
- 2B: about 3.5 MB per 1,000 tokens, plus 20 MB.
- 4B: about 9.2 MB per 1,000 tokens, plus 53 MB.

Both figures are with 4-bit KV.

## App design

- **UI:** Kotlin and Jetpack Compose (Material 3), light and dark themes. Answers are shown as Markdown with code blocks and copy buttons.
- **Processes:** the engine runs in its own process, inside a foreground service, so a crash can't lose chats.
  - Answers and long reads continue in the background, with a notification showing progress and a Stop button, and another when an answer is done.
  - One chat runs at a time; others wait in line.
  - The service type (likely `specialUse`) is to be decided with the Play policy in mind.
- **Storage:** a Room database (chats, messages, attachments, stats). Images, extracted PDF text and chat-memory files live in the app's files folder.
- **Screens:**
  - chat list;
  - chat screen: messages, collapsible thinking, stats line, attach menu, Think switch;
  - new chat, with the model picker;
  - models: download, import, delete, sizes, progress;
  - settings: samplers (sliders and number fields, separate sets for thinking on and off, reset to PrismML), image reader on/off, image detail, default KV, storage used.
- **Images:**
  - the system photo picker (needs no permission);
  - the camera through the system camera app;
  - Share-to for images, PDFs and text.
- **PDFs:** text is extracted with PdfBox-Android. Pages without text (scans) are offered as images, at 512 tokens each.
- **Stats line:** tokens, reading and writing speed, time to first token, and context used of total. Tap it for memory, engine (CPU or GPU) and KV type.
- **First launch:** a device check covering RAM, CPU features, the Vulkan self-test and free storage. Memory estimates use these numbers.

## Speed test (Bonsai Bench 0.2.0 on the owner's phone)

The test runs llama.cpp's own tools (llama-bench, and llama-server on 127.0.0.1) rather than the app's future C++ layer. They exercise the same library code (libllama, libmtmd, the drafting code) and report clean timings. It runs:
- **Models:** the 2B, and the 4B with and without its draft layer.
- **Backends:** CPU and Vulkan.
- **Memory:** right after allocating 8K, 32K and 100K contexts.
- **Speed:** read 512 tokens and write 128, once with an empty context and once after reading 8K tokens.
- **KV:** `q4_0` and `q8_0` at every size; `f16` at 8K only.
- **Drafting:** the n-gram modes, on a prompt that repeats text from the chat and on a normal one.
- **Images:** one photo at 512 and at 1,024 tokens, timing the image reader and the memory peak.

Results upload to the Mac's `results/` folder, as before.

## Quality test (Mac)

- Build the fork for macOS (Metal and CPU).
- Run the 30 app prompts (`gemma-lab/bonsai2/eval/prompts/app_prompts.jsonl`, thinking off, scored with `compare.py`) on the 2B and 4B, with each KV setting:
  - `f16`;
  - `q8_0`;
  - `q4_0`;
  - `q4_0` with PrismML's key bias;
  - `q8_0` keys with `q4_0` values.
- Long-context recall: one fact hidden at several depths in 8K, 32K and 100K tokens of locally generated filler.
- The key bias comes from PrismML's `tools/kv-mean-center` using its built-in sample text. It is 12,288 bytes for the 2B and 32,768 bytes for the 4B, and would ship inside the app.

## Risks and unknowns

- **Vulkan on Adreno 660:** correctness and speed are unknown.
  - The fork uses Qualcomm's matrix hardware only when the driver offers `VK_KHR_cooperative_matrix` and `VK_QCOM_cooperative_matrix_conversion`.
  - Any operation without a Vulkan version falls back to the CPU.
- **CPU speed on phones:** unmeasured. The only published CPU numbers are from an Intel i7-8700 (6 threads, PQ2_0, `q4_0` KV): the 2B reads 81.6 and writes 38.1 tokens/s; the 4B 25.1 and 16.9.
- **Long reads on the CPU are slow.** My guess for the 2B: about 20 minutes for 32K tokens, about an hour for 100K.
- **Memory:** Android may close the app at 4B with 100K (about 2.6 GB plus working memory).
- **MTP with a 4-bit KV cache:** PrismML documents MTP with `q8_0` KV only on CUDA.
- **Play's 16 KB page rule:** native libraries must be 16 KB-aligned for Google Play. NDK r28 does this by default; check it.

## Downloads (approved and done 2026-12-28)

- PrismML's llama.cpp fork source, release `prism-b12397-30256a2`, from GitHub: 39,580,850 bytes, sha256 `f6931b75…ac65`.
- Khronos Vulkan-Headers `vulkan-sdk-1.4.370.0` from GitHub: 3,463,206 bytes, sha256 `e5c30210…ac1e`. The NDK has no `vulkan.hpp`. The SPIR-V headers llama.cpp's Vulkan build also wants come from the NDK itself, so no download.
- The four model files above from Hugging Face: 2,523,514,144 bytes (2.52 GB).
- Later, for the app: Gradle libraries (a Markdown renderer, Room, PdfBox-Android), estimated at 20–60 MB.

## Not doing

- No LiteRT-LM in the app, unless Vulkan fails on the owner's phone and the owner agrees.
- No requantizing, fine-tuning or training (no home-made 2B draft layer).
