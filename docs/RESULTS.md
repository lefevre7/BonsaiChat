# Bonsai Chat: results

## Mac KV-cache quality, Bonsai 2 2B (2026-12-28)

- **Setup:** `bench/mac/kv_quality.py` with PrismML's `Ternary-Bonsai-2-2B-PQ2_0.gguf`, llama.cpp (PrismML's fork `prism-b12397-30256a2`), Metal, flash attention on.
- **Drift:** logit KL divergence (KLD) against a 16-bit (f16) cache, over 3 chunks of 4,096 tokens of our own docs. 0 means identical predictions. "Same top token" is how often the most likely next token matches f16's.
- **Prompts:** the 30 app prompts (`gemma-lab/bonsai2/eval/prompts/app_prompts.jsonl`), greedy, thinking off, scored by `eval/compare.py` (114 checks).
- **Recall:** three facts hidden at 10%, 50% and 90% of 8K, 32K and 100K tokens of filler, then asked for at the end.

| KV cache | KLD vs f16 | Same top token | 30 prompts: checks | Fully right | Recall at 8K / 32K / 100K |
|---|---:|---:|---:|---:|---|
| f16 (16-bit) | 0 | 100% | 94/114 (82%) | 15/30 | 3/3, 3/3, 3/3 |
| q8_0 (8-bit) | 0.000016 | 99.82% | 95/114 (83%) | 15/30 | 3/3, 3/3, 3/3 |
| q4_0 (4-bit) | 0.0041 | 96.74% | 95/114 (83%) | 16/30 | 3/3, 3/3, 3/3 |
| q4_0 + PrismML's key bias | 0.0035 | 96.89% | 95/114 (83%) | 14/30 | 3/3, 3/3, 3/3 |
| 8-bit keys + 4-bit values | 0.0015 | 97.70% | 97/114 (85%) | 16/30 | 3/3, 3/3, 3/3 |

**Reading the table:**
- The 30-prompt scores sit within 3 checks of each other, which is run-to-run noise. Their prompts are only about 1,500 tokens, so the cache type barely matters there.
- The drift measurement does separate the settings:
  - 4-bit drifts about 250 times more than 8-bit (0.0041 vs 0.000016).
  - PrismML's key bias cuts the 4-bit drift by 14%, to 0.0035.
  - 8-bit keys with 4-bit values cut it by 63%, to 0.0015. That costs 4,992 bytes per token instead of 3,456 (2B: 499 MB at 100K instead of 346 MB).
- Every setting found all 3 facts at every length it was tested at, 100K included.
- **Bias file:** 12,672 bytes (12,288 bytes of data: 6 layers × 2 heads × 256 numbers × 4 bytes). It was made from a corpus the model wrote itself (54,135 bytes), with the q4_0 cache's rotation on, which is the combination PrismML measured best.

**Speed: a correction.**
- I first reported that q4_0 made the 2B write at 5–30 tok/s on Metal. That was wrong. The q4_0 run started at 15:39:55, a minute after the loop study's Qwen3.8-27B job (about 19 GB) took the GPU, and the Mac then went 41 of 42 GB into swap.
- The 2B's writing speeds in this table come from that shared period, so they don't compare: f16 40.8, q8_0 75.8, q4_0 10.4, q4_0 + bias 31.1, mixed 35.3 tok/s overall. Only f16 and q8_0 ran before the big job started, and f16's prompts overlapped my llama.cpp Android build.
- With the GPU to itself, the 4B wrote at 89.7 tok/s with f16 and 82.4 with q4_0 (30 prompts each, 6,078 and 5,821 tokens). So q4_0 costs about 8% of writing speed on Metal.
- One slowdown is real: 8-bit keys with 4-bit values read slowly on Metal even with the GPU free.
  - The 2B read 100K tokens at 52 tok/s with it, against about 300 with the others.
  - The 4B read 32K at 53 tok/s, and its 100K check passed my one-hour limit, so it wasn't finished.
  - Mixed key and value types probably take a slower attention path.
  - The phone test doesn't cover this setting yet.

## Mac KV-cache quality, Bonsai 2 4B (2026-12-28, GPU free)

PrismML's `Ternary-Bonsai-2-4B-PQ2_0-MTP-Q8_0.gguf`, with the same method as the 2B. The 30 app prompts ran only with f16 and q4_0, to keep the shared GPU free for the loop study.

