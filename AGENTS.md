# AGENTS.md: Bonsai Chat

An Android app for chatting with PrismML's Ternary Bonsai 2 (2B or 4B) on the phone. It uses llama.cpp (PrismML's fork) on the CPU, and on the GPU through Vulkan where a per-phone self-test passes. It offers 8K, 32K and 100K context, a 4-bit KV cache whenever possible, and image reading built in.

**Read `docs/PLAN.md` first.** It holds the owner's 31 decisions, the model files, the memory estimates, and the test plans.

**Status (2026-12-28):** plan only. The first step is a speed test on the owner's phone, Bonsai Bench 0.2.0 in `~/AndroidStudioProjects/gemma-lab/bonsai2/android`, before any app code.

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

## Layout (planned)

- `docs/PLAN.md`: decisions, files, engine, memory, tests, risks.
- Gradle project at the root, once the speed test is done:
  - `app/`: Compose UI and the engine service;
  - a native module for the C++ layer over libllama and libmtmd.
