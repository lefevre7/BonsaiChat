package io.github.lefevre7.bonsaichat.engine

/**
 * What EngineManager needs from the engine. NativeEngine (llama.cpp over JNI) is the real one;
 * tests use a fake, so the app's logic runs on a plain JVM without native libraries.
 */
interface Llm : AutoCloseable {
  fun loadModel(path: String, threads: Int, repack: Boolean): Boolean
  fun newContext(nCtx: Int, kvK: String, kvV: String): Boolean
  fun loadImageReader(path: String, tokens: Int): Boolean
  fun freeImageReader()
  val imageTokens: Int
  fun evalText(text: String): Boolean
  fun evalWithImages(text: String, images: List<RgbImage>): Boolean
  fun generate(s: SamplerSettings, maxTokens: Int, seed: Int, onText: (String) -> Boolean): Boolean
  /** Asks reads and writes to stop (any thread). It stays asked until [resetCancel]. */
  fun cancel()
  /** Forgets a [cancel]: the manager calls it as each turn starts. */
  fun resetCancel()
  /** While false (the manager saving a turn), a [cancel] is kept but has no effect. */
  fun setCancellable(on: Boolean)
  fun saveState(path: String): Boolean
  fun loadState(path: String): Boolean
  fun growContext(nCtx: Int): Boolean
  fun clear()
  val nCtx: Int
  /** Cache cells in use (a picture fills 512 even though it moves the position less). */
  var nTokens: Int
  fun countTokens(text: String): Int
  val error: String
  fun stats(): EngineStats
}
