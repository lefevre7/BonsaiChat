"""KV-cache quality test on the Mac for Bonsai 2 through llama.cpp (PrismML's fork).

For each KV setting (f16, q8_0, q4_0, q4_0 + PrismML's key bias, q8_0 keys + q4_0 values):
  kld     logit KL divergence against an f16 cache (llama-perplexity, 3 chunks of 4,096 tokens)
  prompts the 30 app prompts (gemma-lab/bonsai2/eval/prompts/app_prompts.jsonl), greedy,
          thinking off, written in the app's result format so eval/compare.py scores them
  recall  three facts hidden at 10%, 50% and 90% of 8K, 32K and 100K tokens of filler

  python -I bench/mac/kv_quality.py --model 2b --steps bias,kld,prompts,recall

Run from the BonsaiChat folder. Results go to bench/results/mac/.
"""

import argparse
import json
import os
import random
import signal
import subprocess
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BIN = os.path.join(ROOT, "third_party", "llama.cpp", "build-mac", "bin")
TOOLS = os.path.join(ROOT, "third_party", "llama.cpp", "tools")
OUT = os.path.join(ROOT, "bench", "results", "mac")
WORK = os.path.join(ROOT, "build-out", "mac-quality")
PROMPTS = os.path.expanduser("~/AndroidStudioProjects/gemma-lab/bonsai2/eval/prompts/app_prompts.jsonl")
MODELS = {
    "2b": os.path.join(ROOT, "models", "Ternary-Bonsai-2-2B-gguf", "Ternary-Bonsai-2-2B-PQ2_0.gguf"),
    "4b": os.path.join(ROOT, "models", "Ternary-Bonsai-2-4B-gguf", "Ternary-Bonsai-2-4B-PQ2_0-MTP-Q8_0.gguf"),
}
PORT = 8091
RECALL_SIZES = [8_000, 32_000, 100_000]
SERVER_CTX = 106_496  # room for the 100K haystack, the question and the answer


def bias_path(model):
  return os.path.join(WORK, f"{model}-kv-bias-q4_0.gguf")


def configs(model):
  return {
      "f16": ["-ctk", "f16", "-ctv", "f16"],
      "q8_0": ["-ctk", "q8_0", "-ctv", "q8_0"],
      "q4_0": ["-ctk", "q4_0", "-ctv", "q4_0"],
      "q4_0+bias": ["-ctk", "q4_0", "-ctv", "q4_0", "--kv-mean-center", bias_path(model)],
      "q8k_q4v": ["-ctk", "q8_0", "-ctv", "q4_0"],
  }


def log(msg):
  print(time.strftime("%H:%M:%S"), msg, flush=True)


def post(path, body, timeout=3600):
  req = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=json.dumps(body).encode(),
                               headers={"Content-Type": "application/json"})
  with urllib.request.urlopen(req, timeout=timeout) as r:
    return json.loads(r.read())


class Server:
  def __init__(self, model, kv_args, ctx=SERVER_CTX):
    self.cmd = [os.path.join(BIN, "llama-server"), "-m", MODELS[model], "-c", str(ctx), "-np", "1",
                "-fa", "on", "-ngl", "99", "--host", "127.0.0.1", "--port", str(PORT), "--no-webui"] + kv_args
    self.logf = None
    self.proc = None

  def __enter__(self):
    os.makedirs(WORK, exist_ok=True)
    self.logf = open(os.path.join(WORK, "server.log"), "w")
    self.proc = subprocess.Popen(self.cmd, stdout=self.logf, stderr=subprocess.STDOUT)
    for _ in range(300):
      try:
        with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2) as r:
          if r.status == 200:
            return self
      except Exception:  # pylint: disable=broad-except
        pass
      if self.proc.poll() is not None:
        raise RuntimeError(f"server exited with {self.proc.returncode}; see {self.logf.name}")
      time.sleep(1)
    raise RuntimeError("server not ready after 300 s")

  def __exit__(self, *exc):
    self.proc.send_signal(signal.SIGTERM)
    try:
      self.proc.wait(timeout=30)
    except subprocess.TimeoutExpired:
      self.proc.kill()
    self.logf.close()


