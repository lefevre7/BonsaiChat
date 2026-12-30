#include "engine.h"

#include <chrono>
#include <cstring>

#include "ggml-backend.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"

namespace bonsai {
namespace {

constexpr int kBatch = 256;

ggml_type parse_type(const std::string& t) {
  if (t == "f16") return GGML_TYPE_F16;
  if (t == "q8_0") return GGML_TYPE_Q8_0;
  return GGML_TYPE_Q4_0;
}

double now_ms() {
  using namespace std::chrono;
  return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

// Length of the longest prefix of s that ends on a whole UTF-8 character.
size_t utf8_complete(const std::string& s) {
  size_t n = s.size();
  size_t i = n;
  int back = 0;
  while (i > 0 && back < 4) {
    unsigned char c = static_cast<unsigned char>(s[i - 1]);
    if ((c & 0xC0) != 0x80) {  // a lead byte or ASCII
      int need = (c < 0x80) ? 1 : ((c & 0xE0) == 0xC0) ? 2 : ((c & 0xF0) == 0xE0) ? 3 : ((c & 0xF8) == 0xF0) ? 4 : 1;
      return (n - (i - 1) >= static_cast<size_t>(need)) ? n : i - 1;
    }
    --i;
    ++back;
  }
  return n;
}

// Picks the next token from saved logits, the way llama_sampler_sample() does from a context's.
llama_token sample_from(llama_sampler* smpl, const std::vector<float>& logits) {
  std::vector<llama_token_data> cur(logits.size());
  for (size_t i = 0; i < logits.size(); ++i) cur[i] = llama_token_data{static_cast<llama_token>(i), logits[i], 0.0f};
  llama_token_data_array arr{cur.data(), cur.size(), -1, false};
  llama_sampler_apply(smpl, &arr);
  llama_token tok = arr.data[arr.selected].id;
  llama_sampler_accept(smpl, tok);
  return tok;
}

}  // namespace

Engine::~Engine() {
  free_image_reader();
  if (ctx_) llama_free(ctx_);
  if (model_) llama_model_free(model_);
}

void Engine::init_backends(const std::string& lib_dir) {
  static bool done = false;
  if (done) return;
  done = true;
  if (!lib_dir.empty()) ggml_backend_load_all_from_path(lib_dir.c_str());
  llama_backend_init();
}

const char* Engine::marker() { return mtmd_default_marker(); }

bool Engine::fail(const std::string& msg) {
  error_ = msg;
  return false;
}

bool Engine::abort_cb(void* data) { return static_cast<Engine*>(data)->stopping(); }

bool Engine::load_model(const std::string& path, int n_threads, bool repack) {
  auto mp = llama_model_default_params();
  mp.n_gpu_layers = 0;
  mp.use_extra_bufts = repack;  // "Faster": weights rearranged for the CPU at load
  mp.load_mtp = false;
  model_ = llama_model_load_from_file(path.c_str(), mp);
  if (!model_) return fail("could not load the model file");
  n_threads_ = n_threads > 0 ? n_threads : 4;
  return true;
}

bool Engine::new_context(int n_ctx, const std::string& type_k, const std::string& type_v) {
  if (!model_) return fail("no model loaded");
  if (ctx_) {
    llama_free(ctx_);
    ctx_ = nullptr;
  }
  auto cp = llama_context_default_params();
  cp.n_ctx = static_cast<uint32_t>(n_ctx);
  // 256-token batches: on the 2B the CPU working buffer is ~32 MiB instead of ~506 MiB
  // at 512, with the same reading speed (Mac CPU check, 2026-12-29).
  cp.n_batch = kBatch;
  cp.n_ubatch = kBatch;
  // Only the last token's logits are ever read. Without this, llama.cpp reserves logits
  // for a whole batch: 256 x 248,320 x 4 bytes, about 250 MB on the 2B.
  cp.n_outputs_max = 1;
  cp.n_seq_max = 1;
  cp.n_threads = n_threads_;
  cp.n_threads_batch = n_threads_;
  cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;  // needed for a quantized V cache
  cp.type_k = parse_type(type_k);
  cp.type_v = parse_type(type_v);
  cp.abort_callback = abort_cb;
  cp.abort_callback_data = this;
  cp.offload_kqv = false;
  cp.op_offload = false;
  ctx_ = llama_init_from_model(model_, cp);
  if (!ctx_) return fail("could not create a " + std::to_string(n_ctx) + "-token context (out of memory?)");
  type_k_ = type_k;
  type_v_ = type_v;
  n_past_ = 0;
  n_tokens_ = 0;
  has_logits_ = false;
  carried_logits_.clear();
  return true;
}

bool Engine::load_image_reader(const std::string& mmproj_path, int image_tokens) {
  if (!model_) return fail("no model loaded");
  free_image_reader();
  auto mp = mtmd_context_params_default();
  mp.use_gpu = false;
  mp.n_threads = n_threads_;
  mp.print_timings = false;
  mp.warmup = false;
  mp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
  mp.image_min_tokens = image_tokens;
  mp.image_max_tokens = image_tokens;
  mtmd_ = mtmd_init_from_file(mmproj_path.c_str(), model_, mp);
  if (!mtmd_) return fail("could not load the image reader");
  image_tokens_ = image_tokens;
  return true;
}

void Engine::free_image_reader() {
  if (mtmd_) mtmd_free(mtmd_);
  mtmd_ = nullptr;
  image_tokens_ = 0;
}

int Engine::n_ctx() const { return ctx_ ? static_cast<int>(llama_n_ctx(ctx_)) : 0; }

int Engine::count_tokens(const std::string& text) const {
  if (!model_) return 0;
  const llama_vocab* vocab = llama_model_get_vocab(model_);
  int n = -llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, false, true);
  return n > 0 ? n : 0;
}

bool Engine::decode_tokens(const std::vector<int32_t>& tokens, bool logits_last) {
  llama_batch_ext* b = llama_batch_ext_init(ctx_);
  if (!b) return fail("could not make a batch");
  has_logits_ = false;
  carried_logits_.clear();
  const int n_batch = kBatch;
  size_t i = 0;
  bool ok = true;
  while (i < tokens.size()) {
    llama_batch_ext_clear(b);
    int idx = -1;
    int added = 0;
    for (; i < tokens.size() && added < n_batch; ++i) {
      idx = llama_batch_ext_add_token(b, 0, tokens[i]);
      if (idx < 0) break;
      llama_pos pos = n_past_ + added;
      llama_batch_ext_set_pos(b, idx, &pos);
      ++added;
    }
    if (idx < 0) {
      ok = fail("batch error");
      break;
    }
    if (logits_last && i == tokens.size()) llama_batch_ext_set_output_logits(b, idx, true);
    int ret = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, b);
    if (ret != 0) {
      ok = fail(stopping() ? "stopped" : (ret == 1 ? "the context is full" : "decode failed (" + std::to_string(ret) + ")"));
      break;
    }
    n_past_ += added;
    n_tokens_ += added;
  }
  llama_batch_ext_free(b);
  if (ok && logits_last) has_logits_ = true;
  return ok;
}

