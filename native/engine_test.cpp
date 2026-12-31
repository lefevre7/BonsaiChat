// Mac check of the Bonsai Chat engine, on the CPU. Same turn format as the app:
//   user turn -> snapshot -> generation prompt -> generate -> restore snapshot ->
//   assistant turn as the chat template renders history (no thinking) -> save.
//
//   engine_test MODEL.gguf MMPROJ.gguf IMAGE.png WORKDIR
#include <cctype>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "engine.h"

using bonsai::Engine;

static std::string user_turn(const std::string& sys, bool first, const std::string& content) {
  std::string s;
  if (first && !sys.empty()) s += "<|im_start|>system\n" + sys + "<|im_end|>\n";
  return s + "<|im_start|>user\n" + content + "<|im_end|>\n";
}
static std::string gen_prompt(bool think) {
  return std::string("<|im_start|>assistant\n") + (think ? "<think>\n" : "<think>\n\n</think>\n\n");
}
static std::string history_turn(const std::string& answer) { return "<|im_start|>assistant\n" + answer + "<|im_end|>\n"; }

static std::string trim(std::string s) {
  size_t a = s.find_first_not_of(" \n\r\t");
  size_t b = s.find_last_not_of(" \n\r\t");
  return a == std::string::npos ? "" : s.substr(a, b - a + 1);
}

static int failures = 0;
static void check(bool ok, const std::string& what) {
  std::printf("%s %s\n", ok ? "PASS" : "FAIL", what.c_str());
  if (!ok) ++failures;
}

// The last whole number in s (or -1), and whether t holds the next numbers of a count that stopped in s.
static int last_number(const std::string& s) {
  int n = -1;
  size_t i = 0;
  while (i < s.size()) {
    if (isdigit(static_cast<unsigned char>(s[i]))) {
      size_t j = i;
      while (j < s.size() && isdigit(static_cast<unsigned char>(s[j]))) ++j;
      if (j < s.size()) n = std::stoi(s.substr(i, j - i));  // a number cut off at the very end doesn't count
      i = j;
    } else {
      ++i;
    }
  }
  return n;
}

struct Turn {
  std::string answer, thinking;
};

static Turn ask(Engine& e, const std::string& work, bool first, const std::string& content, bool think,
                int max_tokens = 256) {
  const std::string snap = work + "/snap.state";
  Turn t;
  if (!e.eval_text(user_turn("You are a helpful assistant.", first, content))) {
    std::printf("eval failed: %s\n", e.error().c_str());
    return t;
  }
  double read_ms = e.stats().prompt_ms;
  int read_n = e.stats().prompt_tokens;
  e.save_state(snap);
  e.eval_text(gen_prompt(think));
  bonsai::Sampling s;
  if (think) {
    s.temperature = 1.0f; s.top_p = 0.95f; s.presence_penalty = 1.0f;
  }
  s.seed = 1;
  std::string text;
  e.generate(s, max_tokens, [&](const std::string& piece) { text += piece; return true; });
  const auto& st = e.stats();
  std::printf("  read %d tokens in %.0f ms (%.1f tok/s); wrote %d in %.0f ms (%.1f tok/s); first token %.0f ms; n_past %d/%d\n",
              read_n, read_ms, read_n * 1000.0 / (read_ms > 0 ? read_ms : 1), st.gen_tokens, st.gen_ms,
              st.gen_tokens * 1000.0 / (st.gen_ms > 0 ? st.gen_ms : 1), st.first_token_ms, e.n_past(), e.n_ctx());
  if (think) {
    size_t end = text.find("</think>");
    t.thinking = trim(end == std::string::npos ? text : text.substr(0, end));
    t.answer = end == std::string::npos ? "" : trim(text.substr(end + 8));
  } else {
    t.answer = trim(text);
  }
  // Rewrite history the way the template renders it: restore, then the plain answer.
  e.load_state(snap);
  e.eval_text(history_turn(t.answer));
  std::printf("  answer: %s\n", t.answer.substr(0, 300).c_str());
  return t;
}