def chat(messages, max_tokens):
  body = {"messages": messages, "max_tokens": max_tokens, "temperature": 0, "top_k": 1, "seed": 1,
          "chat_template_kwargs": {"enable_thinking": False}}
  t0 = time.time()
  d = post("/v1/chat/completions", body)
  m = d["choices"][0]["message"]
  return m.get("content") or "", m.get("reasoning_content") or "", d.get("timings", {}), time.time() - t0


# ---------------------------------------------------------------------- bias

def step_bias(model):
  corpus = os.path.join(WORK, f"{model}-calib-corpus.txt")
  if not os.path.exists(corpus):
    log(f"{model}: generating the calibration corpus with the model itself")
    subprocess.run([os.path.join(TOOLS, "kv-mean-center", "make-calib-corpus.sh"), "-s", os.path.join(BIN, "llama-server"),
                    "-m", MODELS[model], "-o", corpus, "-g", "99", "-p", str(PORT)], check=True)
  log(f"{model}: corpus {os.path.getsize(corpus):,} bytes; measuring the key bias (q4_0 cache, rotation on)")
  subprocess.run([os.path.join(BIN, "llama-kv-mean-center"), "-m", MODELS[model], "-f", corpus, "-o", bias_path(model),
                  "-ctk", "q4_0", "-fa", "on", "-ngl", "99", "-c", "512"], check=True,
                 stdout=subprocess.DEVNULL, stderr=open(os.path.join(WORK, f"{model}-bias.log"), "w"))
  log(f"{model}: bias written, {os.path.getsize(bias_path(model)):,} bytes")


# ----------------------------------------------------------------------- kld

def eval_text():
  path = os.path.join(WORK, "kld-text.txt")
  if not os.path.exists(path):
    parts = []
    for p in ["~/AndroidStudioProjects/gemma-lab/bonsai2/docs/RESULTS.md",
              "~/AndroidStudioProjects/gemma-lab/bonsai2/docs/PLAN.md",
              "~/AndroidStudioProjects/gemma-lab/bonsai2/AGENTS.md",
              "~/AndroidStudioProjects/BonsaiChat/docs/PLAN.md"]:
      with open(os.path.expanduser(p)) as f:
        parts.append(f.read())
    with open(path, "w") as f:
      f.write("\n\n".join(parts))
  return path


def step_kld(model):
  base = os.path.join(WORK, f"{model}-kld-base.bin")
  results = {}
  for name, kv in configs(model).items():
    args = [os.path.join(BIN, "llama-perplexity"), "-m", MODELS[model], "-f", eval_text(), "-c", "4096",
            "--chunks", "3", "-fa", "on", "-ngl", "99"] + kv
    if name == "f16":
      args += ["--kl-divergence-base", base]
    else:
      args += ["--kl-divergence-base", base, "--kl-divergence"]
    log(f"{model}: kld {name}")
    p = subprocess.run(args, capture_output=True, text=True)
    out = p.stdout + p.stderr
    with open(os.path.join(WORK, f"{model}-kld-{name}.log"), "w") as f:
      f.write(out)
    res = {}
    for line in out.splitlines():
      s = line.strip()
      for key, label in [("Mean    KLD:", "mean_kld"), ("Same top p:", "same_top_p"), ("Mean PPL(Q)", "ppl_q"),
                         ("Final estimate: PPL", "ppl")]:
        if key in s:
          try:
            res[label] = float(s.split(":", 1)[1].split()[0].replace("%", ""))
          except (ValueError, IndexError):
            pass
    results[name] = res
    log(f"{model}: kld {name} -> {res}")
  if os.path.exists(base):
    os.remove(base)
  return results


# ------------------------------------------------------------------- prompts

def step_prompts(model, name):
  with open(PROMPTS) as f:
    prompts = [json.loads(l) for l in f if l.strip()]
  answers = []
  for p in prompts:
    msgs = ([{"role": "system", "content": p["system"]}] if p.get("system") else []) + \
           [{"role": "user", "content": p["user"]}]
    text, thought, timings, secs = chat(msgs, 1024)
    answers.append({"id": p["id"], "output": text.strip(), "thought": thought, "seconds": secs,
                    "tokens": timings.get("predicted_n")})
  run = {"kind": "prompts", "model": os.path.basename(MODELS[model]), "backend": "Mac Metal (llama.cpp)",
         "kv": name, "thinking": False, "sampler": {"source": "greedy"}, "answers": answers}
  path = os.path.join(OUT, f"bonsai2-{model}-llamacpp-{name}-greedy-nothink.json")
  with open(path, "w") as f:
    json.dump({"device": {"name": "Mac (M4 Pro)"}, "runs": [run]}, f, indent=1)
  log(f"{model}: prompts {name} saved to {os.path.basename(path)}")