bool Engine::eval_text(const std::string& text) {
  if (!ctx_) return fail("no context");
  const llama_vocab* vocab = llama_model_get_vocab(model_);
  int n = -llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), nullptr, 0, false, true);
  std::vector<int32_t> tokens(n > 0 ? n : 0);
  if (n > 0) llama_tokenize(vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(), n, false, true);
  if (n_tokens_ + static_cast<int>(tokens.size()) > n_ctx()) return fail("the context is full");
  double t0 = now_ms();
  bool ok = tokens.empty() || decode_tokens(tokens, true);
  stats_.prompt_tokens = static_cast<int>(tokens.size());
  stats_.prompt_ms = now_ms() - t0;
  return ok;
}

bool Engine::eval_with_images(const std::string& text, const std::vector<int>& widths,
                              const std::vector<int>& heights, const std::vector<const uint8_t*>& rgbs) {
  if (!ctx_) return fail("no context");
  if (!mtmd_) return fail("the image reader is not loaded");
  std::vector<mtmd_bitmap*> bitmaps;
  for (size_t i = 0; i < rgbs.size(); ++i) {
    bitmaps.push_back(mtmd_bitmap_init(static_cast<uint32_t>(widths[i]), static_cast<uint32_t>(heights[i]), rgbs[i]));
  }
  mtmd_input_text input{text.c_str(), text.size(), false, true};
  mtmd_input_chunks* chunks = mtmd_input_chunks_init();
  double t0 = now_ms();
  int r = mtmd_tokenize(mtmd_, chunks, &input, const_cast<const mtmd_bitmap**>(bitmaps.data()), bitmaps.size());
  bool ok = true;
  if (r != 0) {
    ok = fail(r == 1 ? "image count doesn't match the markers" : "could not prepare an image");
  } else {
    size_t n_tokens = mtmd_helper_get_n_tokens(chunks);
    if (n_tokens_ + static_cast<int>(n_tokens) > n_ctx()) {
      ok = fail("the context is full");
    } else {
      llama_pos new_n_past = n_past_;
      carried_logits_.clear();
      r = mtmd_helper_eval_chunks(mtmd_, ctx_, chunks, n_past_, 0, kBatch, true, &new_n_past);
      has_logits_ = r == 0;
      if (r != 0) ok = fail(stopping() ? "stopped" : "could not read the images");
      n_past_ = static_cast<int>(new_n_past);
      if (r == 0) n_tokens_ += static_cast<int>(n_tokens);
      stats_.prompt_tokens = static_cast<int>(n_tokens);
    }
  }
  stats_.prompt_ms = now_ms() - t0;
  mtmd_input_chunks_free(chunks);
  for (auto* b : bitmaps) mtmd_bitmap_free(b);
  return ok;
}