| KV cache | KLD vs f16 | Same top token | 30 prompts: checks | Fully right | Recall at 8K / 32K / 100K |
|---|---:|---:|---:|---:|---|
| f16 (16-bit) | 0 | 100% | 103/114 (90%) | 21/30 | 3/3, 3/3, 3/3 |
| q8_0 (8-bit) | 0.000013 | 99.79% | — | — | 3/3, 3/3, 3/3 |
| q4_0 (4-bit) | 0.0034 | 96.94% | 101/114 (89%) | 21/30 | 3/3, 3/3, 3/3 |
| q4_0 + PrismML's key bias | 0.0030 | 96.92% | — | — | 3/3, 3/3, 3/3 |
| 8-bit keys + 4-bit values | 0.0011 | 98.27% | — | — | 3/3, 3/3; 100K over the time limit |

- **As with the 2B:**
  - 4-bit drifts far more than 8-bit but still recalls every fact at 100K;
  - its app-prompt score is within noise of f16 (101 vs 103 of 114).
  - The earlier LiteRT-LM 4B file scored 103.
- **The bias and the mix:**
  - The key bias cuts 4-bit drift by 10% (0.0034 to 0.0030).
  - The 8-bit-key mix cuts it by 67% (to 0.0011).
- **Bias file:** 33,248 bytes (32,768 bytes of data: 8 layers × 4 heads × 256 numbers × 4 bytes), from a 56,266-byte corpus the model wrote itself.
- **Reading speed** at 100K with the GPU free: f16 318, q8_0 325, q4_0 327, q4_0 + bias 327 tok/s.

## What this means for the KV default (owner's answers 9, 10 and 25: 4-bit whenever able)

- **Plain 4-bit (q4_0):**
  - it recalls facts at 100K on both models;
  - it scores the same on the app prompts;
  - it costs about 8% of writing speed on the Mac.

  The phone test decides whether it stays the default there.
- **PrismML's key bias:** it recovers 10–14% of the 4-bit drift for a 12–33 KB file, at no measured cost. That's easy, but it doesn't recover most of the loss, so under answer 10 it stays out unless the owner wants it anyway.
- **8-bit keys with 4-bit values:**
  - it recovers 63–67% of the drift, for 44% more KV memory (2B: 499 MB at 100K instead of 346 MB);
  - on Metal it reads several times slower.

  It needs its own phone measurement before it can be offered.

## Phone speed test, first try (2026-12-28, Bonsai Bench 0.2.0, Galaxy S21 FE)

Only the 2B files were on the phone. The suite ran 4 of its 29 steps; `bench/results/phone/result-20261228-210141.json` has everything.

| Step | Reading (tok/s) | Writing (tok/s) | Peak memory (RSS) |
|---|---:|---:|---:|
| llama-bench, CPU (4 threads, 4-bit KV, weight repacking on) | 78.7 | 31.2 | 1,143 MB |
| llama-bench, Vulkan (Adreno 660) | crashed after 1.2 s (signal 11, null pointer) | | |
| llama-bench, CPU, repacking off | 27.8 | 16.9 | 687 MB |
| llama-server, CPU, 8K context allocated, real 520-token prompt, repacking off | 25.3 | 16.6 | 769 MB (estimate before working memory: 565 MB) |
| llama-bench, CPU, 8 threads | no result: it ran 28 minutes until the owner stopped it | | |

For comparison, Google's LiteRT-LM on the same phone with our exact 2B file (2026-12-28, 256 tokens read, 64 written):

| | Reading (tok/s) | Writing (tok/s) | Peak memory |
|---|---:|---:|---:|
| LiteRT-LM GPU | 224.8 | 10.3 | 1,140 MB |
| LiteRT-LM CPU + YNNPACK | 22.8 | 6.7 | 1,186 MB |

**What this shows:**
- **CPU speed:**
  - llama.cpp's CPU writes 3.0× faster than LiteRT-LM's GPU (31.2 vs 10.3 tok/s) and 4.7× faster than its CPU.
  - It reads 3.5× faster than LiteRT-LM's CPU, but LiteRT-LM's GPU still reads 2.9× faster (224.8 vs 78.7).
  - Example, a 1,000-token message with a 300-token answer: llama.cpp CPU 12.7 s + 9.6 s = 22.3 s, against LiteRT-LM GPU 4.4 s + 29.1 s = 33.6 s.
