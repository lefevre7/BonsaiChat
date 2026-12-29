# AGENTS.md: Bonsai Chat

An Android app for chatting with PrismML's Ternary Bonsai 2 (2B or 4B) on the phone. It uses llama.cpp (PrismML's fork) on the CPU, and on the GPU through Vulkan where a per-phone self-test passes. It offers 8K, 32K and 100K context, a 4-bit KV cache whenever possible, and image reading built in.

**Read `docs/PLAN.md` first.** It holds the owner's 31 decisions, the model files, the memory estimates, and the test plans.

**Status (2026-12-29):** Bonsai Chat 0.1.0 is built (CPU only) and checked on the Mac and the emulator. `docs/APP.md` describes it.

## Rules

- **Downloads:** ask the owner before any download (model files, source code, Gradle or Python packages) and name the file, source and size.
  - Keep downloaded data in its own folder.
  - Run Python that reads it with `-I`.
- **Git:** commit locally at milestones. Never push unless the owner asks. End commit messages with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Models:** never requantize, fine-tune or train. Use PrismML's files as published (pinned commits, sha256 checked).
- **Other apps:** don't change StockSignal, XCalendar or ListenAndLearn from here.
- **Questions:** the owner answers numbered questions with lettered options (A = the recommendation). Ask before building anything not in `docs/PLAN.md`.
- **Numbers:** show every number cited and explain terms in plain words.
- **Other people's phones:** the app is for them too. Never hard-code the owner's phone; read the memory, CPU features and GPU of each phone.

## Layout

- `docs/PLAN.md`: decisions, files, engine, memory, tests, risks.
- `docs/SPEED_TEST.md`: Bonsai Bench 0.2.0, the llama.cpp speed test for the phone.
- `docs/RESULTS.md`: measured results (Mac KV-cache quality so far).
- `tools/build_llama.sh`: builds PrismML's llama.cpp for the Mac (`mac`) and Android (`android`, then `strip`). It never downloads.
- `tools/serve_test_files.py`: the Wi-Fi server, a copy of bonsai2's that also lists `.gguf` files. Run it only while the owner tests, with Apple's Python:
  `/usr/bin/python3 -I -u tools/serve_test_files.py --dir build-out/serve --results bench/results/phone`.
- `bench/mac/kv_quality.py`: KV-cache quality on the Mac (KLD, 30 app prompts, long-context recall). `bench/results/` holds results.
- `bench/bonsai-bench-0.2.0.patch` and `bench/bonsai-bench-0.2.1.patch`: the speed test's changes to `gemma-lab/bonsai2/android` (0.2.0 against 0.1.4, then 0.2.1 against 0.2.0). 0.2.0 was applied there on 2026-12-28 with the loop study's OK. Change that folder only after agreeing with the looped-Bonsai session. It may later rebuild the LiteRT-LM libraries on top of 0.2.0, and will message first.
- `app/`: the Android app (Kotlin, Compose, Android's own SQLite). The engine is used from one thread in `engine/EngineManager.kt`; the chat format is in `engine/ChatFormat.kt`.
- `native/`: the engine (`engine.cpp`, over llama.cpp and libmtmd), its JNI bridge (`jni.cpp`) and its Mac check (`engine_test.cpp`).
- Build the app:
  1. `tools/build_llama.sh jni`;
  2. `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew --no-daemon --offline assembleRelease`. It must stay offline: only libraries already in the Gradle cache.
- Check the engine on the Mac: `tools/build_llama.sh mac-test` (CPU only; the Mac's GPU is shared with the loop study, so ask it first).
- Not in git:
  - `third_party/` (sources and their tarballs);
  - `models/` (PrismML's GGUFs);
  - `build-out/`:
    - `android-arm64`: stripped libraries;
    - `bench-staging`: the Bonsai Bench build copy;
    - `serve`: links the phone downloads from;
    - `mac-quality`: the quality test's work files.

## Gotchas (2026-12-28)

- Every Vulkan tool needs `-dev Vulkan0` or `-dev none`. Otherwise a CPU run may still offload work to the GPU.
- llama-completion ignores `--chat-template-kwargs`, and its `-rea off` doesn't stop thinking. Use llama-server with `chat_template_kwargs: {"enable_thinking": false}`.
- Weight repacking (on by default) roughly doubles CPU memory while loading: llama-bench peaked at about 1.16 GB for the 2B on the emulator. The speed test measures with and without it.
- The NDK's glslc lacks `GL_EXT_integer_dot_product`. That may slow Vulkan's quantized matrix products; a newer glslc would be a new download.
- llama.cpp warns that Qwen-VL models want at least 1,024 image tokens for grounding (pointing at things). 512 is fine for describing a picture.
- Time speed runs only while the Mac's GPU is free. A q4_0 run that overlapped the loop study's 27B job looked 7× slower; with the GPU free, the 4B writes at 82.4 tok/s with q4_0 and 89.7 with f16. 8-bit keys with 4-bit values really is slow to read on Metal: about 52 tok/s at 100K.