bool Engine::generate(const Sampling& s, int max_tokens, const std::function<bool(const std::string&)>& on_piece) {
  if (!ctx_) return fail("no context");
  // llama.cpp aborts the app when asked to sample with no logits; say so instead.
  if (!has_logits_ && carried_logits_.empty()) return fail("nothing to write from: read something first");
  stats_.gen_tokens = 0;
  stats_.gen_ms = 0;
  stats_.first_token_ms = 0;
  stats_.cancelled = false;
  const llama_vocab* vocab = llama_model_get_vocab(model_);

  // top-k first, then the penalties over those candidates: same choices as PrismML's
  // sampler, without scanning the whole 248K vocabulary for every token.
  llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
  llama_sampler_chain_add(smpl, llama_sampler_init_top_k(s.top_k));
  llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), s.penalty_last_n,
                                                             s.repetition_penalty, 0.0f, s.presence_penalty));
  llama_sampler_chain_add(smpl, llama_sampler_init_top_p(s.top_p, 1));
  llama_sampler_chain_add(smpl, llama_sampler_init_min_p(s.min_p, 1));
  llama_sampler_chain_add(smpl, llama_sampler_init_temp(s.temperature));
  llama_sampler_chain_add(smpl, llama_sampler_init_dist(s.seed));

  std::string pending;
  bool ok = true;
  double t0 = now_ms();
  for (int i = 0; i < max_tokens; ++i) {
    if (stopping()) {
      stats_.cancelled = true;
      break;
    }
    if (n_tokens_ + 1 > n_ctx()) {
      ok = fail("the context is full");
      break;
    }
    llama_token tok;
    if (!carried_logits_.empty()) {  // the first token after grow_context()
      tok = sample_from(smpl, carried_logits_);
      carried_logits_.clear();
    } else {
      tok = llama_sampler_sample(smpl, ctx_, -1);
    }
    if (i == 0) stats_.first_token_ms = now_ms() - t0;
    if (llama_vocab_is_eog(vocab, tok)) break;
    char buf[256];
    int n = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, true);
    if (n > 0) {
      pending.append(buf, static_cast<size_t>(n));
    } else if (n < 0) {  // a piece longer than buf: -n is the size it needs
      std::string big(static_cast<size_t>(-n), '\0');
      int m = llama_token_to_piece(vocab, tok, &big[0], -n, 0, true);
      if (m > 0) pending.append(big.data(), static_cast<size_t>(m));
    }
    size_t whole = utf8_complete(pending);
    if (whole > 0) {
      if (!on_piece(pending.substr(0, whole))) stats_.cancelled = true;
      pending.erase(0, whole);
    }
    if (!decode_tokens({tok}, true)) {
      if (stopping()) stats_.cancelled = true; else ok = false;
      break;
    }
    ++stats_.gen_tokens;
    if (stats_.cancelled) break;
  }
  if (!pending.empty()) on_piece(pending);
  stats_.gen_ms = now_ms() - t0;
  llama_sampler_free(smpl);
  return ok;
}

