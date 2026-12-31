# Bonsai Chat

Chat with PrismML's Ternary Bonsai 2 (2B or 4B) on an Android phone, offline:
- 8K, 32K or 100K tokens of context;
- a 4-bit KV cache;
- image reading built in.

It uses llama.cpp (PrismML's fork) on the CPU. The GPU (Vulkan) is off for now: it crashed on the Adreno 660.

Status: 0.4.0 (2026-12-30), checked on the Mac, the JVM and the emulator; not yet on a real phone. See `docs/APP.md`, `docs/DESIGN.md` and `CHANGELOG.md`. For agents and maintainers: `AGENTS.md`.

**Phones:** Android 12 or newer, arm64. The app downloads the model you pick from PrismML's Hugging Face pages (pinned versions, checked by sha256):
- 2B: 517 MB, plus 365 MB for its image reader;
- 4B: 1,275 MB, plus 367 MB.

On a Galaxy S21 FE, the 2B's speed test (Bonsai Bench, `docs/RESULTS.md`) peaked at 1.2 GB of memory at 8K and 1.5 GB at 100K.

## Build from source

The build scripts run on a Mac (Apple Silicon or Intel). They use zsh and the Android NDK's macOS tools.

### What you need

- Android Studio. Its Java runs Gradle, and its SDK Manager installs:
  - Android SDK Platform 36;
  - NDK 28.2.13676358 (r28c), under SDK Tools → NDK (Side by side). The scripts look for it in `~/Library/Android/sdk/ndk/28.2.13676358`. Set `ANDROID_NDK` to the NDK's folder if yours is somewhere else.
- CMake 3.14 or newer (for example `brew install cmake`) and Xcode's command-line tools (`xcode-select --install`).
- About 3 GB of free disk: about 1.4 GB for llama.cpp's source and its Android build, the rest for Gradle's downloads.

### 1. Get the code and llama.cpp

```bash
git clone https://github.com/lefevre7/BonsaiChat.git
```

```bash
cd BonsaiChat && mkdir -p third_party/downloads third_party/llama.cpp third_party/Vulkan-Headers
```

The engine is built from PrismML's llama.cpp fork, release `prism-b12397-30256a2`. The Android build also needs Khronos's Vulkan headers (`vulkan-sdk-1.4.370.0`):

```bash
curl -L -o third_party/downloads/llama.cpp-prism-b12397-30256a2.tar.gz https://github.com/PrismML-Eng/llama.cpp/archive/refs/tags/prism-b12397-30256a2.tar.gz
```

```bash
curl -L -o third_party/downloads/Vulkan-Headers-vulkan-sdk-1.4.370.0.tar.gz https://github.com/KhronosGroup/Vulkan-Headers/archive/refs/tags/vulkan-sdk-1.4.370.0.tar.gz
```

```bash
shasum -a 256 third_party/downloads/*.tar.gz
```

The archives used here had these SHA-256 checksums:
- `f6931b755fa70a0510266bcf0b3c714636b40ab2f12254d992c93bc1f0b9ac65` for llama.cpp (39,580,850 bytes);
- `e5c30210ffe513138552c12f5e3cc98224c9982df6ed93a4b7c76e7a8524ac1e` for Vulkan-Headers (3,463,206 bytes).

Then unpack them:

```bash
tar -xzf third_party/downloads/llama.cpp-prism-b12397-30256a2.tar.gz -C third_party/llama.cpp --strip-components 1
```

```bash
tar -xzf third_party/downloads/Vulkan-Headers-vulkan-sdk-1.4.370.0.tar.gz -C third_party/Vulkan-Headers --strip-components 1
```

### 2. Build the engine

The first step builds llama.cpp for Android (arm64, one library per CPU generation, plus Vulkan) and takes a while. The second strips the libraries. The third builds the app's engine (`native/`) and copies everything the app ships into `app/src/main/jniLibs/arm64-v8a/`.

```bash
tools/build_llama.sh android
```

```bash
tools/build_llama.sh strip
```

```bash
tools/build_llama.sh jni
```

### 3. Build the app

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

```bash
./gradlew assembleRelease
```

The first build downloads Gradle and the app's libraries, so it needs the internet. The APK is `app/build/outputs/apk/release/app-release.apk`. Release builds are signed with your own debug key: they're test builds, meant for installing from a computer, not for the Play Store.

GitHub pre-releases are this debug-signed build. `./gradlew assembleUnsignedRelease` makes the same app with no signature (`app/build/outputs/apk/unsignedRelease/app-unsignedRelease-unsigned.apk`), kept for a future signed release: it can't be installed until it's signed with your own key.

Install it on a phone (USB debugging on) or an emulator:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Then pick a model on the app's Models screen. The emulator works too if its image is arm64. `./gradlew assembleDebug` makes a separate debug app, "Bonsai Chat (debug)", which the tests use.

### 4. Run the tests

JVM tests (unit, Robolectric, Compose UI, MockWebServer and integration tests, with JaCoCo coverage), with no phone needed:

```bash
./gradlew testDebugUnitTest jvmCoverageVerification
```

Plus the instrumented tests, with an emulator or phone connected:

```bash
./gradlew mergedDebugCoverageVerification
```

Coverage reports land in `app/build/reports/jacoco/`. `AGENTS.md` lists every kind of test, including the opt-in ones:
- the engine with a real model on a phone;
- a check of the pinned download links.

### Optional: the engine check on the Mac

`native/engine_test.cpp` runs the engine on the Mac's CPU: turns, context growth (also in the middle of an answer), saved chat memory, thinking and a picture.

1. Build llama.cpp for the Mac: `tools/build_llama.sh mac`.
2. Put the 2B's two files from https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf in `models/Ternary-Bonsai-2-2B-gguf/`: `Ternary-Bonsai-2-2B-PQ2_0.gguf` and `Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf`.
3. Run the check (it uses ffmpeg to make the raw test photo):

```bash
tools/build_llama.sh mac-test
```

## License

Bonsai Chat is licensed under the Apache License, Version 2.0: see `LICENSE`.

It builds on, and its APK includes, PrismML's fork of llama.cpp (https://github.com/PrismML-Eng/llama.cpp). That fork is under the MIT License, Copyright (c) 2023-2026 The ggml authors, and its notice applies to the llama.cpp libraries in the APK.

The models are PrismML's Ternary Bonsai 2, which the app downloads from Hugging Face:
- https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf
- https://huggingface.co/prism-ml/Ternary-Bonsai-2-4B-gguf

Their own license, on those pages, applies to them. They are not part of this repository.

In the app, Settings → **Open-source licenses** lists everything the APK contains that others wrote. That includes the code llama.cpp's image reader compiles in: stb_image, miniaudio, SHA-256 and rotate-bits. Each entry shows its full license text.
