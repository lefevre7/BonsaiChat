package io.github.lefevre7.bonsaichat.engine

import android.content.ContentValues
import android.content.Context
import io.github.lefevre7.bonsaichat.data.AppSettings
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.Chat
import io.github.lefevre7.bonsaichat.data.Db
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.Message
import io.github.lefevre7.bonsaichat.data.ModelInfo
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.data.SettingsStore
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.util.BigCores
import io.github.lefevre7.bonsaichat.util.Media
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import io.github.lefevre7.bonsaichat.util.TextFile
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/** The answer being written, for the chat screen. */
data class LiveAnswer(val chatId: Long, val thinking: String, val answer: String, val tokens: Int, val tokS: Double)

sealed class EngineEvent {
  data class ContextFull(val chatId: Long, val nCtx: Int) : EngineEvent()
  data class Problem(val chatId: Long, val message: String) : EngineEvent()
  data class Note(val message: String) : EngineEvent()
}

/** Memory estimates, in MB (calibrated on the Galaxy S21 FE and the Mac, 2026-12-29). */
object MemoryPlan {
  val sizes = listOf(8192, 32768, 100_000)

  private fun bytesPerNumber(t: String) = when (t) { "f16" -> 2.0; "q8_0" -> 34.0 / 32; else -> 18.0 / 32 }

  fun kvMb(m: ModelInfo, kvK: String, kvV: String, nCtx: Int): Double =
    m.kvNumbersPerToken / 2.0 * (bytesPerNumber(kvK) + bytesPerNumber(kvV)) * nCtx / 1e6

  /** Weights (×1.25 when rearranged for speed), cache, fixed state, working memory, image reader. */
  fun estimateMb(m: ModelInfo, faster: Boolean, kvK: String, kvV: String, nCtx: Int, reader: Boolean): Double =
    m.model.bytes / 1e6 * (if (faster) 1.25 else 1.0) + kvMb(m, kvK, kvV, nCtx) + m.fixedMb +
      30 + nCtx / 1000.0 * 0.4 + (if (reader) m.reader.bytes / 1e6 + 150 else 0.0) + 120
}

/**
 * Runs chat turns on one background thread, one at a time (others wait in line).
 *
 * A turn: load the chat's model and memory if needed -> append the user turn -> save a snapshot
 * -> append the answering prefix -> write -> restore the snapshot -> append the answer as history
 * -> save the chat's memory. When a turn won't fit, the context grows 8K -> 32K -> 100K if the
 * phone has the memory (answer 12); otherwise the screen offers a new chat with a summary (27A).
 */
