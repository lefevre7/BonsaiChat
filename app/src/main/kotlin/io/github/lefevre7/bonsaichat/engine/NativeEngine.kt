package io.github.lefevre7.bonsaichat.engine

/** Text written by the model, delivered as whole UTF-8 characters. Return false to stop. */
fun interface PieceCallback {
  fun onPiece(bytes: ByteArray): Boolean
}

/** An image as RGB bytes (3 per pixel). */
class RgbImage(val width: Int, val height: Int, val rgb: ByteArray)

data class EngineStats(
  val promptTokens: Int,
  val promptMs: Double,
  val genTokens: Int,
  val genMs: Double,
  val firstTokenMs: Double,
  val cancelled: Boolean,
) {
  val readTokS: Double get() = if (promptMs > 0) promptTokens * 1000.0 / promptMs else 0.0
  val writeTokS: Double get() = if (genMs > 0) genTokens * 1000.0 / genMs else 0.0
}

/**
 * The C++ engine (native/engine.cpp) over PrismML's llama.cpp. Not thread-safe:
 * EngineManager uses it from one thread only.
 */
class NativeEngine : Llm {
  @Volatile private var h: Long = nCreate()
  private val lock = Any()

  override fun loadModel(path: String, threads: Int, repack: Boolean) = nLoadModel(h, path, threads, repack)
  override fun newContext(nCtx: Int, kvK: String, kvV: String) = nNewContext(h, nCtx, kvK, kvV)
  override fun loadImageReader(path: String, tokens: Int) = nLoadImageReader(h, path, tokens)
  override fun freeImageReader() = nFreeImageReader(h)
  override val imageTokens: Int get() = nImageTokens(h)

  override fun evalText(text: String) = nEvalText(h, text.toByteArray(Charsets.UTF_8))

  override fun evalWithImages(text: String, images: List<RgbImage>) =
    nEvalWithImages(h, text.toByteArray(Charsets.UTF_8), images.map { it.width }.toIntArray(),
                    images.map { it.height }.toIntArray(), images.map { it.rgb }.toTypedArray())

  override fun generate(s: SamplerSettings, maxTokens: Int, seed: Int, onText: (String) -> Boolean): Boolean =
    nGenerate(h, floatArrayOf(s.temperature, s.topP, s.minP, s.presencePenalty, s.repetitionPenalty),
              intArrayOf(s.topK, s.penaltyLastN, seed, maxTokens),
              PieceCallback { bytes -> onText(String(bytes, Charsets.UTF_8)) })

  // cancel() comes from the screen or the notification while close() may run on the engine
  // thread: the lock keeps it from reaching a freed engine.
  override fun cancel() = synchronized(lock) { if (h != 0L) nCancel(h) }
  override fun resetCancel() = nResetCancel(h)
  override fun setCancellable(on: Boolean) = nSetCancellable(h, on)
  override fun saveState(path: String) = nSaveState(h, path)
  override fun loadState(path: String) = nLoadState(h, path)
  override fun growContext(nCtx: Int) = nGrowContext(h, nCtx)
  override fun clear() = nClear(h)
  override val nCtx: Int get() = nNCtx(h)
  /** Cache cells in use (a picture fills 512 even though it moves the position less). */
  override var nTokens: Int
    get() = nNTokens(h)
    set(v) = nSetNTokens(h, v)
  override fun countTokens(text: String) = nCountTokens(h, text.toByteArray(Charsets.UTF_8))
  override val error: String get() = String(nError(h), Charsets.UTF_8)

  override fun stats(): EngineStats {
    val v = nStats(h)
    return EngineStats(v[0].toInt(), v[1], v[2].toInt(), v[3], v[4], v[5] != 0.0)
  }

  override fun close() = synchronized(lock) {
    if (h != 0L) nDestroy(h)
    h = 0L
  }

  companion object {
    init {
      System.loadLibrary("bonsai_jni")
    }

    /** llama.cpp's media marker: one per image in a turn's text (ChatFormat.MEDIA_MARKER must match it). */
    val marker: String by lazy { String(nMarker(), Charsets.UTF_8) }

    private var backendsReady = false

    /** A new engine. The first call loads llama.cpp's CPU backends from the app's native library folder. */
    @Synchronized
    fun open(libDir: String): NativeEngine {
      if (!backendsReady) {
        nInitBackends(libDir)
        backendsReady = true
      }
      return NativeEngine()
    }

    @JvmStatic external fun nInitBackends(libDir: String)
    @JvmStatic external fun nCreate(): Long
    @JvmStatic external fun nDestroy(h: Long)
    @JvmStatic external fun nLoadModel(h: Long, path: String, threads: Int, repack: Boolean): Boolean
    @JvmStatic external fun nNewContext(h: Long, nCtx: Int, kvK: String, kvV: String): Boolean
    @JvmStatic external fun nLoadImageReader(h: Long, path: String, tokens: Int): Boolean
    @JvmStatic external fun nFreeImageReader(h: Long)
    @JvmStatic external fun nImageTokens(h: Long): Int
    @JvmStatic external fun nEvalText(h: Long, text: ByteArray): Boolean
    @JvmStatic external fun nEvalWithImages(h: Long, text: ByteArray, widths: IntArray, heights: IntArray, rgbs: Array<ByteArray>): Boolean
    @JvmStatic external fun nGenerate(h: Long, sampling: FloatArray, ints: IntArray, cb: PieceCallback): Boolean
    @JvmStatic external fun nCancel(h: Long)
    @JvmStatic external fun nResetCancel(h: Long)
    @JvmStatic external fun nSetCancellable(h: Long, on: Boolean)
    @JvmStatic external fun nSaveState(h: Long, path: String): Boolean
    @JvmStatic external fun nLoadState(h: Long, path: String): Boolean
    @JvmStatic external fun nGrowContext(h: Long, nCtx: Int): Boolean
    @JvmStatic external fun nClear(h: Long)
    @JvmStatic external fun nNCtx(h: Long): Int
    @JvmStatic external fun nNTokens(h: Long): Int
    @JvmStatic external fun nSetNTokens(h: Long, n: Int)
    @JvmStatic external fun nCountTokens(h: Long, text: ByteArray): Int
    @JvmStatic external fun nStats(h: Long): DoubleArray
    @JvmStatic external fun nError(h: Long): ByteArray
    @JvmStatic external fun nMarker(): ByteArray
  }
}
