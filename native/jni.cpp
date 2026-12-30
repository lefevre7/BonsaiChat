// JNI bridge for io.github.lefevre7.bonsaichat.engine.NativeEngine.
// Text crosses as UTF-8 byte arrays (JNI's own "modified UTF-8" mangles emoji).
#include <jni.h>

#include <string>
#include <vector>

#include "engine.h"
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
// llama.cpp's messages in logcat (tag bonsai-llama): information, warnings and errors.
// Its debug lines (hundreds per model load) and continuation pieces (the loading
// progress dots, one line each) are left out.
static void log_cb(enum ggml_log_level level, const char* text, void*) {
  if (level == GGML_LOG_LEVEL_DEBUG || level == GGML_LOG_LEVEL_CONT || text == nullptr) return;
  if (text[0] == '\0' || (text[0] == '\n' && text[1] == '\0')) return;
  int prio = level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : level == GGML_LOG_LEVEL_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
  __android_log_write(prio, "bonsai-llama", text);
}
#endif

using bonsai::Engine;

namespace {
Engine* E(jlong h) { return reinterpret_cast<Engine*>(h); }

std::string bytes_to_string(JNIEnv* env, jbyteArray a) {
  if (!a) return {};
  jsize n = env->GetArrayLength(a);
  std::string s(static_cast<size_t>(n), '\0');
  if (n > 0) env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte*>(&s[0]));
  return s;
}

jbyteArray string_to_bytes(JNIEnv* env, const std::string& s) {
  jbyteArray a = env->NewByteArray(static_cast<jsize>(s.size()));
  if (!s.empty()) env->SetByteArrayRegion(a, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte*>(s.data()));
  return a;
}

std::string jstr(JNIEnv* env, jstring s) {
  if (!s) return {};
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out(c);
  env->ReleaseStringUTFChars(s, c);
  return out;
}
}  // namespace

#define FN(name) Java_io_github_lefevre7_bonsaichat_engine_NativeEngine_##name

extern "C" {

JNIEXPORT void JNICALL FN(nInitBackends)(JNIEnv* env, jclass, jstring lib_dir) {
#ifdef __ANDROID__
  llama_log_set(log_cb, nullptr);
#endif
  Engine::init_backends(jstr(env, lib_dir));
}

JNIEXPORT jlong JNICALL FN(nCreate)(JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Engine()); }

JNIEXPORT void JNICALL FN(nDestroy)(JNIEnv*, jclass, jlong h) { delete E(h); }

JNIEXPORT jboolean JNICALL FN(nLoadModel)(JNIEnv* env, jclass, jlong h, jstring path, jint threads, jboolean repack) {
  return E(h)->load_model(jstr(env, path), threads, repack);
}

JNIEXPORT jboolean JNICALL FN(nNewContext)(JNIEnv* env, jclass, jlong h, jint n_ctx, jstring tk, jstring tv) {
  return E(h)->new_context(n_ctx, jstr(env, tk), jstr(env, tv));
}

JNIEXPORT jboolean JNICALL FN(nLoadImageReader)(JNIEnv* env, jclass, jlong h, jstring path, jint tokens) {
  return E(h)->load_image_reader(jstr(env, path), tokens);
}

JNIEXPORT void JNICALL FN(nFreeImageReader)(JNIEnv*, jclass, jlong h) { E(h)->free_image_reader(); }

JNIEXPORT jint JNICALL FN(nImageTokens)(JNIEnv*, jclass, jlong h) { return E(h)->image_tokens(); }

JNIEXPORT jboolean JNICALL FN(nEvalText)(JNIEnv* env, jclass, jlong h, jbyteArray text) {
  return E(h)->eval_text(bytes_to_string(env, text));
}

JNIEXPORT jboolean JNICALL FN(nEvalWithImages)(JNIEnv* env, jclass, jlong h, jbyteArray text, jintArray widths,
                                               jintArray heights, jobjectArray rgbs) {
  if (!widths || !heights || !rgbs) return E(h)->reject("no pictures given");
  jsize n = env->GetArrayLength(rgbs);
  if (env->GetArrayLength(widths) != n || env->GetArrayLength(heights) != n) return E(h)->reject("picture sizes don't match");
  std::vector<int> w(static_cast<size_t>(n)), hh(static_cast<size_t>(n));
  env->GetIntArrayRegion(widths, 0, n, w.data());
  env->GetIntArrayRegion(heights, 0, n, hh.data());
  std::vector<std::string> keep(static_cast<size_t>(n));
  std::vector<const uint8_t*> ptrs;
  for (jsize i = 0; i < n; ++i) {
    auto* a = static_cast<jbyteArray>(env->GetObjectArrayElement(rgbs, i));
    keep[static_cast<size_t>(i)] = bytes_to_string(env, a);
    if (a) env->DeleteLocalRef(a);
    // The engine reads width x height x 3 bytes from each picture: never more than it was given.
    long long need = static_cast<long long>(w[static_cast<size_t>(i)]) * hh[static_cast<size_t>(i)] * 3;
    if (w[static_cast<size_t>(i)] <= 0 || hh[static_cast<size_t>(i)] <= 0 ||
        need != static_cast<long long>(keep[static_cast<size_t>(i)].size())) {
      return E(h)->reject("a picture's bytes don't match its size");
    }
    ptrs.push_back(reinterpret_cast<const uint8_t*>(keep[static_cast<size_t>(i)].data()));
  }
  return E(h)->eval_with_images(bytes_to_string(env, text), w, hh, ptrs);
}