bool Engine::save_state(const std::string& path) {
  if (!ctx_) return fail("no context");
  size_t n = llama_state_seq_save_file(ctx_, path.c_str(), 0, nullptr, 0);
  return n > 0 ? true : fail("could not save the chat memory");
}

bool Engine::load_state(const std::string& path) {
  if (!ctx_) return fail("no context");
  llama_memory_clear(llama_get_memory(ctx_), true);
  has_logits_ = false;
  carried_logits_.clear();
  llama_token dummy[1];
  size_t count = 0;
  size_t n = llama_state_seq_load_file(ctx_, path.c_str(), 0, dummy, 1, &count);
  if (n == 0) {
    n_past_ = 0;
    n_tokens_ = 0;
    return fail("could not load the chat memory");
  }
  n_past_ = static_cast<int>(llama_memory_seq_pos_max(llama_get_memory(ctx_), 0)) + 1;
  n_tokens_ = n_past_;  // exact for text-only chats; the app sets the real count after loading
  return true;
}

bool Engine::grow_context(int new_n_ctx) {
  if (!ctx_) return fail("no context");
  size_t size = llama_state_seq_get_size(ctx_, 0);
  std::vector<uint8_t> buf(size);
  if (llama_state_seq_get_data(ctx_, buf.data(), size, 0) == 0) return fail("could not copy the chat memory");
  // The saved state has no logits (this llama.cpp keeps none in any state), but generate()
  // needs the last token's when the app grows the context in the middle of an answer:
  // without them llama.cpp aborts ("invalid logits id -1"). Keep a copy for it.
  std::vector<float> logits;
  if (has_logits_) {
    const float* lg = llama_get_logits_ith(ctx_, -1);
    if (lg) logits.assign(lg, lg + llama_vocab_n_tokens(llama_model_get_vocab(model_)));
  } else {
    logits = std::move(carried_logits_);  // grown twice before writing again
  }
  int keep = n_past_;
  int keep_tokens = n_tokens_;
  if (!new_context(new_n_ctx, type_k_, type_v_)) return false;
  if (llama_state_seq_set_data(ctx_, buf.data(), size, 0) == 0) return fail("could not restore the chat memory");
  carried_logits_ = std::move(logits);
  n_past_ = keep;
  n_tokens_ = keep_tokens;
  return true;
}

void Engine::clear() {
  if (ctx_) llama_memory_clear(llama_get_memory(ctx_), true);
  has_logits_ = false;
  carried_logits_.clear();
  n_past_ = 0;
  n_tokens_ = 0;
}

}  // namespace bonsai