int main(int argc, char** argv) {
  if (argc < 5) {
    std::fprintf(stderr, "usage: %s MODEL MMPROJ IMAGE_RGB_FILE WORKDIR\n", argv[0]);
    return 2;
  }
  const std::string model = argv[1], mmproj = argv[2], image = argv[3], work = argv[4];
  Engine::init_backends("");
  Engine e;
  check(e.load_model(model, 8, true), "load model (repack on)");
  check(e.new_context(8192, "q4_0", "q4_0"), "8K context, 4-bit KV");

  Turn t1 = ask(e, work, true, "What is 36 x 25? Answer with the number only.", false);
  check(t1.answer.find("900") != std::string::npos, "turn 1: 36 x 25 = 900");
  Turn t2 = ask(e, work, false, "Now add 100 to that. Answer with the number only.", false);
  check(t2.answer.find("1000") != std::string::npos || t2.answer.find("1,000") != std::string::npos, "turn 2 remembers turn 1: 1000");

  int past = e.n_past();
  // Saved at 8K, loaded later into 32K: the app's copy kept for editing the last question (0.3.1)
  // can come from before the chat grew.
  const std::string small = work + "/chat-8k.state";
  check(e.save_state(small), "save the 8K chat memory");
  check(e.grow_context(32768) && e.n_ctx() == 32768 && e.n_past() == past, "grow 8K -> 32K keeps the chat memory");
  Turn t3 = ask(e, work, false, "What multiplication did I ask you about first? Answer briefly.", false);
  check(t3.answer.find("36") != std::string::npos && t3.answer.find("25") != std::string::npos, "turn 3 after growing: recalls 36 x 25");

  const std::string saved = work + "/chat.state";
  check(e.save_state(saved), "save chat memory");
  int past2 = e.n_past();
  check(e.new_context(32768, "q4_0", "q4_0") && e.n_past() == 0, "fresh context");
  check(e.load_state(saved) && e.n_past() == past2, "load chat memory (n_past " + std::to_string(e.n_past()) + ")");
  Turn t4 = ask(e, work, false, "And what was the result after adding 100? Number only.", false);
  check(t4.answer.find("1000") != std::string::npos || t4.answer.find("1,000") != std::string::npos, "turn 4 after reload: 1000");

  check(e.new_context(32768, "q4_0", "q4_0") && e.load_state(small) && e.n_past() == past,
        "load the 8K memory file into a 32K context (n_past " + std::to_string(e.n_past()) + ")");
  Turn t4b = ask(e, work, false, "What was the result after adding 100? Number only.", false);
  check(t4b.answer.find("1000") != std::string::npos || t4b.answer.find("1,000") != std::string::npos,
        "a turn after loading the 8K file into 32K: 1000");

  Turn t5 = ask(e, work, false, "Is 17 a prime number? Think it through, then answer yes or no.", true, 1500);
  check(!t5.thinking.empty() && (t5.answer.find("es") != std::string::npos), "thinking on: thinks, then answers yes");

  // Stopping (the app's rules since 0.2.0): a Stop pressed between reading and writing stops the
  // writing, and a Stop while the app saves the turn is ignored, so the saved memory is whole.
  {
    e.reset_cancel();
    e.set_cancellable(true);
    check(e.eval_text(user_turn("You are a helpful assistant.", false, "Say hello.") + gen_prompt(false)),
          "read a question for the stop checks");
    e.cancel();  // pressed after the read, before generate() starts
    bonsai::Sampling s;
    s.seed = 1;
    std::string out;
    bool ok = e.generate(s, 50, [&](const std::string& p) { out += p; return true; });
    check(ok && e.stats().cancelled && e.stats().gen_tokens == 0, "a Stop pressed before writing isn't forgotten");
    e.set_cancellable(false);
    e.cancel();  // pressed while saving
    int before = e.n_tokens();
    check(e.eval_text(history_turn("Hello!")) && e.n_tokens() > before, "a Stop while saving is ignored");
    e.reset_cancel();
    e.set_cancellable(true);
  }

  // Growing while writing: the answer fills the context, the context grows, and writing goes on
  // where it stopped (the app does this when an answer outgrows 8K or 32K).
  {
    check(e.new_context(1024, "q4_0", "q4_0"), "1K context for the grow-while-writing check");
    e.eval_text(user_turn("You are a helpful assistant.", true,
                          "Count from 1 to 500, one number per line, with nothing else.") + gen_prompt(false));
    bonsai::Sampling s;
    s.seed = 1;
    s.presence_penalty = 0.0f;  // counting repeats digits and line breaks
    std::string before, after;
    bool ok1 = e.generate(s, 3000, [&](const std::string& p) { before += p; return true; });
    check(!ok1 && e.n_tokens() == e.n_ctx(), "writing stops when the 1K context is full (" + e.error() + ", cells " +
                                                std::to_string(e.n_tokens()) + ")");
    int stopped_at = last_number(before);
    check(e.grow_context(4096) && e.n_ctx() == 4096, "grow 1K -> 4K in the middle of the answer");
    bool ok2 = e.generate(s, 200, [&](const std::string& p) { after += p; return true; });
    int wrote = e.stats().gen_tokens;
    std::printf("  the count stopped at %d; after growing it went on with: %s\n", stopped_at,
                trim(after.substr(0, 60)).c_str());
    check(ok2 && wrote >= 100, "keeps writing after growing (" + std::to_string(wrote) + " tokens)");
    check(stopped_at > 0 && after.find(std::to_string(stopped_at + 2)) != std::string::npos,
          "the count goes on from where it stopped (" + std::to_string(stopped_at + 2) + " is there)");
  }

  // Image: raw RGB file written by the test script (width, height in the name).
  std::ifstream f(image, std::ios::binary);
  std::vector<unsigned char> rgb((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
  int w = 1280, h = 960;
  check(rgb.size() == static_cast<size_t>(w * h * 3), "test image loaded (" + std::to_string(rgb.size()) + " bytes)");
  check(e.load_image_reader(mmproj, 512), "load the image reader (512 image tokens)");
  const std::string snap = work + "/snap.state";
  std::string content = std::string(Engine::marker()) + "Describe this image briefly and copy any text in it.";
  bool ok = e.eval_with_images(user_turn("", false, content), {w}, {h}, {rgb.data()});
  check(ok, std::string("read the image: ") + (ok ? std::to_string(e.stats().prompt_tokens) + " tokens in " +
                                                     std::to_string(static_cast<int>(e.stats().prompt_ms)) + " ms" : e.error()));
  std::printf("  after the image: n_past %d, cache cells %d\n", e.n_past(), e.n_tokens());
  check(e.n_tokens() >= e.n_past() + 400, "a picture fills more cache cells than positions (M-RoPE)");
  e.save_state(snap);
  e.eval_text(gen_prompt(false));
  std::string text;
  bonsai::Sampling s;
  s.seed = 1;
  e.generate(s, 120, [&](const std::string& p) { text += p; return true; });
  std::printf("  image answer: %s\n", trim(text).c_str());
  check(text.find("BONSAI") != std::string::npos || text.find("Bonsai") != std::string::npos ||
        text.find("circle") != std::string::npos, "image answer mentions the picture");
  std::printf("%s: %d failures\n", failures ? "FAILED" : "ALL PASSED", failures);
  return failures ? 1 : 0;
}
