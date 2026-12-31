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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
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

  /** 8K, 32K or 100K. */
  fun label(nCtx: Int) = if (nCtx >= 100_000) "100K" else "${nCtx / 1024}K"

  private fun bytesPerNumber(t: String) = when (t) { "f16" -> 2.0; "q8_0" -> 34.0 / 32; else -> 18.0 / 32 }

  fun kvMb(m: ModelInfo, kvK: String, kvV: String, nCtx: Int): Double =
    m.kvNumbersPerToken / 2.0 * (bytesPerNumber(kvK) + bytesPerNumber(kvV)) * nCtx / 1e6

  /** Weights (×1.25 when rearranged for speed), cache, fixed state, working memory, image reader. */
  fun estimateMb(m: ModelInfo, faster: Boolean, kvK: String, kvV: String, nCtx: Int, reader: Boolean): Double =
    m.model.bytes / 1e6 * (if (faster) 1.25 else 1.0) + kvMb(m, kvK, kvV, nCtx) + m.fixedMb +
      30 + nCtx / 1000.0 * 0.4 + (if (reader) m.reader.bytes / 1e6 + 150 else 0.0) + 120

  /**
   * Extra memory to grow a chat's context from [from] to [to] tokens. The engine copies the
   * chat's memory out (at most the old cache plus the fixed state), frees the old context and
   * makes the bigger one: the peak above today is the new cache plus the fixed state, plus the
   * working memory that grows with the context.
   */
  fun growMb(m: ModelInfo, kvK: String, kvV: String, from: Int, to: Int): Double =
    kvMb(m, kvK, kvV, to) + m.fixedMb + (to - from) / 1000.0 * 0.4
}

/** Ends a turn with a note in the chat (not a "Problem:"), such as a Stop while re-reading. */
private class StoppedException(message: String) : Exception(message)

/**
 * Runs chat turns on one background thread, one at a time (others wait in line).
 *
 * A turn: load the chat's model and memory if needed -> append the user turn -> save a snapshot
 * -> append the answering prefix -> write -> restore the snapshot -> append the answer as history
 * -> save the chat's memory. When a turn won't fit, the context grows 8K -> 32K -> 100K if the
 * phone has the memory (answer 12); otherwise the screen offers a new chat with a summary (27A).
 *
 * Stop works while the engine reads and writes ([stoppable]); saving the turn can't be stopped,
 * so the chat's memory always holds the whole answer (owner's answer 3A, 2026-12-29).
 */
