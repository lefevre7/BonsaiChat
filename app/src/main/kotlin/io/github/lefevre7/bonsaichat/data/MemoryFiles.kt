package io.github.lefevre7.bonsaichat.data

import java.io.File

/**
 * The chats' memory files and their rules, kept apart from the database and the engine so they
 * can be tested on their own (plain JVM tests, `MemoryFilesTest`). The owner moved them here for
 * 0.4.0 (review 2). Files, in `files/chats/`:
 *  - `<id>.state` ([state]): the chat's memory (KV cache plus linear-attention state) after its
 *    last answer. About 20 MB with the 2B (53 MB with the 4B) however short the chat: 19.27 MiB is
 *    the linear-attention layers' fixed state, and each token adds 3,456 bytes (2B, 4-bit cache);
 *  - `<id>.snap` ([snapshot]): the memory before the answer, only while a turn runs;
 *  - `<id>.prev` and `<id>.prev.json` ([prev], [prevInfo]): the memory from before the chat's
 *    last question, and which question that is, so editing it needs no re-read (decision 38.12).
 *
 * The rules: [keepBefore] (38.12), [rollBack] (38.13 and review 1), and [tidy]: only the
 * [keepChats] most recently used chats keep a memory file, and only the chat written last keeps
 * its `.prev` (39.2, 39.3). [onChange] runs when a file goes, so the screens' sizes update.
 */
class MemoryFiles(private val root: File, private val keepChats: Int = KEEP_CHATS, private val onChange: () -> Unit = {}) {
  /** Which question [prev] is the memory before, and its cache cells (0: the memory was empty, no file). */
  data class Prev(val messageId: Long, val nPast: Int)

  /** The folder, made when first needed. */
  fun dir(): File = root.apply { mkdirs() }

  fun state(chatId: Long) = File(dir(), "$chatId.state")
  fun snapshot(chatId: Long) = File(dir(), "$chatId.snap")
  fun prev(chatId: Long) = File(dir(), "$chatId.prev")
  fun prevInfo(chatId: Long) = File(dir(), "$chatId.prev.json")

  /** The kept memory's question and cells, or null. Reads 0.3.1's files too (written with org.json). */
  fun readPrev(chatId: Long): Prev? = runCatching {
    val text = prevInfo(chatId).readText()
    Prev(number(text, "message").toLong(), number(text, "n_past").toInt())
  }.getOrNull()

  private fun number(json: String, key: String): String = Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(json)!!.groupValues[1]

  fun writePrev(chatId: Long, p: Prev) {
    prevInfo(chatId).writeText("{\"message\":${p.messageId},\"n_past\":${p.nPast}}")
  }

  /** Forgets the memory from before the last question. */
  fun forgetPrev(chatId: Long) {
    val file = prev(chatId).delete()
    val info = prevInfo(chatId).delete()
    if (file || info) onChange()
  }

  /** Deletes a chat's memory and kept memory; the chat is re-read when it's continued. */
  fun drop(chatId: Long) {
    val gone = listOf(state(chatId), prev(chatId), prevInfo(chatId)).map { it.delete() }
    if (true in gone) onChange()
  }

  /** Every file of a chat that's being deleted, its snapshot included. */
  fun deleteAll(chatId: Long) {
    drop(chatId)
    snapshot(chatId).delete()
  }

  /** Chats with a memory file, the most recently written first. */
  fun withState(): List<Long> =
    root.listFiles()?.filter { it.name.endsWith(".state") }?.sortedByDescending { it.lastModified() }
      ?.mapNotNull { it.name.removeSuffix(".state").toLongOrNull() } ?: emptyList()

  /** Chats that keep a memory from before their last question. */
  fun withPrev(): Set<Long> =
    root.listFiles()?.mapNotNull {
      when {
        it.name.endsWith(".prev.json") -> it.name.removeSuffix(".prev.json").toLongOrNull()
        it.name.endsWith(".prev") -> it.name.removeSuffix(".prev").toLongOrNull()
        else -> null
      }
    }?.toSet() ?: emptySet()

  /** A chat's memory files: its memory, and the one from before its last question. */
  fun bytes(chatId: Long): Long = state(chatId).length() + prev(chatId).length()

  fun totalBytes(): Long =
    root.listFiles()?.filter { it.name.endsWith(".state") || it.name.endsWith(".prev") }?.sumOf { it.length() } ?: 0L

  /**
   * Just before a turn saves the chat's new memory: the memory file becomes the memory from
   * before question [messageId], with its [nPast] cells (owner's answer 12B). It costs storage,
   * not time (a rename). With no memory file and an empty memory, the memory before the question
   * was empty, and that's recorded without a file. With no file but cells in use, nothing is kept.
   */
  fun keepBefore(chatId: Long, messageId: Long, nPast: Int) {
    val state = state(chatId)
    when {
      state.exists() -> {
        prev(chatId).delete()
        state.renameTo(prev(chatId))
        writePrev(chatId, Prev(messageId, nPast))
      }
      nPast == 0 -> {
        prev(chatId).delete()
        writePrev(chatId, Prev(messageId, 0))
      }
      else -> forgetPrev(chatId)
    }
  }

  /**
   * Editing question [editId]: the memory goes back to before it, and the cells it then holds are
   * returned (owner's answers 12B–14A):
   *  - the question was never in the memory (not [answered], and the kept memory isn't from
   *    before it: it was stopped, failed or too long): nothing changes, and [nPast] stays;
   *  - the kept memory is from before it: that becomes the chat's memory;
   *  - otherwise (an earlier question, or the kept file is gone): no memory file and 0 cells, so
   *    the turn re-reads the chat up to the question.
   */
  fun rollBack(chatId: Long, editId: Long, answered: Boolean, nPast: Int): Int {
    val p = readPrev(chatId)
    if (p?.messageId != editId && !answered) return nPast
    val state = state(chatId)
    state.delete()
    val cells = when {
      p == null || p.messageId != editId -> 0
      p.nPast == 0 -> 0  // the memory was empty before it: no file
      prev(chatId).renameTo(state) -> p.nPast
      else -> 0  // the kept file is gone (or won't move): re-read instead
    }
    forgetPrev(chatId)
    return cells
  }

  /**
   * After a turn of chat [current]: only the [keepChats] most recently used chats keep a memory
   * file (owner's answer 5, 2026-12-30); older chats are re-read when continued. When [current]
   * has no memory file (its save failed), [keepChats] other chats keep theirs. Other chats' kept
   * memory goes only when this turn [wrote] an answer (6A): the chat written last keeps its own,
   * even after a turn elsewhere that was stopped while reading, too long or failed (review 2).
   */
  fun tidy(current: Long, wrote: Boolean) {
    val room = if (state(current).exists()) keepChats - 1 else keepChats
    for (id in withState().filter { it != current }.drop(room)) drop(id)
    if (wrote) for (id in withPrev()) if (id != current) forgetPrev(id)
  }

  companion object {
    /** How many chats keep a memory file: the most recently used ones (owner's answer 5). */
    const val KEEP_CHATS = 3
  }
}
