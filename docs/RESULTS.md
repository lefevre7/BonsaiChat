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
| 8-bit keys + 4-bit values | 0.0015 | 97.70% | 97/114 (85%) | 16/30 | 3/3 at 8K; 32K and 100K not run |

**Reading the table:**
- The 30-prompt scores sit within 3 checks of each other, which is run-to-run noise. Their prompts are only about 1,500 tokens, so the cache type barely matters there.
- The drift measurement does separate the settings:
  - 4-bit drifts about 250 times more than 8-bit (0.0041 vs 0.000016).
  - PrismML's key bias cuts the 4-bit drift by 14%, to 0.0035.
  - 8-bit keys with 4-bit values cut it by 63%, to 0.0015. That costs 4,992 bytes per token instead of 3,456 (2B: 499 MB at 100K instead of 346 MB).
- Every setting found all 3 facts at every length it was tested at, 100K included.
- **Bias file:** 12,672 bytes (12,288 bytes of data: 6 layers × 2 heads × 256 numbers × 4 bytes). It was made from a corpus the model wrote itself (54,135 bytes), with the q4_0 cache's rotation on, which is the combination PrismML measured best.

**Speed warning:**
- On Metal, the q4_0 cache made the 2B write at 5–30 tok/s, against about 80 with f16 or q8_0.
- Reading stayed at 150–1,500 tok/s.
- The phone's speed test measures q4_0, q8_0 and f16 on its CPU and through Vulkan before 4-bit becomes the default.

**Not finished:**
- The 4B, and the mixed setting's 32K and 100K recall. They were stopped at 16:45 so the loop study's GPU job (about 19 GB, Qwen3.8-27B) could finish: the Mac was 41 of 42 GB into swap, and a 32K read had dropped to 14 tok/s.
- To resume:
  ```bash
  /usr/bin/python3 -I bench/mac/kv_quality.py --model 2b --steps recall --only q8k_q4v
  /usr/bin/python3 -I bench/mac/kv_quality.py --model 4b
  ```
- The reading speeds in the summary file were measured while other jobs shared the GPU, so they aren't comparable.
