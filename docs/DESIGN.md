# Bonsai Chat: design

Version 0.4.0, 2026-12-30. This is the design document: how the app is built and why. For the owner's decisions see `docs/PLAN.md` (answers 1–39); for what each version does see `docs/APP.md` and `CHANGELOG.md`; for measurements see `docs/RESULTS.md`.

## 1. What it is

An Android app for chatting with PrismML's Ternary Bonsai 2 language models (2B or 4B) entirely on the phone. Nothing leaves the phone except the model downloads.

- **Who it's for:** the owner, and other people's phones too (`AGENTS.md`). So the app reads each phone's memory and CPU instead of assuming the owner's Galaxy S21 FE.
- **What it does:**
  - chats that start at 8K tokens of context (8,192) and grow to 32K (32,768), then 100K (100,000);
  - a 4-bit KV cache by default (the model's memory of the chat, explained in section 6);
  - pictures and text or PDF files in messages;
  - optional thinking;
  - answers keep being written in the background.
- **Not in scope (for now):** the GPU, since Vulkan crashed on the Adreno 660 (answer 33A); speculative drafting; cloud anything; accounts.

### Constraints that shaped the design

- **Offline build.** Gradle runs with `--offline` and uses only libraries already in this Mac's cache. That's why the app uses Android's own SQLite, PDF reader and image decoding, and its own small Markdown renderer.
- **Models as published.** The app uses PrismML's GGUF files at pinned commits, each checked by sha256. Nothing is requantized or retrained.
- **One engine, PrismML's llama.cpp fork** (release `prism-b12397-30256a2`). It is the only engine that runs Bonsai's ternary PQ2_0 weights.
- **Phones have little memory.** A Galaxy S21 FE has 5,365 MB of RAM, of which Android typically lets an app use 1.5–2.5 GB. Memory decides most of the engine settings (section 6).

## 2. Architecture

```
 ┌──────────────────────────── app process ────────────────────────────┐
 │  MainActivity ── Compose screens: ChatList, Chat, Models, Settings   │
 │        │ reads StateFlows, calls methods                             │
 │        ▼                                                             │
 │  BonsaiApp (Application): one of each ──────────────────────────┐    │
 │    Db (SQLite)   SettingsStore (prefs)   ModelStore (files)     │    │
 │    EngineManager ── one worker thread, one turn at a time       │    │
 │        │ Llm interface                                          │    │
 │        ▼                                                        │    │
 │    NativeEngine (Kotlin) ── JNI ── native/jni.cpp               │    │
 │        ▼                                                        │    │
 │    native/engine.cpp ── PrismML llama.cpp + libmtmd (CPU)       │    │
 │                                                                 │    │
 │  ChatService: foreground service + notification + wake lock ◄───┘    │
 └──────────────────────────────────────────────────────────────────────┘
```

| Part | File | Job |
|---|---|---|
| App object | `BonsaiApp.kt` | Creates the database, settings, model store and engine manager once. Knows whether a screen is visible. |
| Screens | `MainActivity.kt`, `ui/*.kt` | Compose UI; "Share to Bonsai Chat" intents. Screens call the app object and watch its StateFlows. |
| Chat format | `engine/ChatFormat.kt` | Bonsai 2's ChatML format, matching the template inside PrismML's GGUF. Escapes control strings in user text. |
| Engine manager | `engine/EngineManager.kt` | Runs turns, loads models and chats, grows the context, re-reads chats, summarizes, estimates memory (`MemoryPlan`). |
| Engine interface | `engine/Llm.kt` | Everything the manager needs from an engine. `NativeEngine` is the real one; tests use a fake. |
| Native engine | `engine/NativeEngine.kt`, `native/engine.cpp`, `native/jni.cpp` | A thin C++ layer over llama.cpp: load, read text or pictures, write, save/load memory, grow. |
| Storage | `data/Db.kt`, `data/MemoryFiles.kt`, `data/Settings.kt`, `data/Models.kt` | Chats and messages; the chats' memory files and their rules (since 0.4.0); settings; model files (download, resume, import, sha256). |
| Device helpers | `util/Device.kt`, `util/Media.kt` | Big CPU cores, free memory, pictures and PDFs. |
| Background | `ChatService.kt` | Keeps answers and downloads alive when the app isn't on screen, with a Stop button. |
| Licenses | `ui/LicensesScreen.kt`, `assets/licenses/` | Settings → Open-source licenses: everything in the APK that others wrote, with its license text (since 0.2.0). |

**Why one process.** The plan considered a separate engine process. The app instead keeps the engine in the app's own process, kept alive by the foreground service while it works. Every message and each chat's memory file is saved as soon as it exists, so a crash loses at most the answer being written.

## 3. A chat turn

The model's "memory" of a chat is llama.cpp's state: the KV cache of the full-attention layers plus the fixed-size state of the linear-attention (Gated DeltaNet) layers. The app appends to it turn by turn instead of re-reading the whole chat:

1. **Load** the chat's model and context if they aren't loaded, and its memory file `files/chats/<id>.state` if there is one. Without a memory file (deleted to save space, or a failed turn), the chat is re-read from its saved messages. The re-read leaves out the message being sent, because step 2 reads it, and questions that never got an answer (stopped, failed or too big), which the memory never kept (answer 36.6). A Stop pressed for an earlier turn is forgotten here.
2. **Read the user turn**: `<|im_start|>user\n…<|im_end|>\n`, with the chat's system prompt when the memory is empty. New chats get the prompt in Settings; its default since 0.3.1 is "You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant." Each chat keeps the prompt it started with. Each picture is one media marker (`<__media__>`), and attached files are quoted above the question.
3. **Snapshot**: save the memory to `files/chats/<id>.snap`.
4. **Answer prefix**: `<|im_start|>assistant\n<think>\n\n</think>\n\n` with thinking off, or `…<think>\n` with thinking on.
5. **Write**, with PrismML's sampler settings (thinking off: temperature 0.7, top-p 0.8, top-k 20, presence penalty 1.5; on: 1.0, 0.95, 20, 1.0).
6. **History form** ("Saving the chat…"): restore the snapshot and append `<|im_start|>assistant\n{answer}<|im_end|>\n`. That is how the GGUF template renders past turns: no thinking, no think tags. So the model's memory always equals what re-reading the chat would give, and thinking doesn't use up context. This step re-reads the answer: on the phone, about 13 s per 1,000 tokens with the 2B in Faster mode. Keeping the empty think block instead (no re-read) made the 2B write a stray `</think>` in 29 of 60 answers on the Mac, so both models keep the exact form (owner's decision, 2026-12-29; `docs/RESULTS.md`).
7. **Save** the memory file, the answer, and its numbers (tokens, speeds, time to first token, context used). If the history form or the memory file fails, the memory file is deleted and a note says the chat will be re-read next time: a memory that doesn't match the chat is never kept.

**Stopping** (answer 36.3). Stop works while the engine reads and writes (steps 1–5), and the screen shows it only then. A Stop stays asked until the next turn starts, so one pressed between reading and writing isn't lost. Steps 6–7 can't be stopped: in 0.2.0, a Stop there left the memory without the answer.

User text, file contents and answers go through `ChatFormat.clean()`: a zero-width space breaks `<|`, `|>` and the media marker, so typed text can't act as a control token or a picture slot.

**Editing a question** (decision 38.11–38.14). "Edit" under a question puts it back in the composer, with its pictures and files; the composer's own draft is kept and comes back afterwards. Sending (`EngineManager.editAndSend`) deletes that question and everything after it, takes the memory back to before it, and runs a normal turn:
- the last question: its kept memory (`<id>.prev`) becomes the chat's memory, with no re-read;
- a question that never got an answer (stopped, failed, too long, or the chat was full): the memory never held it, so the memory and the kept memory stay as they are (0.4.0);
- an earlier one: the memory file is deleted, so the turn re-reads the chat up to it (the answered questions only, as usual);
- the first question: the memory starts empty, and a title made from the old question is made again from the new one.

A dialog first says how many messages will go. Edit is off while that chat writes or has a question waiting in line (`EngineManager.pendingChats`, 0.4.0): an edit sent behind a waiting question would delete it without counting it. The edited question's pictures that are sent again are kept; the others are deleted with it.

## 4. Context growth

Chats start at 8K tokens and grow to 32K, then 100K (owner's answer 12).

- **Before reading:** if the question plus the pictures' tokens plus 300 tokens of room won't fit, the context grows to the smallest size that fits.
- **While writing:** if the answer fills the context, it grows and writing goes on where it stopped.
- **Memory check:** while growing, the engine holds a copy of the chat's memory (at most the old cache plus the fixed state) and frees the old context before it makes the bigger one. So growing needs the new cache, plus the fixed state, plus 0.4 MB per 1,000 tokens of extra working memory (`MemoryPlan.growMb`). It must be under 80% of the memory Android reports as available. Example: 2B, 4-bit, 8K → 32K needs (3,456 bytes × 32,768 tokens) / 10⁶ = 113.2 MB of cache, plus 20 MB, plus 9.8 MB: about 143 MB. (0.2.0 counted only the cache's growth, 94 MB here, and left out the copy.)
- **Too long for any chat:** a message that needs more than 100K tokens is refused with a note.
- **When it can't grow:** the app says why and offers a new chat that starts with the model's summary of this one (answer 27A).

**How growing works.** llama.cpp can't resize a context. The engine copies the chat's state out (`llama_state_seq_get_data`), makes a bigger context, and copies the state in.

That copy doesn't include the last token's *logits*: the model's scores for every possible next token, which writing samples from. This llama.cpp keeps no logits in any saved state. In 0.1.0, writing right after a grow made llama.cpp abort the app ("invalid logits id -1"). 0.1.1 keeps a copy of the last logits across the grow, and the first token after it is sampled from that copy. The Mac engine check and the on-device engine test both fill a 1K context mid-answer, grow it to 4K, and check that the count goes on from where it stopped.

**Pictures and positions.** A Qwen-VL picture fills 512 cache cells but moves the model's position only by its grid size (M-RoPE). On the Mac, a chat with one picture had position 225 but 693 cells in use. The app therefore counts cells (`n_tokens`) for "context used" and for growing, and stores that count with the chat. It sets the count again after loading a memory file, since llama.cpp only knows the position.

## 5. Storage

### Files (app-private storage)

| Path | What |
|---|---|
| `files/models/*.gguf` | Model and image-reader files (2B: 517 MB + 365 MB; 4B: 1,275 MB + 367 MB). Downloads write `<name>.part` first. |
| `files/chats/<id>.state` | A chat's memory after its last answer: about 20 MB with the 2B (53 MB with the 4B) however short the chat, since 19.27 MiB is the linear-attention layers' fixed state (32-bit floats); each token adds 3,456 bytes (2B, 4-bit). Compressing saves only 6%. **Only the 3 most recently used chats keep one** (decision 39.2, replacing 31B): after each turn (saved, stopped or failed, since a re-read writes a file too), older chats' files are deleted (`MemoryFiles.tidy`) and those chats are re-read when continued; their cell count stays for the screens. A chat whose save failed has no file, so 3 others keep theirs. A chat being deleted saves nothing and drops no other chat's file. Settings lists sizes and has "Delete chat". |
| `files/chats/<id>.prev`, `<id>.prev.json` | The memory from before the chat's last question, and which question that is (with its cache cells). The previous `<id>.state`, kept by a rename when a turn saves (so it costs storage, not time). Lets editing the last question skip the re-read (decision 38.12). Deleted with the chat or its memory, and kept only for the chat written last (decision 39.3): it goes when another chat writes an answer, not after a turn elsewhere that wrote nothing. |
| `files/chats/<id>.snap` | The snapshot during a turn, deleted as the turn ends, even when it fails (since 0.4.0). One left by a turn the app was closed in is deleted at the next start (`Cleanup`). |
| `files/images/*.jpg` | Pictures in messages and drafts, at most 1,536 pixels on the longest side. One that no message uses, over an hour old, is deleted at the next start. |
| `cache/camera/` | Camera photos before they're imported (shared through a FileProvider); deleted once copied. |
| `shared_prefs/settings.xml` | Settings. |

Uninstalling an app deletes all of its private storage. Bonsai Chat and Bonsai Bench each keep their own copies of the model files.

**Backup** (answer 36.11): `res/xml/data_extraction_rules.xml` excludes every domain from cloud backup, so chats never leave the phone that way. Device-to-device transfer to a new phone keeps Android's default and brings chats, settings and models along.

**Drafts:** what a chat's composer holds lives in `BonsaiApp`, one `Draft` per chat, not in the screen. A turn of the phone, or leaving and reopening the chat, keeps it; quitting the app doesn't.

### Database `chats.db`, version 1

- `chats`: `id, title, model, kv_k, kv_v, n_ctx, think, system, created, updated, n_past` (`n_past` holds cache cells in use).
- `messages`: `id, chat_id, role (user | assistant | note), text, thinking, images (JSON list of paths), files (JSON list of {name, text, note}), stats (JSON), created`, plus the index `messages_chat (chat_id, id)`.

**Size limit** (answer 36.2): one message carries at most 350,000 characters, files included (`Media.MAX_MESSAGE_CHARS`, about 90K tokens); a longer file is cut to 340,000 (`MAX_FILE_CHARS`), so a question still fits. Android reads back at most 2 MB of one row; in 0.2.0 a 1.99 MB file made a 2.1 MB row, and the chat crashed whenever it was opened or deleted. Rows over 1.5 MB that an older version saved read back as a short note, and can be deleted.

A schema change must raise the version and add an `onUpgrade` step. The instrumented test `DataDeviceTest.chatDatabaseVersion1Schema` pins version 1, the way StockSignal's migration test pins its schema.

### Model files

- Downloads come from Hugging Face at pinned commits, or from a computer on the same Wi-Fi.
- An interrupted download resumes with an HTTP Range request. The bytes already there are hashed first.
- A finished file is kept only if its size and sha256 match PrismML's. Import (a file already on the phone) applies the same check.
- Stop cancels the download's own coroutine; the `.part` file stays for a later resume. A `.part` that's already whole is checked and kept without asking the server (which would answer HTTP 416).
- The notification's Stop stops every download and the answer (answer 36.4).

## 6. Memory

**Terms.**
- The *KV cache* stores each past token's keys and values for the full-attention layers.
- A q4_0 number takes 18 bytes per 32 numbers (4.5 bits); q8_0 takes 34 bytes per 32.
- Per token, the 2B stores 6 layers × 2 KV heads × 256 × 2 = 6,144 numbers: 3,456 bytes at 4-bit. The 4B stores 16,384 numbers: 9,216 bytes.
- Example cache sizes at 100K: 345.6 MB for the 2B at 4-bit; 921.6 MB for the 4B.

**Estimate (MB = 10⁶ bytes, `MemoryPlan`).**

```
weights × (1.25 with Faster) + KV cache + fixed state (2B 20, 4B 53) + 30
  + 0.4 per 1,000 tokens + image reader (file + 150, if loaded) + 120
```

Example: 2B, Faster, 4-bit, 8K, no pictures: 646.6 + 28.3 + 20 + 30 + 3.3 + 120 = 848.2 MB. `MemoryPlanTest` checks six such cases worked out by hand.

**Faster or Less memory** (answer 32A):
- *Faster* rearranges the weights for the CPU when the model loads: 2.8× faster reading and 1.8× faster writing on the S21 FE, for about a quarter more weight memory.
- *Auto*, the default, picks Faster when its estimate fits in 90% of the available memory, otherwise Less memory, and says which and why. The memory a loaded model would give back counts as available, except Less memory's weights: they're mapped from the file, and Android already counts those pages as available (0.2.0 counted them twice and reloaded the model in Faster on the next chat).
- Once loaded, Auto keeps the model's mode for later chats, with no reload (answer 36.5). It moves to Less memory only when Faster no longer fits.
- The user's own choice always wins.

**Engine settings for memory.**
- 256-token batches and `n_outputs_max = 1`: only the last token's logits are ever read. Without it llama.cpp reserves logits for a whole batch, about 506 MiB on the 2B. The working buffer is 32 MiB at 8K.
- Flash attention is on; it's needed for a quantized V cache.
- Threads run on the big cores only: cores at 75% or more of the fastest core's top speed, 1 to 8 (`BigCores`). On the S21 FE that's the X1 and the three A78s.

## 7. Threads

- **Main thread:** Compose screens. They read the database on version changes and call the manager, which never blocks them. Settings and Models read storage and the phone's numbers on `Dispatchers.IO` (Android may count other apps' caches to answer, which can be slow) and show "…" until then; Settings builds only what's on screen (a lazy list). Settings writes "Settings: first frame after N ms" to logcat (tag BonsaiChat).
- **Following the answer** (decisions 39.5 and 39.8): the chat list scrolls to the very end of the last message as the answer grows, but only while it's at the bottom. Dragging the list stops that at once (so new words don't pull it down mid-drag; a tap doesn't count); a scroll that ends at the bottom follows again, and so do the ↓ button and sending. Only this chat's answer counts, and the choice survives a turn of the phone. While following, a list made shorter by the keyboard or a taller composer stays at its bottom. A chat opens at its bottom. (0.3.1 jumped to the *top* of the last message about 12 times a second.)
- **Saved toasts:** every finished change in Settings, and the Wi-Fi address on Models, says "<setting> saved" (`SavedToast`): buttons, the switch and Reset at once, sliders when let go, text boxes 1 s after typing stops (one toast, not one per key), none while a box holds no number. A change made while another's toast waits names both (decision 39.9). Leaving the screen mid-typing shows the waiting toast at once. A number box keeps what's being typed, but shows a value that changed under it (Reset, the slider) even while it has focus.
- **Engine thread:** `EngineManager` runs every turn, summary and release on one single-thread executor, so the engine is never used from two threads. Turns queue: a second chat waits ("Waiting: another chat is writing."; a chat with nothing waiting says "Another chat is writing; a question sent here waits for it.", decision 39.10). A chat deleted while it writes is stopped, even while its model loads (the stop is applied as soon as reading can be stopped), and deleted as its own turn ends (decision 8A).
- **Downloads:** coroutines on `Dispatchers.IO`, one per file, tracked in a concurrent map.
- **Screen updates:** the manager publishes `status`, `live` (the answer being written, at most about 12 updates a second), `busyChat`, `speedNote` and one-off `events` (notes, problems, "chat is full").
- **Stop:** sets the engine's stop flag, which llama.cpp's abort callback reads. Writing stops after the current token and keeps what was written. The flag stays set until the next turn starts, and is ignored while a turn is saved (`stoppable`, section 3). `NativeEngine` guards the flag against the engine being closed at the same moment.
- **Deleting:** a chat that's being written is stopped and deleted on the engine thread once its turn ends; others are deleted at once. Deleting a memory file also waits for the turn in progress, which would write it again (answer 36.8).
- **Background:** the manager tells `ChatService` when work starts and ends. The service shows an ongoing notification with Stop and holds a partial wake lock (at most 3 hours). It ends when both the engine and the downloads are idle. If an answer finishes while no screen is visible, an "Answer ready" notification appears.

## 8. Errors

- **A failed turn:** the problem becomes a note in the chat and a message on screen; nothing crashes. The engine's memory may then hold half a turn, so the next turn reloads the chat's saved memory file (or re-reads the chat).
- **A failed read:** the memory goes back to the last saved state. "Stopped while reading." or "Couldn't read that: …" is noted.
- **A full chat or a message too big for any chat:** a note in the chat says so, as well as the dialog on an open chat screen (answer 36.7).
- **An answer cut short** by an engine error, or a memory that couldn't be saved: a note says so.
- **Files that can't be read** (gone, no permission, damaged or password-protected PDFs, a full phone while importing) give a message instead of an exception.
- **Downloads:** HTTP errors and checksum mismatches show on the Models screen; a bad file is deleted.

## 9. Testing

The kinds of tests StockSignal has, adapted. `AGENTS.md` says how to run them.

| Kind | Where | What |
|---|---|---|
| JVM unit tests (JUnit 4) | `src/test/.../engine`, `data`, `util`, `ui` | Chat format, Markdown parser, catalog, memory plan. |
| Parameterized | `MemoryPlanTest`, `BigCoresTest`, `SpeedModeTest` | Hand-worked memory estimates, big-core counts, Auto/Faster/Less memory. |
| MockK | `EngineManagerTest`, `ChatServiceTest`, `ModelsScreenTest` | Turn order (`verifyOrder` on a spied fake engine), busy callbacks, stand-in stores and engines. |
| Coroutine tests | `EngineManagerTest`, `ModelStoreTest` | `runTest`, test dispatchers for downloads, collected engine events. |
| Robolectric | database, settings, media, service, screens | Android's real SQLite, preferences, graphics and notifications on the JVM. |
| Compose UI tests (on the JVM) | `ui/*ScreenTest`, `MainActivityTest` | Every screen, including the Download-button regression and Delete chat. |
| HTTP tests (MockWebServer) | `ModelStoreTest` | Download, checksum, resume (206), ignored range (200), 404, unreachable server, Stop mid-download. |
| Integration (JVM, no mocks) | `integration/ChatFlowIntegrationTest` | A chat's whole life: two turns, restart, lost memory file, summary, delete. |
| Opt-in live | `live/PinnedDownloadsLiveTest` | The pinned Hugging Face links still serve PrismML's files (first 1 KB each). |
| Instrumented UI and service | `src/androidTest/AppDeviceTest` | The real app on a phone or emulator: Download button, Delete chat, notifications. |
| Schema | `DataDeviceTest` | Database version 1's shape; PDF text with Android's reader. |
| On-device engine and measurement (opt-in) | `EngineOnDeviceTest` | The real engine with the 2B: an answer, growing while writing, read/write speed and memory in logcat. |
| Native | `native/engine_test.cpp` (`tools/build_llama.sh mac-test`) | The C++ engine on the Mac CPU: turns, growth (also mid-answer), memory files, thinking, the Stop rules (a Stop before writing isn't lost; one while saving is ignored), a picture. |
| Lint | `lintDebug`, warnings fail (`app/lint.xml` lists the owner's accepted exceptions) | API levels (0.2.0 called an Android 13 method on Android 12), insecure settings, deprecated APIs. |
| Coverage | JaCoCo 0.8.13 | `jvmCoverageReport` (JVM tests) and `mergedDebugCoverageReport` (JVM plus instrumented), each with a verification task whose minimums only go up. |

**Test helpers.**
- `testutil/FakeLlm` follows the C++ engine's rules: it fills the context, stops, grows, and saves its memory as text. Tests can then check exactly what the model would have read.
- `testutil/TestData` builds chats, pictures, small model files, and "downloaded" catalog models as sparse files.

**The debug build is a separate app** (`io.github.lefevre7.bonsaichat.debug`, "Bonsai Chat (debug)"). Instrumented tests install and then uninstall the app they test, so they can never delete the real app's chats and models.

## 10. Versions

Semantic versioning (`AGENTS.md`); every change raises `versionCode` by 1:
- **major:** breaks what people have, such as chats, memory files or settings, or removes a feature;
- **minor:** a new feature or a change people will notice;
- **patch:** fixes, tests, docs and internal changes.

Test builds go to the phone as `build-out/serve/bonsai-chat-<version>.apk`, signed with the debug key so they sideload. GitHub pre-releases use that same debug-signed build, with notes in `build-out/release/` (decision 38). The `unsignedRelease` build (`assembleUnsignedRelease`) stays for a future signed release: an unsigned APK doesn't install until it's signed.

## 11. Open questions and limits

- **GPU:** Vulkan crashed on the Adreno 660 with every memory setting tried. Retry with a later llama.cpp (answer 33A).
- **Drafting:** n-gram drafting gave +10% only when copying text; the 4B's draft layer isn't measured on a phone.
- **Auto near the limit:** decided in 0.3.0: Auto keeps the loaded mode (section 6).
- **Memory numbers on the phone:** the estimates are calibrated on the Mac and Bonsai Bench runs. The app's own numbers on the S21 FE (it should need about 480 MB less than Bonsai Bench) are still to be measured.
- **Not yet tried on the phone:** camera, PDF, real growth to 32K and 100K, the summary, background notifications.