// sampling = [temperature, top_p, min_p, presence, repetition], ints = [top_k, last_n, seed, max_tokens]
JNIEXPORT jboolean JNICALL FN(nGenerate)(JNIEnv* env, jclass, jlong h, jfloatArray sampling, jintArray ints,
                                         jobject callback) {
  float f[5];
  jint i[4];
  env->GetFloatArrayRegion(sampling, 0, 5, f);
  env->GetIntArrayRegion(ints, 0, 4, i);
  bonsai::Sampling s;
  s.temperature = f[0];
  s.top_p = f[1];
  s.min_p = f[2];
  s.presence_penalty = f[3];
  s.repetition_penalty = f[4];
  s.top_k = i[0];
  s.penalty_last_n = i[1];
  s.seed = static_cast<uint32_t>(i[2]);
  jclass cls = env->GetObjectClass(callback);
  jmethodID on_piece = env->GetMethodID(cls, "onPiece", "([B)Z");
  return E(h)->generate(s, i[3], [&](const std::string& piece) {
    jbyteArray a = string_to_bytes(env, piece);
    jboolean go = env->CallBooleanMethod(callback, on_piece, a);
    env->DeleteLocalRef(a);
    if (env->ExceptionCheck()) {
      env->ExceptionClear();
      return false;
    }
    return go == JNI_TRUE;
  });
}

JNIEXPORT void JNICALL FN(nCancel)(JNIEnv*, jclass, jlong h) { E(h)->cancel(); }

JNIEXPORT void JNICALL FN(nResetCancel)(JNIEnv*, jclass, jlong h) { E(h)->reset_cancel(); }

JNIEXPORT void JNICALL FN(nSetCancellable)(JNIEnv*, jclass, jlong h, jboolean on) { E(h)->set_cancellable(on == JNI_TRUE); }

JNIEXPORT jboolean JNICALL FN(nSaveState)(JNIEnv* env, jclass, jlong h, jstring path) {
  return E(h)->save_state(jstr(env, path));
}

JNIEXPORT jboolean JNICALL FN(nLoadState)(JNIEnv* env, jclass, jlong h, jstring path) {
  return E(h)->load_state(jstr(env, path));
}

JNIEXPORT jboolean JNICALL FN(nGrowContext)(JNIEnv*, jclass, jlong h, jint n_ctx) { return E(h)->grow_context(n_ctx); }

JNIEXPORT void JNICALL FN(nClear)(JNIEnv*, jclass, jlong h) { E(h)->clear(); }

JNIEXPORT jint JNICALL FN(nNCtx)(JNIEnv*, jclass, jlong h) { return E(h)->n_ctx(); }

JNIEXPORT jint JNICALL FN(nNTokens)(JNIEnv*, jclass, jlong h) { return E(h)->n_tokens(); }

JNIEXPORT void JNICALL FN(nSetNTokens)(JNIEnv*, jclass, jlong h, jint n) { E(h)->set_n_tokens(n); }

JNIEXPORT jint JNICALL FN(nCountTokens)(JNIEnv* env, jclass, jlong h, jbyteArray text) {
  return E(h)->count_tokens(bytes_to_string(env, text));
}

// [prompt_tokens, prompt_ms, gen_tokens, gen_ms, first_token_ms, cancelled]
JNIEXPORT jdoubleArray JNICALL FN(nStats)(JNIEnv* env, jclass, jlong h) {
  const auto& s = E(h)->stats();
  jdouble v[6] = {static_cast<double>(s.prompt_tokens), s.prompt_ms, static_cast<double>(s.gen_tokens), s.gen_ms,
                  s.first_token_ms, s.cancelled ? 1.0 : 0.0};
  jdoubleArray a = env->NewDoubleArray(6);
  env->SetDoubleArrayRegion(a, 0, 6, v);
  return a;
}

JNIEXPORT jbyteArray JNICALL FN(nError)(JNIEnv* env, jclass, jlong h) { return string_to_bytes(env, E(h)->error()); }

JNIEXPORT jbyteArray JNICALL FN(nMarker)(JNIEnv* env, jclass) { return string_to_bytes(env, Engine::marker()); }

}  // extern "C"
