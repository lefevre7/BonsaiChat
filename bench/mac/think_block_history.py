"""Does keeping the empty think block in past answers change Bonsai 2's later answers?

The app (thinking off) answers after `<|im_start|>assistant\n<think>\n\n</think>\n\n`, then
rewrites the turn as the GGUF template renders history, `<|im_start|>assistant\n{answer}<|im_end|>\n`,
by restoring a snapshot and re-reading the answer ("Saving the chat…"). On the phone that re-read
costs the answer's length at reading speed: about 13 s for 1,000 tokens with the 2B (Faster).
Keeping the empty think block would skip it. Owner's answer 10A (2026-12-29): measure first.

60 three-turn chats, built from a fixed seed, whose last question depends on the earlier turns:
  chain   a × b, then + c, then - d        (the answer is a number)
  recall  name and city, a sum, then "which city?"
  list    four words, how many, then "the third word?"
The past answers are the right ones and the same in both forms, so only the history form differs:
  exact   past answers as the template renders them (what the app does)
  kept    past answers keep `<think>\n\n</think>\n\n` (no re-read)
Each final question is answered greedily (temperature 0) with a 4-bit KV cache on the Mac's CPU.
Measured: right answers in each form, answers that are the same, and how the first answer token's
probabilities move (KL divergence over the top 10 tokens of either form; 0 = no change).

  /usr/bin/python3 -I bench/mac/think_block_history.py --model 2b

Run from the BonsaiChat folder. CPU only (the Mac's GPU is shared). Results go to bench/results/mac/.
"""

import argparse
import json
import math
import os
import random
import subprocess
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BIN = os.path.join(ROOT, "third_party", "llama.cpp", "build-mac", "bin")
OUT = os.path.join(ROOT, "bench", "results", "mac")
MODELS = {
    "2b": os.path.join(ROOT, "models", "Ternary-Bonsai-2-2B-gguf", "Ternary-Bonsai-2-2B-PQ2_0.gguf"),
    "4b": os.path.join(ROOT, "models", "Ternary-Bonsai-2-4B-gguf", "Ternary-Bonsai-2-4B-PQ2_0-MTP-Q8_0.gguf"),
}
PORT = 8093
SYSTEM = "You are a helpful assistant."
NAMES = ["Anna", "Ben", "Chloe", "David", "Elena", "Farid", "Grace", "Hiro", "Ines", "Jonas"]
CITIES = ["Lisbon", "Denver", "Osaka", "Nairobi", "Oslo", "Lima", "Cairo", "Dublin", "Hanoi", "Perth"]
WORDS = ["apple", "river", "stone", "candle", "violin", "garden", "pencil", "tiger", "mirror", "rocket",
         "lemon", "anchor", "button", "forest", "planet", "basket"]


def chats(seed=7):
  r = random.Random(seed)
  out = []
  for _ in range(20):
    a, b, c, d = r.randint(11, 39), r.randint(3, 9), r.randint(10, 90), r.randint(2, 9)
    out.append({"kind": "chain", "want": str(a * b + c - d), "turns": [
        (f"What is {a} x {b}? Answer with the number only.", str(a * b)),
        (f"Add {c} to that. Answer with the number only.", str(a * b + c)),
        (f"Now subtract {d}. Answer with the number only.", None)]})
    name, city = r.choice(NAMES), r.choice(CITIES)
    x, y = r.randint(2, 20), r.randint(2, 20)
    out.append({"kind": "recall", "want": city, "turns": [
        (f"My name is {name} and I live in {city}. Just say OK.", "OK."),
        (f"What is {x} + {y}? Answer with the number only.", str(x + y)),
        ("Which city do I live in? Answer with one word.", None)]})
    words = r.sample(WORDS, 4)
    out.append({"kind": "list", "want": words[2], "turns": [
        (f"Remember these words in order: {', '.join(words)}. Just say OK.", "OK."),
        ("How many words did I give you? Answer with the number only.", "4"),
        ("What was the third word? Answer with one word.", None)]})
  return out