class EngineManager(
  private val app: Context,
  private val db: Db,
  private val models: ModelStore,
  private val settings: SettingsStore,
  private val onBusy: (Boolean, String) -> Unit,
  // Tests pass a fake engine, a same-thread executor and fixed memory numbers.
  private val newEngine: () -> Llm = { NativeEngine.open(app.applicationInfo.nativeLibraryDir) },
  private val worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "bonsai-engine") },
  private val availableMb: () -> Long = { MemoryInfo.availableMb(app) },
  private val appMemoryMb: () -> Long = { MemoryInfo.appPssMb() },
  private val threads: Int = BigCores.count,
) {
  private var engine: Llm? = null
  private var loadedModel = ""
  private var loadedFaster = false
  private var loadedChat = -1L
  @Volatile private var queued = 0

  private val _status = MutableStateFlow("")
  val status: StateFlow<String> = _status
  private val _live = MutableStateFlow<LiveAnswer?>(null)
  val live: StateFlow<LiveAnswer?> = _live
  private val _busyChat = MutableStateFlow(-1L)
  val busyChat: StateFlow<Long> = _busyChat
  private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 8)
  val events: SharedFlow<EngineEvent> = _events
  private val _speedNote = MutableStateFlow("")
  /** Which speed mode the loaded model uses, and why (owner's answer 32A). */
  val speedNote: StateFlow<String> = _speedNote

  fun stop() {
    engine?.cancel()
  }

  private fun submit(title: String, chatId: Long, block: () -> Unit) {
    queued++
    onBusy(true, title)
    worker.execute {
      _busyChat.value = chatId
      try {
        block()
      } catch (t: Throwable) {
        loadedChat = -1L  // the engine's memory may hold half a turn: the next turn reloads the saved one
        val msg = t.message ?: t.toString()
        if (chatId > 0) runCatching { db.addMessage(Message(0, chatId, "note", "Problem: $msg")) }
        _events.tryEmit(EngineEvent.Problem(chatId, msg))
      } finally {
        _status.value = ""
        _live.value = null
        _busyChat.value = -1L
        queued--
        if (queued == 0) onBusy(false, "")
      }
    }
  }

  // ------------------------------------------------------------------ loading

  private fun decideFaster(m: ModelInfo, chat: Chat, s: AppSettings): Boolean {
    val avail = availableMb() + currentEngineMb()
    return when (s.speedMode) {
      SpeedMode.FASTER -> true.also { _speedNote.value = "Faster (your setting)" }
      SpeedMode.LESS_MEMORY -> false.also { _speedNote.value = "Less memory (your setting)" }
      SpeedMode.AUTO -> {
        val need = MemoryPlan.estimateMb(m, true, chat.kvK, chat.kvV, chat.nCtx, false)
        val fits = need <= avail * 0.9
        _speedNote.value = if (fits) "Faster (auto: needs about ${need.toLong()} MB, ${avail} MB available)"
                           else "Less memory (auto: Faster needs about ${need.toLong()} MB, only ${avail} MB available)"
        fits
      }
    }
  }

  private fun currentEngineMb(): Long {
    val m = Catalog.byId(loadedModel) ?: return 0
    val e = engine ?: return 0
    return MemoryPlan.estimateMb(m, loadedFaster, "q4_0", "q4_0", e.nCtx.coerceAtLeast(8192), e.imageTokens > 0).toLong()
  }

  /**
   * Makes sure the engine holds this chat's model, context and memory. [newMessage] is the user
   * message the current turn is about to read; a re-read of the chat leaves it out.
   */
  private fun ensureChat(chat: Chat, s: AppSettings, newMessage: Long = -1L): Llm {
    val m = Catalog.byId(chat.modelId) ?: error("unknown model ${chat.modelId}")
    if (!models.hasModel(m)) error("${m.title} isn't downloaded")
    val faster = decideFaster(m, chat, s)
    var e = engine
    if (e == null || loadedModel != m.id || loadedFaster != faster) {
      _status.value = "Loading ${m.title}…"
      e?.close()
      engine = null
      loadedChat = -1L
      e = newEngine()
      if (!e.loadModel(models.file(m.model).path, threads, faster)) {
        val err = e.error
        e.close()
        error("couldn't load ${m.title}: $err")
      }
      engine = e
      loadedModel = m.id
      loadedFaster = faster
    }
    if (loadedChat != chat.id || e.nCtx != chat.nCtx) {
      _status.value = "Opening the chat…"
      if (!e.newContext(chat.nCtx, chat.kvK, chat.kvV)) error("couldn't make a ${chat.nCtx / 1024}K context: ${e.error}")
      loadedChat = chat.id
      val state = db.stateFile(chat.id)
      val restored = state.exists() && e.loadState(state.path)
      if (restored && chat.nPast > 0) e.nTokens = chat.nPast  // cells in use, recorded after each turn
      if (!restored && db.messages(chat.id).any { it.role == "user" && it.id != newMessage }) reread(e, chat, s, newMessage)
    }
    return e
  }

  /** Re-reads a chat whose memory file is missing (deleted to save space, or another model setting). */
  private fun reread(e: Llm, chat: Chat, s: AppSettings, skip: Long) {
    val msgs = db.messages(chat.id).filter { (it.role == "user" || it.role == "assistant") && it.id != skip }
    var first = true
    for ((i, m) in msgs.withIndex()) {
      _status.value = "Re-reading the chat (${i + 1}/${msgs.size})…"
      if (m.role == "user") {
        val images = if (s.imageReader) m.images.mapNotNull { Media.rgb(File(it)) } else emptyList()
        val turn = ChatFormat.userTurn(chat.system, first, userContent(m.text, m.files, images.size))
        val ok = if (images.isNotEmpty()) {
          ensureReader(e, chat, s.imageTokens)
          e.evalWithImages(turn, images)
        } else e.evalText(turn)
        if (!ok) error("couldn't re-read the chat: ${e.error}")
        first = false
      } else {
        if (!e.evalText(ChatFormat.historyTurn(m.text))) error("couldn't re-read the chat: ${e.error}")
      }
    }
    e.saveState(db.stateFile(chat.id).path)
  }

  private fun ensureReader(e: Llm, chat: Chat, tokens: Int) {
    if (e.imageTokens == tokens) return
    val m = Catalog.byId(chat.modelId)!!
    if (!models.has(m.reader)) error("${m.title}'s image reader isn't downloaded (Models screen)")
    _status.value = "Loading the image reader…"
    if (!e.loadImageReader(models.file(m.reader).path, tokens)) error("couldn't load the image reader: ${e.error}")
  }

  private fun userContent(text: String, files: List<TextFile>, images: Int): String = buildString {
    for (f in files) append("File: ${f.name}\n```\n").append(ChatFormat.clean(f.text)).append("\n```\n\n")
    repeat(images) { append(ChatFormat.MEDIA_MARKER) }
    if (images > 0) append("\n")
    append(ChatFormat.clean(text))
  }

  /** Grows the chat's context to the next size if the phone has room (owner's answer 12). */
  private fun grow(e: Llm, chat: Chat, needTokens: Int): Chat? {
    val m = Catalog.byId(chat.modelId)!!
    val next = MemoryPlan.sizes.firstOrNull { it > chat.nCtx && it >= e.nTokens + needTokens } ?: return null
    val extra = MemoryPlan.kvMb(m, chat.kvK, chat.kvV, next) - MemoryPlan.kvMb(m, chat.kvK, chat.kvV, chat.nCtx) +
      (next - chat.nCtx) / 1000.0 * 0.4
    val avail = availableMb()
    if (extra > avail * 0.8) {
      _events.tryEmit(EngineEvent.Note("Not enough free memory to grow to ${next / 1024}K (needs about ${extra.toLong()} MB more, $avail MB available)."))
      return null
    }
    _status.value = "Growing the context to ${next / 1024}K…"
    if (!e.growContext(next)) error("couldn't grow the context: ${e.error}")
    db.updateChat(chat.id, ContentValues().apply { put("n_ctx", next) })
    _events.tryEmit(EngineEvent.Note("This chat now holds up to ${if (next >= 100_000) "100K" else "${next / 1024}K"} tokens."))
    return chat.copy(nCtx = next)
  }

  // --------------------------------------------------------------------- turns

  fun send(chatId: Long, text: String, imageFiles: List<File>, files: List<TextFile>, fineDetail: Boolean) =
    submit("Writing an answer", chatId) { turn(chatId, text, imageFiles, files, fineDetail) }

  private fun turn(chatId: Long, text: String, imageFiles: List<File>, files: List<TextFile>, fineDetail: Boolean) {
    var chat = db.chat(chatId) ?: return
    val s = settings.state.value
    val first = db.messages(chatId).none { it.role == "user" }
    val messageId = db.addMessage(Message(0, chatId, "user", text, images = imageFiles.map { it.path }, files = files))
    if (first && chat.title.isBlank()) {
      db.updateChat(chatId, ContentValues().apply { put("title", text.ifBlank { files.firstOrNull()?.name ?: "Picture" }.take(60)) })
    }
    val e = ensureChat(chat, s, messageId)
    val useImages = imageFiles.isNotEmpty() && s.imageReader
    val images = if (useImages) imageFiles.mapNotNull { Media.rgb(it) } else emptyList()
    val imageTokens = if (fineDetail) 1024 else s.imageTokens
    val content = userContent(text, files, images.size)
    val userTurn = ChatFormat.userTurn(chat.system, first, content)
    val think = chat.think
    val maxTokens = if (think) s.maxThinkingTokens else s.maxAnswerTokens

    // Room for the question and the start of the answer; the answer can grow the context later.
    val need = e.countTokens(userTurn) + images.size * imageTokens + 300
    if (e.nTokens + need > e.nCtx) {
      chat = grow(e, chat, need) ?: run {
        _events.tryEmit(EngineEvent.ContextFull(chatId, chat.nCtx))
        return
      }
    }
    if (useImages) ensureReader(e, chat, imageTokens)

    _status.value = if (useImages) "Reading ${images.size} picture(s) and your message…" else "Reading your message…"
    val okRead = if (useImages) e.evalWithImages(userTurn, images) else e.evalText(userTurn)
    val read = e.stats()
    if (!okRead) {
      // The memory may hold part of the turn: go back to the last saved state.
      val state = db.stateFile(chatId)
      if (state.exists() && e.loadState(state.path)) e.nTokens = db.chat(chatId)?.nPast ?: e.nTokens
      else {
        e.clear()
        loadedChat = -1L  // the next turn re-reads the chat from its messages
      }
      db.addMessage(Message(0, chatId, "note", if (read.cancelled || e.error == "stopped") "Stopped while reading." else "Couldn't read that: ${e.error}"))
      return
    }
    val snap = db.snapFile(chatId)
    val tokensAtSnap = e.nTokens
    e.saveState(snap.path)
    e.evalText(ChatFormat.answerPrefix(think))

    // Write, growing the context mid-answer if it fills up.
    val raw = StringBuilder()
    val sampler = if (think) s.thinking else s.plain
    var written = 0
    var genMs = 0.0
    var firstMs = -1.0
    var stopped = false
    val t0 = System.nanoTime()
    var lastShown = 0L
    var pieces = 0
    while (written < maxTokens && !stopped) {
      _status.value = "Writing…"
      val ok = e.generate(sampler, maxTokens - written, Random.nextInt()) { piece ->
        raw.append(piece)
        pieces++
        val now = System.nanoTime()
        if (now - lastShown > 80_000_000L) {  // at most ~12 screen updates a second
          lastShown = now
          val (th, ans) = ChatFormat.split(raw.toString(), think)
          val secs = (now - t0) / 1e9
          _live.value = LiveAnswer(chatId, th, ans, written + pieces, if (secs > 0) (written + pieces) / secs else 0.0)
        }
        true
      }
      val st = e.stats()
      written += st.genTokens
      genMs += st.genMs
      if (firstMs < 0) firstMs = st.firstTokenMs
      stopped = st.cancelled
      if (ok || stopped) break
      if (e.nTokens + 1 >= e.nCtx) {
        chat = grow(e, chat, 1024) ?: run {
          _events.tryEmit(EngineEvent.ContextFull(chatId, chat.nCtx))
          break
        }
      } else break
    }
    val (thinking, answer) = ChatFormat.split(raw.toString(), think)

    // History form: restore the snapshot, append the plain answer, save the chat's memory.
    _status.value = "Saving the chat…"
    e.loadState(snap.path)
    e.nTokens = tokensAtSnap
    e.evalText(ChatFormat.historyTurn(answer))
    e.saveState(db.stateFile(chatId).path)
    snap.delete()

    val stats = JSONObject()
      .put("read_tokens", read.promptTokens).put("read_tok_s", read.readTokS)
      .put("written_tokens", written).put("write_tok_s", if (genMs > 0) written * 1000.0 / genMs else 0.0)
      .put("first_token_s", (read.promptMs + firstMs.coerceAtLeast(0.0)) / 1000.0)
      .put("context_used", e.nTokens).put("context_size", e.nCtx)
      .put("model", chat.modelId).put("kv", KvChoice.of(chat.kvK, chat.kvV).label)
      .put("speed_mode", if (loadedFaster) "Faster" else "Less memory")
      .put("images", images.size).put("image_tokens", if (useImages) imageTokens else 0)
      .put("app_memory_mb", appMemoryMb())
      .put("stopped", stopped).put("hit_limit", written >= maxTokens)
    db.addMessage(Message(0, chatId, "assistant", answer.ifBlank { if (stopped) "(stopped)" else "" }, thinking, stats = stats))
    db.updateChat(chatId, ContentValues().apply { put("n_past", e.nTokens) })  // cells in use
    if ((app as? io.github.lefevre7.bonsaichat.BonsaiApp)?.visible == false) {
      io.github.lefevre7.bonsaichat.ChatService.answerReady(app, db.chat(chatId)?.title ?: "")
    }
  }

  /** A new chat that starts with the model's summary of this one (owner's answer 27A). */
  fun summarizeToNewChat(chatId: Long, onCreated: (Long) -> Unit) = submit("Summarizing the chat", chatId) {
    val chat = db.chat(chatId) ?: return@submit
    val s = settings.state.value
    val msgs = db.messages(chatId).filter { it.role != "note" }
    // The last part of the chat that fits in about 6,000 tokens (~4 characters per token).
    val sb = StringBuilder()
    for (m in msgs.asReversed()) {
      val line = (if (m.role == "user") "User: " else "Assistant: ") + m.text + "\n\n"
      if (sb.length + line.length > 24_000) break
      sb.insert(0, line)
    }
    val tmp = chat.copy(id = -2L, nCtx = 8192, system = ChatFormat.DEFAULT_SYSTEM)
    val e = ensureChat(tmp.copy(id = -2L), s)
    e.clear()
    _status.value = "Summarizing the chat…"
    val prompt = "Here is the end of a conversation between a user and an assistant:\n\n" + ChatFormat.clean(sb.toString()) +
      "\nSummarize this conversation in under 250 words. Keep names, numbers, decisions and open questions."
    e.evalText(ChatFormat.userTurn(ChatFormat.DEFAULT_SYSTEM, true, prompt) + ChatFormat.answerPrefix(false))
    val out = StringBuilder()
    e.generate(s.plain, 600, Random.nextInt()) { out.append(it); true }
    loadedChat = -1L
    val summary = ChatFormat.split(out.toString(), false).second
    val system = (chat.system.ifBlank { ChatFormat.DEFAULT_SYSTEM }) +
      "\n\nSummary of the user's earlier conversation with you:\n" + summary
    val newId = db.newChat(chat.modelId, KvChoice.of(chat.kvK, chat.kvV), system)
    db.updateChat(newId, ContentValues().apply { put("title", "Continued: " + chat.title.take(48)) })
    db.addMessage(Message(0, newId, "note", "Started from a summary of \"${chat.title}\":\n\n$summary"))
    onCreated(newId)
  }

  /** Frees the model (when the app has been in the background a while, or a model is deleted). */
  fun release() = worker.execute {
    engine?.close()
    engine = null
    loadedModel = ""
    loadedChat = -1L
  }

  fun forgetChat(chatId: Long) = worker.execute { if (loadedChat == chatId) loadedChat = -1L }
}
