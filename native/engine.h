// Bonsai Chat engine: a thin layer over llama.cpp (PrismML's fork) and libmtmd.
//
// One model, one context, one conversation (sequence 0) at a time. The app formats
// the chat turns (Qwen3.5 ChatML) and calls:
//   load_model -> new_context -> eval_text / eval_with_images -> generate -> ...
// State helpers save a conversation's model memory (KV cache + linear-attention
// state) to a file, restore it, and grow the context without re-reading the chat.
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;
struct llama_sampler;
struct mtmd_context;

namespace bonsai {

struct Sampling {
  float temperature = 0.7f;
  float top_p = 0.8f;
  int top_k = 20;
  float min_p = 0.0f;
  float presence_penalty = 1.5f;
  float repetition_penalty = 1.0f;
  int penalty_last_n = 64;
  uint32_t seed = 0xFFFFFFFF;  // random
};

struct Stats {
  int prompt_tokens = 0;      // tokens read in the last eval
  double prompt_ms = 0;       // time to read them (includes the image reader)
  int gen_tokens = 0;         // tokens written in the last generate
  double gen_ms = 0;
  double first_token_ms = 0;  // from generate() start to the first token
  bool cancelled = false;     // the last generate() stopped for cancel() or on_piece
};

class Engine {
 public:
  Engine() = default;
  ~Engine();

  // Loads the CPU backends (Android: from the app's native library folder). Once per process.
  static void init_backends(const std::string& lib_dir);

  bool load_model(const std::string& path, int n_threads, bool repack);
  // KV types: "q4_0", "q8_0" or "f16".
  bool new_context(int n_ctx, const std::string& type_k, const std::string& type_v);
  bool load_image_reader(const std::string& mmproj_path, int image_tokens);
  void free_image_reader();
  int image_tokens() const { return image_tokens_; }

  // Appends formatted chat text (special tokens such as <|im_start|> are parsed).
  bool eval_text(const std::string& text);
  // Same, with images: the text holds one media marker per image (marker()).
  // Each image is RGB, 3 bytes per pixel, width*height*3 bytes.
  bool eval_with_images(const std::string& text, const std::vector<int>& widths,
                        const std::vector<int>& heights, const std::vector<const uint8_t*>& rgbs);
  static const char* marker();

  // Writes until an end-of-turn token, max_tokens, or cancel(). on_piece gets UTF-8
  // text as it is written; returning false stops. The end token is not added to the
  // cache: the caller appends the turn's closing text.
  bool generate(const Sampling& s, int max_tokens, const std::function<bool(const std::string&)>& on_piece);

  // Stopping. cancel() (any thread) asks the current and later reads and writes to stop;
  // it stays asked until reset_cancel(), so a Stop pressed between two calls isn't lost.
  // While not cancellable (the app saving a turn), a cancel() is kept but ignored.
  void cancel() { cancel_ = true; }
  void reset_cancel() { cancel_ = false; }
  void set_cancellable(bool on) { cancellable_ = on; }
  bool stopping() const { return cancel_ && cancellable_; }
  // Records an error for the caller (the JNI bridge rejects bad input this way).
  bool reject(const std::string& msg) { return fail(msg); }

  // Model memory of the conversation.
  bool save_state(const std::string& path);
  bool load_state(const std::string& path);
  // Recreates the context at a bigger size and carries the conversation over.
  bool grow_context(int new_n_ctx);
  void clear();  // forget the conversation

  int n_past() const { return n_past_; }
  // Cache cells in use. Not the same as n_past: a Qwen-VL picture fills 512 cells but
  // advances the position by only its grid size (M-RoPE). After load_state the caller
  // sets it from its own record.
  int n_tokens() const { return n_tokens_; }
  void set_n_tokens(int n) { n_tokens_ = n; }
  int n_ctx() const;
  const Stats& stats() const { return stats_; }
  const std::string& error() const { return error_; }
  int count_tokens(const std::string& text) const;

 private:
  bool decode_tokens(const std::vector<int32_t>& tokens, bool logits_last);
  bool fail(const std::string& msg);
  static bool abort_cb(void* data);

  llama_model* model_ = nullptr;
  llama_context* ctx_ = nullptr;
  mtmd_context* mtmd_ = nullptr;
  int n_threads_ = 4;
  int image_tokens_ = 0;
  int n_past_ = 0;
  int n_tokens_ = 0;
  std::string type_k_ = "q4_0", type_v_ = "q4_0";
  // The context holds logits for its last token (after a read or a written token).
  bool has_logits_ = false;
  // The last token's logits carried across grow_context(): a new context has none, and the
  // app grows the context in the middle of an answer. The next generate() samples from them.
  std::vector<float> carried_logits_;
  std::atomic<bool> cancel_{false};
  std::atomic<bool> cancellable_{true};
  Stats stats_;
  std::string error_;
};

}  // namespace bonsai
