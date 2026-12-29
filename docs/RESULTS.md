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
