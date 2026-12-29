# Speed test on the phone: Bonsai Bench 0.2.0 and 0.2.1

**0.2.1 (2026-12-29)** came after the first phone run (`docs/RESULTS.md`). There, Vulkan crashed while allocating the model's GPU buffer, and an 8-thread step stalled. What 0.2.1 changes:
- every step gets a time limit;
- threads come from the phone's big cores, plus one run pinned to them;
- the test has its own CPU / GPU / Both choice;
- big contexts run first;
- 8-bit keys with 4-bit values is added;
- a five-setting Vulkan diagnosis runs before any Vulkan step;
- the screen doesn't poll while hidden.

The changes are in `bench/bonsai-bench-0.2.1.patch` (against 0.2.0). The APK is `bonsai2/dist/bonsai-bench-0.2.1.apk`: sha256 `dc3b852d0a88d9391ed476eb9a23a2c7795aa50b17afcbb9ea622cadd4ec041a`, 66,582,746 bytes.

The owner's answer 2A: measure llama.cpp on the phone before building the chat app.

## What's new in 0.2.0

The new screen section is "llama.cpp speed test (Bonsai Chat)". Everything else in the app is as in 0.1.4.

- **The tools:** llama.cpp's own tools from PrismML's fork (`prism-b12397-30256a2`), built here by `tools/build_llama.sh` and shipped as lib*.so:
  - `libllama_bench_exe.so` (llama-bench);
  - `libllama_server_exe.so` (llama-server, used only on 127.0.0.1);
  - their libraries: `libllama`, `libllama-common`, `libmtmd`, `libggml*`, seven CPU versions and `libggml-vulkan`.
- **"Quick check (a few minutes)":**
  - for each Bonsai model on the phone, reading and writing speed on the CPU and on Vulkan;
  - one image on the CPU (512 image tokens).
- **"Run the speed test" (about an hour; the screen can be off).** For each model, the 2B first:
  - reading and writing speed on the CPU and on Vulkan;
  - the same without weight repacking, with memory;
  - 8 threads instead of 4 (2B only);
  - memory and speed with the context allocated at 8K, 32K and 100K, with a 4-bit KV cache;
  - the image reader at 512 and 1,024 image tokens;
  - 16-bit KV at 8K, and 8-bit KV at 8K and 32K;
  - drafting: none, n-gram, and the 4B's MTP layer (a copying prompt and a story prompt);
  - speed after reading 8K tokens (4K for the 4B);
  - last, 8-bit KV at 100K, the step most likely to run out of memory.
- **What's saved:** every step is saved as its own run as soon as it finishes. Vulkan steps stop after two Vulkan failures if Vulkan never worked.
- **The log:** for each memory step it shows my estimate next to the measurement (model + image reader + KV + fixed state, before working memory).

## How the owner runs it

1. On the Mac, start the server:
   ```bash
   /usr/bin/python3 -I -u tools/serve_test_files.py --dir build-out/serve --results bench/results/phone
   ```
   The folder holds links to the four Bonsai GGUFs, `app_prompts.jsonl` and `bonsai-bench-0.2.0.apk`.
2. On the phone, open `http://192.168.40.165:8765/` and install `bonsai-bench-0.2.0.apk`. It updates 0.1.4 in place, keeping its models and results.
3. In the app, tap "Get model list" and download the four `.gguf` files (2.52 GB). They're checked against their sha256.
4. Tap "Quick check", then "Run the speed test". Tap "Send to Mac" at any time.

## Files

- `bench/bonsai-bench-0.2.0.patch`: the source changes against 0.1.4, now applied in `gemma-lab/bonsai2/android`.
- `bench/assets/test-photo.png`: the test picture (three shapes, "BONSAI 42", one line of small print). It also ships as an app asset.
- `tools/serve_test_files.py`: a copy of bonsai2's server that also lists `.gguf` files.

## Where the source lives

`gemma-lab/bonsai2/AGENTS.md` asks the looped-Bonsai study and this project to agree before either changes `android/`. 0.2.0 was first built from a copy. The loop study agreed the same day, so the changes are now in `gemma-lab/bonsai2/android`. That folder's build is the APK in `bonsai2/dist/` and `build-out/serve/`: sha256 `fd7a2108d8def33e10925c2128f910f86b090e6b12794750f7ebdb6e3df55ece`, 66,564,398 bytes.
- `bench/bonsai-bench-0.2.0.patch` stays as the record of the changes against 0.1.4.
- The 0.1.4 APK went to the Trash, not deleted, and its `SHA256SUMS` line was removed.

## Emulator check (2026-12-28)

The `4GB_Ram` AVD runs on the Mac's own CPU, so its speeds mean nothing for the phone, and it has no Vulkan device.
- The quick check and the first steps of the full test ran end to end.
- The image step answered correctly: red circle, green triangle, blue square, "BONSAI 42".
- Vulkan steps exit at once there ("No devices found"), as expected.