- **Weight repacking** is worth it: 2.8× faster reading and 1.8× faster writing, for about 456 MB more peak memory.
- **Vulkan** finds the Adreno 660 ("fp16: 1, int dot: 0, matrix cores: none") and loads, then crashes before the first result. There's no backtrace yet.
- **8 threads** on the S21 FE's 4 big + 4 small cores stalled llama.cpp, whose threads spin while they wait for each other. The app must use only the big cores.
- **Not measured:** 32K and 100K contexts, images, 8-bit and 16-bit KV, drafting, the 4B. The suite got stuck at step 5.
- **Other notes:**
  - The phone loaded the `android_armv8.2_2` CPU version (dotprod and fp16), as expected for a Snapdragon 888.
  - Android also closed Bonsai Bench's screen process for "excessive CPU usage" in the background: the screen keeps polling while hidden.

## Phone speed test, second try (2026-12-29, Bonsai Bench 0.2.1, Galaxy S21 FE, 2B, CPU)

All 23 steps finished (`bench/results/phone/result-20261229-105213.json`). Setup: 4 big cores, flash attention, weight repacking on unless noted, a 530-token real prompt for the context steps.

**The first 4 minutes, phone still cool:**

| Step | Reading (tok/s) | Writing (tok/s) | Peak memory (RSS) |
|---|---:|---:|---:|
| llama-bench, 4-bit KV | 77.8 | 30.5 | 1,146 MB |
| same, threads pinned to the big cores | 79.0 | 31.2 | 1,161 MB |
| chat, 8K context, 4-bit KV | 77.3 | 29.5 | 1,234 MB |
| chat, 32K context, 4-bit KV | 79.7 | 23.6 | 1,316 MB |
| chat, 100K context, 4-bit KV | 73.5 | 26.5 | 1,519 MB (PSS 1,434) |
| image, 512 image tokens (519 tokens in all) | 26.7 s to read it | 23.9 | 1,548 MB |
| image, 1,024 image tokens (997 in all) | 101.9 s to read it | 16.2 | 1,642 MB |

**After that the phone was hot.** The same setting (4-bit KV, 8K, repacking on) dropped from 77.3 / 29.5 tok/s at 10:33 to 33.5 / 14.7 at 10:41, about half. These steps are comparable with each other, not with the table above:

| Step (hot phone) | Reading (tok/s) | Writing (tok/s) | Peak memory (RSS) |
|---|---:|---:|---:|
| llama-bench, repacking off | 15.5 | 12.2 | 682 MB |
| chat, 8K, repacking off | 18.4 | 10.8 | 768 MB |
| chat, 8K, 16-bit KV | 36.0 | 12.3 | 1,299 MB |
| chat, 8K, 8-bit KV | 30.3 | 14.5 | 1,167 MB |
| chat, 32K, 8-bit KV | 28.2 | 14.4 | 1,299 MB |
| chat, 8K, 8-bit keys + 4-bit values | 30.8 | 17.3 | 1,229 MB |
| chat, 32K, 8-bit keys + 4-bit values | 31.8 | 14.4 | 1,342 MB |
| chat, 8K, 4-bit KV, no drafting (copy prompt / story prompt) | 33.5 | 14.7 / 14.8 | 1,225 MB |
| same with n-gram drafting | 34.4 | 16.1 / 14.9 | 1,355 MB |
| llama-bench after reading 8,192 tokens | 13.0 | 9.4 | 1,189 MB |
| chat, 100K, 8-bit KV | 27.1 | 14.3 | 1,826 MB |

**What this shows:**
- **100K works on the phone.**
  - With the 4-bit cache, the 2B allocated 100K and answered at 73.5 / 26.5 tok/s, peaking at 1,519 MB. My estimate was 883 MB before working memory and the repacked weights. Repacking adds about 470 MB.
  - Even 8-bit at 100K fit (1,826 MB).
  - Growing the context from 8K to 32K added 82 MB and to 100K 285 MB. The 4-bit KV estimate is 85 and 318 MB.
- **The cache type barely changes speed on the phone's CPU:**
  - 4-bit 33.5 / 14.7, 8-bit 30.3 / 14.5, 16-bit 36.0 / 12.3 tok/s, all with the phone hot.
  - The Mac's quality test found 4-bit recalls as well as 16-bit at 100K, so 4-bit stays the default.