def prompt(chat, kept):
  p = f"<|im_start|>system\n{SYSTEM}<|im_end|>\n"
  for question, answer in chat["turns"]:
    p += f"<|im_start|>user\n{question}<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    if answer is None:
      return p
    if not kept:
      p = p[: -len("<think>\n\n</think>\n\n")]
    p += f"{answer}<|im_end|>\n"
  return p


def post(path, body):
  req = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", json.dumps(body).encode(), {"Content-Type": "application/json"})
  with urllib.request.urlopen(req, timeout=600) as r:
    return json.load(r)


def ask(p):
  j = post("/completion", {"prompt": p, "n_predict": 16, "temperature": 0, "top_k": 1, "n_probs": 10,
                           "cache_prompt": False, "stop": ["<|im_end|>"]})
  first = j["completion_probabilities"][0]
  tops = {t["token"]: math.exp(t["logprob"]) if "logprob" in t else t["prob"] for t in first["top_logprobs"]}
  return j["content"].strip(), tops


def kl(p, q, floor=1e-6):
  """KL(p || q) over the tokens either distribution lists, each renormalized; missing tokens get a tiny floor."""
  keys = set(p) | set(q)
  ps = {k: p.get(k, floor) for k in keys}
  qs = {k: q.get(k, floor) for k in keys}
  sp, sq = sum(ps.values()), sum(qs.values())
  return sum((ps[k] / sp) * math.log((ps[k] / sp) / (qs[k] / sq)) for k in keys)


def main():
  ap = argparse.ArgumentParser()
  ap.add_argument("--model", choices=MODELS, default="2b")
  args = ap.parse_args()
  os.makedirs(OUT, exist_ok=True)
  log = open(os.path.join(OUT, f"think-block-{args.model}.server.log"), "w")
  server = subprocess.Popen([os.path.join(BIN, "llama-server"), "-m", MODELS[args.model], "--device", "none", "-ngl", "0",
                             "-t", "8", "-c", "4096", "-fa", "on", "-ctk", "q4_0", "-ctv", "q4_0", "--port", str(PORT),
                             "--host", "127.0.0.1", "-np", "1"], stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
  try:
    for _ in range(300):
      try:
        with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2) as r:
          if b"ok" in r.read():
            break
      except OSError:
        time.sleep(1)
    rows = []
    t0 = time.time()
    for c in chats():
      exact, p_exact = ask(prompt(c, kept=False))
      kept, p_kept = ask(prompt(c, kept=True))
      ok = lambda a: c["want"].lower() in a.lower()
      rows.append({"kind": c["kind"], "want": c["want"], "exact": exact, "kept": kept,
                   "exact_ok": ok(exact), "kept_ok": ok(kept), "same": exact == kept, "kl": kl(p_exact, p_kept)})
    summary = {"model": args.model, "chats": len(rows), "seconds": round(time.time() - t0, 1),
               "exact_right": sum(r["exact_ok"] for r in rows), "kept_right": sum(r["kept_ok"] for r in rows),
               "same_answer": sum(r["same"] for r in rows),
               "kl_mean": sum(r["kl"] for r in rows) / len(rows), "kl_max": max(r["kl"] for r in rows), "by_kind": {}}
    for k in ("chain", "recall", "list"):
      ks = [r for r in rows if r["kind"] == k]
      summary["by_kind"][k] = {"chats": len(ks), "exact_right": sum(r["exact_ok"] for r in ks),
                               "kept_right": sum(r["kept_ok"] for r in ks), "same_answer": sum(r["same"] for r in ks)}
    with open(os.path.join(OUT, f"think-block-{args.model}.json"), "w") as f:
      json.dump({"summary": summary, "rows": rows}, f, indent=1)
    print(json.dumps(summary, indent=1))
    for r in rows:
      if not r["same"]:
        print(f"differs ({r['kind']}, want {r['want']}): exact {r['exact']!r}  kept {r['kept']!r}")
  finally:
    server.terminate()
    server.wait(timeout=30)


if __name__ == "__main__":
  sys.exit(main())