# -------------------------------------------------------------------- recall

NEEDLES = [
    ("The code word for the north gate is MARIGOLD-58.", "MARIGOLD-58"),
    ("The lighthouse keeper's cat is named Biscuit.", "Biscuit"),
    ("The quarterly meeting was moved to room 7B on the fourth floor.", "7B"),
]
QUESTION = ("Answer from the text above. What is the code word for the north gate? "
            "What is the lighthouse keeper's cat named? Which room was the quarterly meeting moved to? "
            "Answer in three short lines.")
WORDS = ("river field morning village market bridge orchard harvest lantern window garden road hill "
         "kettle bread letter wagon meadow cloud stone fence path barn well bell ladder basket").split()
VERBS = "walked carried painted counted repaired visited watched cleaned opened gathered".split()
PEOPLE = "the baker|the miller|a farmer|the teacher|an old sailor|the carpenter|two children|the mayor".split("|")


def filler_paragraph(rng):
  sents = []
  for _ in range(rng.randint(4, 7)):
    sents.append(f"{rng.choice(PEOPLE).capitalize()} {rng.choice(VERBS)} the {rng.choice(WORDS)} near the "
                 f"{rng.choice(WORDS)} while the {rng.choice(WORDS)} stayed {rng.choice(['quiet', 'busy', 'cold', 'bright', 'still'])}.")
  return " ".join(sents)


def ntokens(text):
  return len(post("/tokenize", {"content": text})["tokens"])


def haystack(size, seed):
  rng = random.Random(seed)
  paras, total = [], 0
  while total < size:
    p = filler_paragraph(rng)
    paras.append(p)
    total += ntokens(p) + 1
  for frac, (fact, _) in zip([0.1, 0.5, 0.9], NEEDLES):
    paras.insert(int(len(paras) * frac), fact)
  return "\n\n".join(paras)


def step_recall(model, name, stacks):
  rows = []
  for size in RECALL_SIZES:
    text = stacks[size]
    content, _, timings, secs = chat([{"role": "user", "content": text + "\n\n" + QUESTION}], 120)
    found = [key for _, key in NEEDLES if key.lower() in content.lower()]
    rows.append({"size": size, "prompt_tokens": timings.get("prompt_n"), "found": len(found), "of": len(NEEDLES),
                 "answer": content.strip(), "prompt_tok_s": timings.get("prompt_per_second"), "seconds": secs})
    log(f"{model}: recall {name} {size:,}: {len(found)}/3 ({timings.get('prompt_per_second', 0):.0f} tok/s reading)")
  return rows


def main():
  ap = argparse.ArgumentParser()
  ap.add_argument("--model", choices=sorted(MODELS), required=True)
  ap.add_argument("--steps", default="bias,kld,prompts,recall")
  ap.add_argument("--only", default="", help="comma-separated KV settings to run (default: all)")
  args = ap.parse_args()
  steps = args.steps.split(",")
  os.makedirs(OUT, exist_ok=True)
  os.makedirs(WORK, exist_ok=True)
  summary_path = os.path.join(OUT, f"bonsai2-{args.model}-kv-summary.json")
  summary = json.load(open(summary_path)) if os.path.exists(summary_path) else {}
  if "bias" in steps:
    step_bias(args.model)
  if "kld" in steps:
    summary["kld"] = step_kld(args.model)
    json.dump(summary, open(summary_path, "w"), indent=1)
  if "prompts" in steps or "recall" in steps:
    stacks = None
    for name, kv in configs(args.model).items():
      if args.only and name not in args.only.split(","):
        continue
      log(f"{args.model}: server with {name}")
      with Server(args.model, kv):
        if "prompts" in steps:
          step_prompts(args.model, name)
        if "recall" in steps:
          if stacks is None:
            stacks = {s: haystack(s, seed=s) for s in RECALL_SIZES}
          summary.setdefault("recall", {})[name] = step_recall(args.model, name, stacks)
          json.dump(summary, open(summary_path, "w"), indent=1)
  log("done")


if __name__ == "__main__":
  sys.exit(main())