- **Weight repacking is the big lever.** At 8K, chat memory was 1,234 MB with repacking and 768 MB without. Cool-phone speed was 2.8× for reading and 1.8× for writing (first try: 78.7 / 31.2 vs 27.8 / 16.9). This is the owner's new option (`docs/PLAN.md`, 32).
- **Heat roughly halves speed after about 5 minutes** of nonstop work on the Snapdragon 888. Chat is bursty, so it may matter less there. Long reads and long answers will slow down.
- **Images cost mostly the image reader:** about 20 s for 512 image tokens and about 95 s for 1,024, against about 7 s for 530 text tokens. 512 stays the default.
- **N-gram drafting:** in the copy prompt, 102 of 128 drafted tokens were accepted, for 10% faster writing. The story prompt drafted nothing and lost nothing. Cheap to leave on.
- **Pinning threads to the big cores:** no gain (79.0 / 31.2 vs 77.8 / 30.5).
- **Vulkan:** all five memory settings crashed within about 1 s, each at the same spot: `ggml_backend_buft_alloc_buffer_n`, allocating the model's GPU buffer. Memory settings don't help, so it needs a code fix in llama.cpp's Vulkan backend (or a newer release). The 4B wasn't on the phone.

## Keeping the empty think block in past answers (Mac CPU, 2026-12-29, owner's answer 36.10)

**The question.** With thinking off, the app writes after `<|im_start|>assistant\n<think>\n\n</think>\n\n`. It then rewrites the turn the way the GGUF template shows past answers, without the empty think block, by restoring a snapshot and re-reading the answer ("Saving the chat…"). On the phone that re-read costs about 13 s per 1,000 answer tokens with the 2B in Faster mode (it reads about 75 tokens a second). Keeping the empty think block would skip it. Would it change later answers?

**The test** (`bench/mac/think_block_history.py`, results in `bench/results/mac/think-block-*.json`):
- 60 three-turn chats from a fixed seed. The last question depends on the earlier turns:
  - 20 *chain* chats: a × b, then + c, then − d;
  - 20 *recall* chats: a name and a city, then a sum, then "which city?";
  - 20 *list* chats: four words, then "how many?", then "the third word?".
- The past answers are the right ones and the same in both forms. Only their form differs:
  - *exact*: as the template shows them (what the app does);
  - *kept*: with the empty think block left in (no re-read).
- Each last question is answered greedily (always the most likely token) with a 4-bit cache on the Mac's CPU.
- "Right" means the answer contains the expected number or word. "KL" measures how far the first answer token's probabilities moved between the two forms, over the top 10 tokens of either: 0 means no change.

| | 2B exact | 2B kept | 4B exact | 4B kept |
|---|---:|---:|---:|---:|
| Right, of 60 | 55 | 59 | 60 | 60 |
| chain / recall / list, of 20 each | 20 / 20 / 15 | 20 / 20 / 19 | 20 / 20 / 20 | 20 / 20 / 20 |
| Same answer in both forms, of 60 | 22 | | 59 | |
| Answers with a stray `</think>`, of 60 | 0 | 29 | 0 | 0 |
| First-token KL: mean / median / largest | 0.451 / 0.060 / 3.958 | | 0.078 / 0.000 / 4.570 | |

**What this shows:**
- **The 2B learns the empty block's pattern and repeats it.** With past answers kept that way, 29 of its 60 answers had a stray `</think>` in them, and then said the answer again: `142` became `142\n</think>\n\n142`, and `Hanoi` became `Hanoi\n</think>\n\nHanoi`. The app would show that `</think>` in the answer. The "right" count rises from 55 to 59 only because those broken answers still contain the right word, and the kept form happened to fix 4 of the 2B's list answers (in the exact form, 5 were wrong, such as "Rocket" for "basket").
- **The 4B barely notices:** 59 of 60 answers are the same. The one that differs is only shorter (`302 - 6 = 296` against `296`), and both are right.
- **So the app keeps the exact form for both** (0.3.0 doesn't change it). For the 4B alone, skipping the re-read looked safe, but the owner decided (2026-12-29) to keep the exact form for both models: one behaviour, the template's own form, and no 4B-only path to test.
- This is 60 short chats on the Mac's CPU with greedy answers. The phone samples (temperature 0.7) and has longer chats; the 2B's habit would likely show there too.
