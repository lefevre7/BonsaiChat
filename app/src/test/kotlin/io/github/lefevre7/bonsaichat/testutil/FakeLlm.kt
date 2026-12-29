package io.github.lefevre7.bonsaichat.testutil

import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.engine.EngineStats
import io.github.lefevre7.bonsaichat.engine.Llm
import io.github.lefevre7.bonsaichat.engine.RgbImage
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import java.io.File

/**
 * A stand-in for the llama.cpp engine (native/engine.cpp) with the same rules:
 *  - it keeps everything it has read as text: [memory] is what the model would "see";
 *  - a token is about 4 characters; a picture fills [imageTokens] cache cells;
 *  - generate() writes [reply] a word at a time (one token each), stops when the context is
 *    full (returns false, "the context is full"), and goes on from there after growContext();
 *  - a stop (cancel, or [stopAfter]) returns true with stats().cancelled, as the engine does;
 *  - saveState/loadState write and read the memory to a file.
 * [calls] lists what was asked of it, in order.
 */
open class FakeLlm(var reply: String = "The answer is 1000.") : Llm {
  var loadOk = true
  var contextOk = true
  var readOk = true
  /** The error a failed read reports ("stopped" when the user pressed Stop while it read). */
  var readError = "read failed"
  var readerOk = true
  var growOk = true
  /** Acts as if Stop was pressed once this many tokens of the reply are written (-1: never). */
  var stopAfter = -1

  val memory = StringBuilder()
  val calls = mutableListOf<String>()
  var loadedPath = ""
  var loadedThreads = 0
  var loadedRepack = false
  var lastSampler: SamplerSettings? = null
  var lastMaxTokens = 0
  var closed = false

  private var replyPos = 0
  private var stopRequested = false
  private var last = EngineStats(0, 0.0, 0, 0.0, 0.0, hitLimit = false, cancelled = false)

  override var nCtx = 0
    protected set
  override var imageTokens = 0
    protected set
  override var nTokens = 0
  override val nPast: Int get() = nTokens
  override var error = ""
    protected set

  override fun countTokens(text: String) = (text.length + 3) / 4

  override fun loadModel(path: String, threads: Int, repack: Boolean): Boolean {
    calls += "load"
    loadedPath = path
    loadedThreads = threads
    loadedRepack = repack
    if (!loadOk) error = "could not load the model file"
    return loadOk
  }

  override fun newContext(nCtx: Int, kvK: String, kvV: String): Boolean {
    calls += "context $nCtx $kvK/$kvV"
    if (!contextOk) {
      error = "could not create a $nCtx-token context (out of memory?)"
      return false
    }
    this.nCtx = nCtx
    memory.clear()
    nTokens = 0
    return true
  }

  override fun loadImageReader(path: String, tokens: Int): Boolean {
    calls += "reader $tokens"
    if (!readerOk) {
      error = "could not load the image reader"
      return false
    }
    imageTokens = tokens
    return true
  }

  override fun freeImageReader() {
    imageTokens = 0
  }

  override fun evalText(text: String): Boolean {
    calls += "read"
    return read(text, countTokens(text))
  }

  override fun evalWithImages(text: String, images: List<RgbImage>): Boolean {
    calls += "read ${images.size} picture(s)"
    if (imageTokens == 0) {
      error = "the image reader is not loaded"
      return false
    }
    val markers = text.windowed(ChatFormat.MEDIA_MARKER.length).count { it == ChatFormat.MEDIA_MARKER }
    if (markers != images.size) {
      error = "image count doesn't match the markers"
      return false
    }
    val words = text.replace(ChatFormat.MEDIA_MARKER, "")
    return read(text, countTokens(words) + images.size * imageTokens)
  }

  private fun read(text: String, cells: Int): Boolean {
    replyPos = 0  // a new read: the next answer starts from the beginning
    stopRequested = false
    if (!readOk) {
      error = readError
      return false
    }
    if (nTokens + cells > nCtx) {
      error = "the context is full"
      return false
    }
    memory.append(text)
    nTokens += cells
    last = last.copy(promptTokens = cells, promptMs = cells * 10.0)  // 100 tokens/s
    return true
  }

  override fun generate(s: SamplerSettings, maxTokens: Int, seed: Int, onText: (String) -> Boolean): Boolean {
    calls += "generate"
    lastSampler = s
    lastMaxTokens = maxTokens
    stopRequested = false  // the engine forgets a stop pressed before it started writing
    val pieces = Regex("\\S+\\s*").findAll(reply).map { it.value }.toList()
    var n = 0
    var ok = true
    var cancelled = false
    var hitLimit = false
    while (n < maxTokens && replyPos < pieces.size) {
      if (stopRequested || (stopAfter >= 0 && replyPos >= stopAfter)) {
        cancelled = true
        break
      }
      if (nTokens + 1 > nCtx) {
        error = "the context is full"
        ok = false
        break
      }
      val piece = pieces[replyPos++]
      if (!onText(piece)) cancelled = true
      memory.append(piece)
      nTokens++
      n++
      if (cancelled) break
      if (n == maxTokens) hitLimit = true
    }
    last = last.copy(genTokens = n, genMs = n * 40.0, firstTokenMs = 40.0, hitLimit = hitLimit, cancelled = cancelled)
    return ok
  }

  override fun cancel() {
    calls += "cancel"
    stopRequested = true
  }

  override fun saveState(path: String): Boolean {
    calls += "save ${File(path).name}"
    File(path).writeText("$nTokens\n$memory")
    return true
  }

  override fun loadState(path: String): Boolean {
    calls += "restore ${File(path).name}"
    val f = File(path)
    if (!f.exists()) {
      error = "could not load the chat memory"
      nTokens = 0
      memory.clear()
      return false
    }
    val text = f.readText()
    val cut = text.indexOf('\n')
    nTokens = text.substring(0, cut).toInt()
    memory.setLength(0)
    memory.append(text.substring(cut + 1))
    return true
  }

  override fun growContext(nCtx: Int): Boolean {
    calls += "grow $nCtx"
    if (!growOk) {
      error = "could not create a $nCtx-token context (out of memory?)"
      return false
    }
    this.nCtx = nCtx
    return true
  }

  override fun clear() {
    calls += "clear"
    memory.clear()
    nTokens = 0
  }

  override fun stats() = last

  override fun close() {
    closed = true
  }

  /** How many times the model's memory holds [text]. */
  fun timesRead(text: String): Int = memory.windowed(text.length).count { it == text }
}