class EngineManager(
  private val app: Context,
  private val db: Db,
  private val models: ModelStore,
  private val settings: SettingsStore,
  private val onBusy: (Boolean, String) -> Unit,
  /** True while a screen of the app is showing (no "Answer ready" notification then). */
  private val isAppVisible: () -> Boolean = { true },
  /** An answer finished while no screen was showing: tell the user (the chat's title). */
  private val onAnswerReady: (String) -> Unit = {},
  // Tests pass a fake engine, a same-thread executor and fixed memory numbers.
  private val newEngine: () -> Llm = { NativeEngine.open(app.applicationInfo.nativeLibraryDir) },
  private val worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "bonsai-engine") },
  private val availableMb: () -> Long = { MemoryInfo.availableMb(app) },
  private val appMemoryMb: () -> Long = { MemoryInfo.appPssMb() },
  private val threads: Int = BigCores.count,
) {
  // Used on the engine thread only, except engine?.cancel() from stop().
  @Volatile private var engine: Llm? = null
  private var loadedModel = ""
  private var loadedFaster = false
  private var loadedChat = -1L
  private var loadedKvK = ""
  private var loadedKvV = ""
  private val queued = AtomicInteger(0)
  /** Work running or waiting, per chat (guarded by itself). */
  private val pending = HashMap<Long, Int>()
  /** Chats being deleted: their turns save nothing, and waiting ones don't start. */
  private val deleting: MutableSet<Long> = ConcurrentHashMap.newKeySet()

  private val _status = MutableStateFlow("")
  val status: StateFlow<String> = _status
  private val _live = MutableStateFlow<LiveAnswer?>(null)
  val live: StateFlow<LiveAnswer?> = _live
  private val _busyChat = MutableStateFlow(-1L)
  val busyChat: StateFlow<Long> = _busyChat
  private val _stoppable = MutableStateFlow(false)
  /** True while Stop does something: reading and writing, not loading or saving. */
  val stoppable: StateFlow<Boolean> = _stoppable
  private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 8)
  val events: SharedFlow<EngineEvent> = _events
  private val _speedNote = MutableStateFlow("")
  /** Which speed mode the loaded model uses, and why (owner's answer 32A). */
  val speedNote: StateFlow<String> = _speedNote

  /** Work is running or waiting (the background service stays while it is). */
  val busy: Boolean get() = queued.get() > 0

  private val _pendingChats = MutableStateFlow<Set<Long>>(emptySet())
  /**
   * Chats with a turn, an edit or a summary running or waiting in line. Their questions can't be
   * edited until it's done: an edit sent behind a waiting question would delete that question.
   */
  val pendingChats: StateFlow<Set<Long>> = _pendingChats

  /** Stops the reading or writing in progress; ignored while a turn is being saved. */
  fun stop() {
    engine?.cancel()
  }

  private fun submit(title: String, chatId: Long, block: () -> Unit) {
    queued.incrementAndGet()
    countPending(chatId, +1)
    onBusy(true, title)
    worker.execute {
      _busyChat.value = chatId
      try {
        block()
      } catch (t: Throwable) {
        loadedChat = -1L  // the engine's memory may hold half a turn: the next turn reloads the saved one
        val msg = t.message ?: t.toString()
        if (t is StoppedException) {
          if (chatId > 0) runCatching { db.addMessage(Message(0, chatId, "note", msg)) }
        } else {
          if (chatId > 0) runCatching { db.addMessage(Message(0, chatId, "note", "Problem: $msg")) }
          _events.tryEmit(EngineEvent.Problem(chatId, msg))
        }
      } finally {
        _stoppable.value = false
        _status.value = ""
        _live.value = null
        _busyChat.value = -1L
        // After busyChat is cleared, so a deleteChat that saw this job running always finds it here.
        if (chatId > 0 && chatId in deleting) finishDeleting(chatId)
        countPending(chatId, -1)
        if (queued.decrementAndGet() == 0) onBusy(false, "")
      }
    }
  }

  /** Deletes a chat whose deletion waited for its work (owner's answer 8A): at once, not behind other chats' work. */
  private fun finishDeleting(chatId: Long) {
    if (loadedChat == chatId) loadedChat = -1L
    runCatching { db.deleteChat(chatId) }
    deleting -= chatId
  }

  private fun countPending(chatId: Long, by: Int) = synchronized(pending) {
    val n = (pending[chatId] ?: 0) + by
    if (n > 0) pending[chatId] = n else pending.remove(chatId)
    _pendingChats.value = pending.keys.toSet()
  }

  /**
   * From here on Stop works; a Stop pressed for an earlier turn is forgotten. A chat deleted
   * before this point (while the model loaded, when Stop had nothing to stop) is stopped now.
   */
  private fun stoppablePhase(e: Llm) {
    e.resetCancel()
    e.setCancellable(true)
    _stoppable.value = true
    if (_busyChat.value in deleting) e.cancel()
  }

  /** Saving a turn: a Stop now is ignored, so the saved memory holds the whole answer. */
  private fun savingPhase(e: Llm) {
    e.setCancellable(false)
    _stoppable.value = false
  }

  // ------------------------------------------------------------------ loading

  private fun decideFaster(m: ModelInfo, chat: Chat, s: AppSettings): Boolean = when (s.speedMode) {
    SpeedMode.FASTER -> true.also { _speedNote.value = "Faster (your setting)" }
    SpeedMode.LESS_MEMORY -> false.also { _speedNote.value = "Less memory (your setting)" }
    SpeedMode.AUTO -> {
      val avail = availableMb() + freedByUnloadMb()
      val need = MemoryPlan.estimateMb(m, true, chat.kvK, chat.kvV, chat.nCtx, false)
      val fits = need <= avail * 0.9
      if (engine != null && loadedModel == m.id && (!loadedFaster || fits)) {
        // Keep the mode the model loaded with (owner's answer 5A): no reload between turns. The one
        // change while it stays loaded: Faster no longer fits (a bigger chat), so Less memory.
        _speedNote.value = (if (loadedFaster) "Faster" else "Less memory") + " (auto: kept since the model loaded)"
        loadedFaster
      } else {
        _speedNote.value = if (fits) "Faster (auto: needs about ${need.toLong()} MB, $avail MB available)"
                           else "Less memory (auto: Faster needs about ${need.toLong()} MB, only $avail MB available)"
        fits
      }
    }
  }

  /**
   * Memory that unloading the current model would give back, in MB. With Less memory the
   * weights are mapped from the file: Android already counts those pages as available, so they
   * aren't added again (that double count made Auto reload the model in Faster on the next chat).
   */
  private fun freedByUnloadMb(): Long {
    val m = Catalog.byId(loadedModel) ?: return 0
    val e = engine ?: return 0
    val all = MemoryPlan.estimateMb(m, loadedFaster, loadedKvK.ifEmpty { "q4_0" }, loadedKvV.ifEmpty { "q4_0" },
                                    e.nCtx.coerceAtLeast(8192), e.imageTokens > 0)
    return (if (loadedFaster) all else all - m.model.bytes / 1e6).toLong()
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
    if (!s.imageReader && e.imageTokens > 0) e.freeImageReader()  // picture reading turned off (9A)
    stoppablePhase(e)
    if (loadedChat != chat.id || e.nCtx != chat.nCtx || loadedKvK != chat.kvK || loadedKvV != chat.kvV) {
      _status.value = "Opening the chat…"
      if (!e.newContext(chat.nCtx, chat.kvK, chat.kvV)) error("couldn't make a ${chat.nCtx / 1024}K context: ${e.error}")
      loadedChat = chat.id
      loadedKvK = chat.kvK
      loadedKvV = chat.kvV
      val state = db.memory.state(chat.id)
      val restored = state.exists() && e.loadState(state.path)
      if (restored && chat.nPast > 0) e.nTokens = chat.nPast  // cells in use, recorded after each turn
      if (!restored) reread(e, chat, s, newMessage)
    }
    return e
  }

  /**
   * Re-reads a chat whose memory file is missing (deleted to save space, or a failed turn).
   * Only questions that got an answer are read, as the memory holds them (owner's answer 6A):
   * a stopped, failed or full turn's question was never kept there.
   */
  private fun reread(e: Llm, chat: Chat, s: AppSettings, skip: Long) {
    val turns = answeredTurns(db.messages(chat.id).filter { it.id != skip })
    if (turns.isEmpty()) return
    for ((i, m) in turns.withIndex()) {
      _status.value = "Re-reading the chat (${i + 1}/${turns.size})…"
      val ok = if (m.role == "user") {
        val images = if (s.imageReader) m.images.mapNotNull { Media.rgb(File(it)) } else emptyList()
        val turn = ChatFormat.userTurn(chat.system, e.nTokens == 0, userContent(m.text, m.files, images.size))
        if (images.isNotEmpty()) {
          ensureReader(e, chat, s.imageTokens)
          e.evalWithImages(turn, images)
        } else e.evalText(turn)
      } else e.evalText(ChatFormat.historyTurn(historyText(m)))
      if (!ok) {
        if (e.error == "stopped") throw StoppedException("Stopped while re-reading the chat.")
        error("couldn't re-read the chat: ${e.error}")
      }
    }
    e.saveState(db.memory.state(chat.id).path)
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
    val extra = MemoryPlan.growMb(m, chat.kvK, chat.kvV, chat.nCtx, next)
    val avail = availableMb()
    if (extra > avail * 0.8) {
      _events.tryEmit(EngineEvent.Note("Not enough free memory to grow to ${MemoryPlan.label(next)} (needs about ${extra.toLong()} MB more, $avail MB available)."))
      return null
    }
    _status.value = "Growing the context to ${MemoryPlan.label(next)}…"
    if (!e.growContext(next)) error("couldn't grow the context: ${e.error}")
    db.updateChat(chat.id, ContentValues().apply { put("n_ctx", next) })
    _events.tryEmit(EngineEvent.Note("This chat now holds up to ${MemoryPlan.label(next)} tokens."))
    return chat.copy(nCtx = next)
  }

  /** The chat can't take more: a note stays in the chat, and an open chat screen offers a summary (7A). */
  private fun full(chatId: Long, nCtx: Int) {
    db.addMessage(Message(0, chatId, "note", "This chat is full: it holds ${MemoryPlan.label(nCtx)} tokens and can't grow on " +
      "this phone right now. Use ⋮ › Continue in a new chat with a summary."))
    _events.tryEmit(EngineEvent.ContextFull(chatId, nCtx))
  }

  // --------------------------------------------------------------------- turns

  fun send(chatId: Long, text: String, imageFiles: List<File>, files: List<TextFile>, fineDetail: Boolean) =
    submit("Writing an answer", chatId) { tidyAfter(chatId) { turn(chatId, text, imageFiles, files, fineDetail) } }

  /**
   * Runs a turn, then keeps memory files for the few most recent chats only (`MemoryFiles.tidy`),
   * whether the turn saved, stopped or failed: a re-read writes a memory file too. The snapshot
   * taken before answering never outlives the turn, even when it fails.
   */
  private inline fun tidyAfter(chatId: Long, turn: () -> Boolean) {
    var wrote = false
    try {
      wrote = turn()
    } finally {
      db.memory.snapshot(chatId).delete()
      if (chatId !in deleting && db.chat(chatId) != null) runCatching { db.memory.tidy(chatId, wrote) }
    }
  }

  /** One question and its answer. True when the answer was written to the chat (saved or not). */
  private fun turn(chatId: Long, text: String, imageFiles: List<File>, files: List<TextFile>, fineDetail: Boolean): Boolean {
    var chat = (if (chatId in deleting) null else db.chat(chatId)) ?: return false
    val s = settings.state.value
    val firstMessage = !db.hasUserMessages(chatId)
    val messageId = db.addMessage(Message(0, chatId, "user", text, images = imageFiles.map { it.path }, files = files))
    if (firstMessage && chat.title.isBlank()) db.updateChat(chatId, ContentValues().apply { put("title", autoTitle(text, files)) })
    val e = ensureChat(chat, s, messageId)
    val tokensBefore = e.nTokens  // the memory before this question: kept for editing it (12B)
    val useImages = imageFiles.isNotEmpty() && s.imageReader
    val images = if (useImages) imageFiles.mapNotNull { Media.rgb(it) } else emptyList()
    val imageTokens = if (fineDetail) 1024 else s.imageTokens
    val content = userContent(text, files, images.size)
    val userTurn = ChatFormat.userTurn(chat.system, e.nTokens == 0, content)  // the system prompt opens the memory
    val think = chat.think
    val maxTokens = if (think) s.maxThinkingTokens else s.maxAnswerTokens

    // Room for the question and the start of the answer; the answer can grow the context later.
    val need = e.countTokens(userTurn) + images.size * imageTokens + 300
    if (need > MemoryPlan.sizes.last()) {
      db.addMessage(Message(0, chatId, "note", "This message is too long for any chat: about $need tokens, and a chat holds at most " +
        "100K. Shorten it or attach a smaller file."))
      return false
    }
    if (e.nTokens + need > e.nCtx) {
      chat = grow(e, chat, need) ?: run {
        full(chatId, chat.nCtx)
        return false
      }
    }
    if (useImages) ensureReader(e, chat, imageTokens)

    _status.value = if (useImages) "Reading ${images.size} picture(s) and your message…" else "Reading your message…"
    val okRead = if (useImages) e.evalWithImages(userTurn, images) else e.evalText(userTurn)
    val read = e.stats()
    if (!okRead) {
      val why = e.error
      // The memory may hold part of the turn: go back to the last saved state.
      val state = db.memory.state(chatId)
      if (state.exists() && e.loadState(state.path)) e.nTokens = db.chat(chatId)?.nPast ?: e.nTokens
      else {
        e.clear()
        loadedChat = -1L  // the next turn re-reads the chat from its messages
      }
      db.addMessage(Message(0, chatId, "note", if (why == "stopped") "Stopped while reading." else "Couldn't read that: $why"))
      return false
    }
    val snap = db.memory.snapshot(chatId)
    val tokensAtSnap = e.nTokens
    if (!e.saveState(snap.path)) error("couldn't save the chat's memory before answering: ${e.error}")
    val prefixOk = e.evalText(ChatFormat.answerPrefix(think))
    if (!prefixOk && e.error != "stopped") error("couldn't start the answer: ${e.error}")

    // Write, growing the context mid-answer if it fills up.
    val raw = StringBuilder()
    val sampler = if (think) s.thinking else s.plain
    var written = 0
    var genMs = 0.0
    var firstMs = -1.0
    var stopped = !prefixOk  // Stop pressed just as the answer began
    var writeError = ""
    var filled = false  // the answer filled a chat that couldn't grow
    val t0 = System.nanoTime()
    var lastShown = 0L
    while (written < maxTokens && !stopped) {
      _status.value = "Writing…"
      var pieces = 0  // this call's pieces; written holds the earlier calls' tokens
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
          filled = true
          break
        }
      } else {
        writeError = e.error
        break
      }
    }
    val (thinking, answer) = ChatFormat.split(raw.toString(), think)
    if (chatId in deleting || db.chat(chatId) == null) {  // deleted while it was writing: nothing to save
      db.deleteChat(chatId)
      loadedChat = -1L
      return false
    }

    // History form: restore the snapshot, append the plain answer, save the chat's memory.
    savingPhase(e)
    _status.value = "Saving the chat…"
    db.memory.keepBefore(chatId, messageId, tokensBefore)
    val saved = e.loadState(snap.path) && run { e.nTokens = tokensAtSnap; true } &&
      e.evalText(ChatFormat.historyTurn(answer)) && e.saveState(db.memory.state(chatId).path)
    val saveError = if (saved) "" else e.error
    snap.delete()
    if (!saved) {
      db.memory.state(chatId).delete()  // the next turn re-reads the chat instead of using a broken memory
      loadedChat = -1L
    }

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
    db.addMessage(Message(0, chatId, "assistant", answer.ifBlank { if (stopped) STOPPED else "" }, thinking, stats = stats))
    db.updateChat(chatId, ContentValues().apply { put("n_past", if (saved) e.nTokens else 0) })  // cells in use
    if (filled) full(chatId, chat.nCtx)
    if (writeError.isNotEmpty()) db.addMessage(Message(0, chatId, "note", "The answer stopped early: $writeError"))
    if (!saved) db.addMessage(Message(0, chatId, "note", "Couldn't save the chat's memory ($saveError); it will be re-read next time."))
    if (!isAppVisible()) onAnswerReady(db.chat(chatId)?.title ?: "")
    return true
  }

  /**
   * Sends an edited question in place of [editId] (owner's answers 12B–14A): it and every
   * message after it are deleted, and the model answers again. The memory goes back to before
   * that question: at once when it's the last question (the kept memory), otherwise by
   * re-reading the chat up to it. A question that never got an answer was never in the memory,
   * so the memory stays as it is. A question that's gone by now is simply sent.
   */
  fun editAndSend(chatId: Long, editId: Long, text: String, imageFiles: List<File>, files: List<TextFile>, fineDetail: Boolean) =
    submit("Writing an answer", chatId) {
      tidyAfter(chatId) {
        rollBackTo(chatId, editId, imageFiles)
        turn(chatId, text, imageFiles, files, fineDetail)
      }
    }

  private fun rollBackTo(chatId: Long, editId: Long, keep: List<File>) {
    val chat = (if (chatId in deleting) null else db.chat(chatId)) ?: return
    val msgs = db.messages(chatId)
    val edited = msgs.firstOrNull { it.id == editId && it.role == "user" } ?: return
    val nPast = db.memory.rollBack(chatId, editId, answeredTurns(msgs).any { it.id >= editId }, chat.nPast)
    loadedChat = -1L
    val wasFirst = msgs.firstOrNull { it.role == "user" }?.id == editId
    db.deleteMessagesFrom(chatId, editId, keep.map { it.path }.toSet())
    db.updateChat(chatId, ContentValues().apply {
      put("n_past", nPast)
      // A title made from the edited first question is made again from the new one.
      if (wasFirst && chat.title == autoTitle(edited.text, edited.files)) put("title", "")
    })
  }

  /**
   * A new chat that starts with the model's summary of this one (owner's answer 27A). It reads
   * the end of the chat that fits in about [SUMMARY_TOKENS] tokens; a message too long to fit
   * keeps its end. Stop, or a summary that comes out empty, makes no new chat.
   */
  fun summarizeToNewChat(chatId: Long, onCreated: (Long) -> Unit) = submit("Summarizing the chat", chatId) {
    val chat = (if (chatId in deleting) null else db.chat(chatId)) ?: return@submit
    val s = settings.state.value
    val msgs = db.messages(chatId).filter { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() }
    if (msgs.isEmpty()) {
      _events.tryEmit(EngineEvent.Problem(chatId, "There's nothing to summarize yet."))
      return@submit
    }
    val e = ensureChat(chat.copy(id = -2L, nCtx = 8192, system = ChatFormat.DEFAULT_SYSTEM), s)
    e.clear()
    loadedChat = -1L
    val parts = ArrayDeque<String>()
    var used = 0
    for (m in msgs.asReversed()) {
      val who = if (m.role == "user") "User: " else "Assistant: "
      var line = who + ChatFormat.clean(m.text) + "\n\n"
      var n = e.countTokens(line)
      if (used + n > SUMMARY_TOKENS) {
        val room = SUMMARY_TOKENS - used
        if (room < 100) break
        var keep = (line.length.toLong() * room / n).toInt()  // characters, about the room left
        while (keep > 0) {
          line = who + "…" + ChatFormat.clean(m.text).takeLast(keep) + "\n\n"
          n = e.countTokens(line)
          if (used + n <= SUMMARY_TOKENS) break
          keep = keep * 4 / 5
        }
        if (keep > 0) parts.addFirst(line)
        break
      }
      parts.addFirst(line)
      used += n
    }
    _status.value = "Summarizing the chat…"
    val prompt = "Here is the end of a conversation between a user and an assistant:\n\n" + parts.joinToString("") +
      "\nSummarize this conversation in under 250 words. Keep names, numbers, decisions and open questions."
    if (!e.evalText(ChatFormat.userTurn(ChatFormat.DEFAULT_SYSTEM, true, prompt) + ChatFormat.answerPrefix(false))) {
      if (e.error == "stopped") throw StoppedException("Summary stopped; no new chat was made.")
      error("couldn't read the chat for a summary: ${e.error}")
    }
    val out = StringBuilder()
    e.generate(s.plain, 600, Random.nextInt()) { out.append(it); true }
    if (e.stats().cancelled) throw StoppedException("Summary stopped; no new chat was made.")
    val summary = ChatFormat.split(out.toString(), false).second
    if (summary.isBlank()) error("the summary came out empty: ${e.error}")
    if (chatId in deleting) throw StoppedException("Summary stopped; no new chat was made.")  // deleted meanwhile
    val system = summaryBase(chat.system) + SUMMARY_HEADING + summary
    val newId = db.newChat(chat.modelId, KvChoice.of(chat.kvK, chat.kvV), system)
    db.updateChat(newId, ContentValues().apply { put("title", "Continued: " + chat.title.take(48)) })
    db.addMessage(Message(0, newId, "note", "Started from a summary of \"${chat.title}\":\n\n$summary"))
    onCreated(newId)
  }

  /**
   * Deletes a chat (owner's answer 8A). A chat that is being written is stopped first and
   * deleted once its turn ends; any other chat is deleted at once.
   */
  fun deleteChat(chatId: Long) {
    deleting += chatId  // its turn saves nothing (and doesn't tidy other chats' files); waiting turns don't start
    if (_busyChat.value == chatId) {
      stop()  // its job deletes it as it ends (submit); a Stop while the model loads waits for stoppablePhase
    } else {
      db.deleteChat(chatId)
      worker.execute {
        if (loadedChat == chatId) loadedChat = -1L
        deleting -= chatId
      }
    }
  }

  /** Deletes a chat's memory file, after any turn in progress (which would write it again). */
  fun deleteMemory(chatId: Long) = worker.execute {
    if (loadedChat == chatId) loadedChat = -1L
    db.deleteMemory(chatId)
  }

  /** Settings changed: picture reading turned off frees the image reader (owner's answer 9A). */
  fun settingsChanged() = worker.execute {
    val e = engine
    if (e != null && !settings.state.value.imageReader && e.imageTokens > 0) e.freeImageReader()
  }

  /** Frees the model (a model's files are being deleted). */
  fun release() = worker.execute {
    engine?.close()
    engine = null
    loadedModel = ""
    loadedChat = -1L
  }

  companion object {
    /** The answer text kept for a Stop before the first word; its history form is empty. */
    const val STOPPED = "(stopped)"

    /** How much of a chat a summary reads, in tokens: room for the prompt and a 600-token summary in 8K. */
    const val SUMMARY_TOKENS = 6000

    /** What comes between a continued chat's system prompt and the summary it starts from. */
    const val SUMMARY_HEADING = "\n\nSummary of the user's earlier conversation with you:\n"

    /**
     * The system prompt a chat continued from [system] starts with, before its summary. A chat on
     * the old default (or none) continues with the new one (owner's answer 4A, 2026-12-30), and so
     * does a chat continued from one in 0.3.0 or before, whose prompt starts with the old default.
     */
    fun summaryBase(system: String): String = when {
      system.isBlank() || system == ChatFormat.OLD_DEFAULT_SYSTEM -> ChatFormat.DEFAULT_SYSTEM
      system.startsWith(ChatFormat.OLD_DEFAULT_SYSTEM + SUMMARY_HEADING) ->
        ChatFormat.DEFAULT_SYSTEM + system.removePrefix(ChatFormat.OLD_DEFAULT_SYSTEM)
      else -> system
    }

    /** A chat's title from its first question: the text, or the first file's name, or "Picture". */
    fun autoTitle(text: String, files: List<TextFile>): String = text.ifBlank { files.firstOrNull()?.name ?: "Picture" }.take(60)

    /** What a past answer looks like in the model's memory. */
    fun historyText(m: Message): String =
      if (m.text == STOPPED && m.stats?.optBoolean("stopped") == true) "" else m.text

    /**
     * The chat's questions that got an answer, each followed by it: what the model's memory
     * holds. Notes, and questions whose turn stopped, failed or didn't fit, are left out.
     */
    fun answeredTurns(messages: List<Message>): List<Message> {
      val talk = messages.filter { it.role == "user" || it.role == "assistant" }
      val out = mutableListOf<Message>()
      var i = 0
      while (i < talk.size) {
        if (talk[i].role == "user" && i + 1 < talk.size && talk[i + 1].role == "assistant") {
          out += talk[i]
          out += talk[i + 1]
          i += 2
        } else i++
      }
      return out
    }
  }
}
